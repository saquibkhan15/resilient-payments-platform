# Validation evidence — v0.1

## Executed checks

| Check | Result | Scope |
|---|---|---|
| Java compilation and executable package | Passed | Java 17 runtime, Eclipse compiler profile, Spring Boot 3.5.6 |
| Automated integration scenarios | 19 passed, 0 failures, 0 errors | H2 in PostgreSQL compatibility mode |
| Real process kill and restart | Passed | Persistent H2, `WRITE_DELAY=0` |
| HTTP smoke checks | Passed | Health, served demo page, checkout replay, Pay replay, input validation |
| Browser script syntax | Passed | Node syntax check |
| PostgreSQL database suite | 19 passed, 0 failures, 0 errors | PostgreSQL 16 (`postgres:16` in Docker), disposable database via `TEST_DB_URL`; run by Claude on 16 Dec 2026 |
| Process-kill drill on PostgreSQL | Not run | The drill script uses persistent H2 |
| Visual/browser interaction test | Not run | HTTP serving and script syntax checked; no rendered-browser claim |

## Re-run after code reformatting (16 Dec 2026)
The Java sources were reformatted with google-java-format (AOSP style; layout only, no logic change) and a Maven wrapper was added. Afterwards, by Claude: 19/19 scenarios passed on H2 and on PostgreSQL 16, `start-demo.sh` built and started the app from a clean checkout, and `scripts/restart_smoke_test.py` passed.

## Automated scenarios

1. Successful payment creates one fulfilment.
2. Checkout replay does not reserve stock twice; changed payload is rejected.
3. Pending Pay replay returns the same payment reference.
4. Charge followed by timeout recovers without another charge.
5. Timeout before charge retries using the original reference.
6. Processing payments are not resubmitted.
7. Concurrent callback and poll produce one outbox event.
8. Concurrent Pay requests create one attempt.
9. Concurrent reservations cannot oversell inventory.
10. Duplicate concurrent consumer delivery produces one fulfilment.
11. Decline releases stock and permits a new attempt while eligible.
12. Four-hour stock expiry leaves unknown payment pending.
13. Late success creates refund review rather than fulfilment.
14. Outage stock reservations respect the half-stock snapshot.
15. Provider unavailability does not send ordinary pending work to DLQ.
16. Recovery workers reclaim expired leases.
17. Repeated technical failure enters DLQ and can be redriven.
18. An outbox insert failure rolls back the payment-state transition.
19. An external-charge/local-update crash boundary is reconciled safely.

## Actual restart drill

The drill starts an application against a fresh persistent H2 database, creates a payment, commits success at the fake provider, and deliberately leaves the application payment pending. It then forcibly kills the process and restarts against the same database with workers enabled.

The restarted application recovered the original payment and produced exactly one simulated charge, one success event and one fulfilment record. Repeated callback and reconciliation requests did not duplicate those records.

Run again with:

```bash
./mvnw package
python scripts/restart_smoke_test.py
```

## Issue found and corrected

The first forced-kill drill failed because recently committed H2 state was not retained with its default delayed-write configuration. Configuring `WRITE_DELAY=0` corrected the local persistence behaviour, and the same drill passed.

## Limits

These checks establish the demonstrated local behaviour. They do not establish production throughput, availability, real payment-provider guarantees, SQS delivery behaviour, automatic refunds, or PostgreSQL durability under a process kill. The automated scenarios, including the concurrency ones, have passed on PostgreSQL 16; that is a test-suite result, not a load or failure-injection result.

The fake provider commits in a separate database transaction but lives in the same application and database server. A real provider failure boundary must be tested over a separate network/process when that integration is implemented.
