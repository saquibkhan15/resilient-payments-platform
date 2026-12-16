#!/usr/bin/env bash
# Builds the app on first run (needs a Java 17+ JDK; Maven is downloaded by the wrapper), then starts it.
set -euo pipefail
cd "$(dirname "$0")"
if [ ! -f target/resilient-payments-0.1.0.jar ]; then
  echo "Building the application. The first build downloads dependencies and takes a few minutes..."
  ./mvnw -q -DskipTests package
fi
echo "Starting at http://localhost:8080 . Press Ctrl+C to stop."
exec java -jar target/resilient-payments-0.1.0.jar
