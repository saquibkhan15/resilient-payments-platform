"""Run a real restart drill against a disposable persistent H2 database.

Requires Python 3 and Java 17+. Usage:
    python scripts/restart_smoke_test.py [path-to-jar]
No real payments or permanent demo data are used.
"""
import json
import pathlib
import socket
import subprocess
import sys
import tempfile
import time
import urllib.error
import urllib.request

ROOT = pathlib.Path(__file__).resolve().parents[1]
JAR = pathlib.Path(sys.argv[1]).resolve() if len(sys.argv) > 1 else ROOT / "target/resilient-payments-0.1.0.jar"
if not JAR.exists():
    raise SystemExit("Build first with ./mvnw package (mvnw.cmd package on Windows), or supply a JAR path.")
with socket.socket() as probe:
    probe.bind(("127.0.0.1", 0))
    PORT = probe.getsockname()[1]
BASE = f"http://127.0.0.1:{PORT}"


def api(path, body=None):
    request = urllib.request.Request(
        BASE + path,
        data=None if body is None else json.dumps(body).encode(),
        headers={"Content-Type": "application/json"},
        method="GET" if body is None else "POST",
    )
    with urllib.request.urlopen(request, timeout=5) as response:
        return json.load(response)


def start(directory, workers):
    log = open(directory / "application.log", "ab")
    process = subprocess.Popen(
        ["java", "-jar", str(JAR), f"--server.port={PORT}",
         f"--spring.datasource.url=jdbc:h2:file:{directory / 'db'};MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;WRITE_DELAY=0",
         f"--payments.worker-enabled={str(workers).lower()}"],
        cwd=directory, stdout=log, stderr=subprocess.STDOUT,
    )
    try:
        deadline = time.monotonic() + 45
        while time.monotonic() < deadline:
            if process.poll() is not None:
                raise RuntimeError((directory / "application.log").read_text()[-5000:])
            try:
                if api("/actuator/health")["status"] == "UP":
                    # ApplicationRunner seed may finish just after the health endpoint is up.
                    if api("/api/products"):
                        return process, log
            except (OSError, urllib.error.URLError):
                pass
            time.sleep(0.2)
        raise RuntimeError("Application did not become healthy within 45 seconds")
    except BaseException:
        process.kill(); process.wait(); log.close(); raise


with tempfile.TemporaryDirectory(prefix="payments-restart-") as name:
    directory = pathlib.Path(name)
    process, log = start(directory, False)
    try:
        html = urllib.request.urlopen(BASE, timeout=5).read().decode()
        assert "Checkout that can recover" in html
        api("/demo/provider", {"mode": "PROCESSING", "outage": False})
        request = {"checkoutKey": "restart-drill", "sku": "BOOK-001", "quantity": 1}
        order = api("/api/orders", request)
        assert api("/api/orders", request)["id"] == order["id"]
        payment = api(f"/api/orders/{order['id']}/pay", {})
        assert payment["status"] == "CONFIRMATION_PENDING"
        assert api(f"/api/orders/{order['id']}/pay", {})["id"] == payment["id"]
        api(f"/demo/provider/payments/{payment['id']}/complete", {"status": "SUCCEEDED"})
        assert api(f"/api/payments/{payment['id']}")["status"] == "CONFIRMATION_PENDING"
        # Kill after fake provider success committed and before application finalization.
        process.kill(); process.wait(timeout=10); log.close()
        process, log = start(directory, True)
        deadline = time.monotonic() + 15
        while time.monotonic() < deadline:
            state = api("/demo/status")
            recovered = api(f"/api/payments/{payment['id']}")
            if recovered["status"] == "SUCCEEDED" and len(state["fulfilments"]) == 1:
                break
            time.sleep(0.2)
        assert recovered["status"] == "SUCCEEDED"
        assert api(f"/api/orders/{order['id']}")["status"] == "PAID"
        api(f"/demo/callbacks/{payment['id']}", {})
        api(f"/demo/reconcile/{payment['id']}", {})
        api("/demo/workers/run", {})
        state = api("/demo/status")
        assert len(state["outbox"]) == len(state["fulfilments"]) == len(state["providerPayments"]) == 1
        assert state["providerPayments"][0]["charge_count"] == 1
        assert state["jobs"][0]["state"] == "DONE"
        try:
            api("/api/orders", {"checkoutKey": "invalid", "sku": "BOOK-001", "quantity": 0})
            raise AssertionError("Invalid quantity was accepted")
        except urllib.error.HTTPError as error:
            assert error.code == 400
        print("PASS: real process kill/restart recovered one payment, one charge, one event and one fulfilment")
        print("PASS: HTTP checkout replay, pending Pay replay, demo page, validation and health endpoint")
    finally:
        if process.poll() is None:
            process.terminate()
            try: process.wait(timeout=10)
            except subprocess.TimeoutExpired: process.kill(); process.wait()
        log.close()
