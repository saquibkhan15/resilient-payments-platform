#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"
exec java -jar runnable/resilient-payments-0.1.0.jar
