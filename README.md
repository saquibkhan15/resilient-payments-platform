# Resilient Payments Platform

**A checkout prototype that prevents duplicate charges and recovers uncertain payment outcomes.**

Java 17 · Spring Boot · SQL transactions · Idempotency · Transactional outbox · Recovery workers

**Stage:** private development prototype. No real payments, card data, AWS deployment or production readiness claim.

## Reading guide

- **Understand the design:** start with the business rules, architecture and payment flows below.
- **Try it locally:** jump to [Run locally](#run-locally) and [Demonstrate the recovery flow](#demonstrate-the-recovery-flow).
- **Assess the evidence:** read [Validation](#validation) and [What remains before public portfolio release](#what-remains-before-public-portfolio-release).

## Why this project exists

A customer submits a payment. The provider charges them, but its response never arrives. Retrying with a new reference can charge twice; declaring failure can lose a valid payment. This project keeps the outcome pending, reconciles using the original reference, and records a successful payment and its notification atomically.

In plain terms: the application remembers what it tried to do, checks what actually happened, and safely resumes work instead of blindly charging the customer again.

The business decisions came from requirements and architecture discussions with Saquib. Implementation and documentation were developed with AI assistance. The portfolio should explain the decisions, trade-offs and demonstrated behaviour honestly.

## Design ownership and AI assistance

I defined the checkout and payment-recovery requirements and proposed the core application flow, including pending-payment handling, duplicate prevention, inventory reservations and automatic reconciliation. Architecture decisions were refined through design reviews with AI, which generated the implementation, documentation and automated tests. I reviewed the application behaviour by running the local scenarios.

## Business scope and rules

This project focuses on reliable checkout and payment recovery. The browser screen provides a small product/cart demonstration rather than a complete commerce platform.

| Requirement | Implemented behaviour |
|---|---|
| Keep browsing available during a provider outage | Product browsing and cart preparation do not call the provider |
| Protect fulfilment for accepted orders | Reserve available stock at checkout |
| Limit outage reservations | New outage reservations are limited to 50% of available stock at outage onset, per product |
| Make price validity explicit | Snapshot the checkout price for the four-hour reservation window |
| Show honest payment status | A timeout leaves confirmation pending |
| Prevent duplicate payments | Repeated Pay while pending returns the existing attempt |
| Recover automatically | A durable worker reconciles the payment with the provider |
| Handle reservation expiry | Release stock; continue checking an unknown payment |
| Handle late success | Create a refund-review request instead of fulfilment |

The prototype supports one product per order, integer minor-unit prices and one demo currency (USD). Four hours and the 50% policy are provisional business choices documented in [the specification](docs/specification.md).

## Architecture

```mermaid
flowchart TD
    UI["Local checkout demo"] --> API["Order and payment API"]
    API --> DB["Application database"]
    API --> PROVIDER["Simulated payment provider"]
    DB --> WORKER["Recovery worker"]
    WORKER --> PROVIDER
    WORKER --> DB
    DB --> OUTBOX["Outbox dispatcher"]
    OUTBOX --> CONSUMER["Fulfilment or refund review"]
    CONSUMER --> DB
```

This is a **modular monolith**: one Spring Boot application with components for orders, payments, recovery and event delivery. Arrows show calls and database access, not a deployed network topology. The dispatcher polls the outbox; the worker claims due jobs from the database.

The fake provider commits its result in a **separate transaction** so tests can reproduce a successful charge followed by failure to update the local payment. It shares the application process and database server for local convenience. This models a transaction boundary; it does not yet establish resilience to a separate provider's network or infrastructure failures.

## Components and responsibilities

| Component | Responsibility | Code |
|---|---|---|
| Browser demo | Product selection, checkout, status and failure controls | [index.html](src/main/resources/static/index.html) |
| API | Validate requests and expose order/payment operations | [ApiController.java](src/main/java/dev/saquib/payments/ApiController.java) |
| Payment service | Reserve stock, create attempts, reconcile and finalize results | [PaymentService.java](src/main/java/dev/saquib/payments/PaymentService.java) |
| Fake provider | Apply simulated outcomes and enforce reference uniqueness | [ProviderSimulator.java](src/main/java/dev/saquib/payments/ProviderSimulator.java) |
| Recovery worker | Claim jobs, query provider, back off and handle DLQ | [RecoveryWorker.java](src/main/java/dev/saquib/payments/RecoveryWorker.java) |
| Outbox dispatcher | Deliver events to an idempotent local consumer | [OutboxDispatcher.java](src/main/java/dev/saquib/payments/OutboxDispatcher.java) |
| SQL storage | Orders, payments, inventory, jobs, events and consumer records | [schema.sql](src/main/resources/schema.sql) |

## Normal payment flow

```mermaid
sequenceDiagram
    participant C as Customer
    participant A as Application
    participant D as Database
    participant P as Fake provider
    C->>A: Create order with checkout key
    A->>D: Reserve stock and save order
    D-->>A: Commit order
    C->>A: Pay for order
    A->>D: Save pending attempt, reference and recovery job
    D-->>A: Commit before provider call
    A->>P: Submit using saved reference
    P-->>A: Verified success
    A->>D: Lock order and re-read payment
    A->>D: Save success and outbox event together
    D-->>A: Commit transaction
    A-->>C: Payment confirmed
    Note over A,D: Dispatcher later creates one fulfilment record
```

The application releases its database locks before contacting the provider. A slow response therefore does not hold an order row locked throughout the provider call.

## Timeout and recovery flow

**A timeout means “outcome unknown”, not “payment failed”.**

```mermaid
flowchart TD
    TIMEOUT["Provider response times out"] --> PENDING["Keep confirmation pending"]
    PENDING --> CLAIM["Worker claims durable job"]
    CLAIM --> LOOKUP["Look up original reference"]
    LOOKUP --> RESULT{"Provider result?"}
    RESULT -->|"Successful"| HOLD{"Reservation valid?"}
    HOLD -->|"Yes"| FULFIL["Save success and fulfilment event"]
    HOLD -->|"No"| REFUND["Save success and refund-review event"]
    RESULT -->|"Declined"| DECLINE["Save decline and release stock"]
    RESULT -->|"Processing or unavailable"| WAIT["Delay and check again"]
    WAIT --> CLAIM
    RESULT -->|"No record found"| WINDOW{"Order window still open?"}
    WINDOW -->|"Yes"| RETRY["Retry using original reference"]
    RETRY --> LOOKUP
    WINDOW -->|"No"| STOP["Close attempt without a new charge"]
```

The no-record path depends on the **simulator's strongly consistent lookup and idempotent submission contract**. A real provider's lookup consistency, reference-retention period and retry rules must be verified before applying this policy.

### What if the application crashes?

The reference and recovery job were committed before submission. On restart, the worker can find the pending attempt and query the provider. A job claimed by a crashed worker becomes eligible again after its lease expires.

The restart drill kills the process after the fake provider commits success but before the application finalizes payment. Recovery produces one charge, one event and one fulfilment record.

## Payment states and customer experience

```mermaid
stateDiagram-v2
    [*] --> CONFIRMATION_PENDING: Persist before submission
    CONFIRMATION_PENDING --> CONFIRMATION_PENDING: Timeout or processing
    CONFIRMATION_PENDING --> SUCCEEDED: Verified success
    CONFIRMATION_PENDING --> DECLINED: Definitive unsuccessful outcome
    SUCCEEDED --> [*]
    DECLINED --> [*]
```

| Situation | Customer experience | Backend action |
|---|---|---|
| Order created, no attempt yet | Pay available | Stock and price are held |
| Confirmation pending | Explain payment is being checked; disable Pay again | Return existing attempt on repeated requests |
| Payment successful | Show confirmation; keep Pay disabled | Record success once and create its event |
| Payment declined | Allow retry while eligible | Re-reserve available stock, then create a new attempt |
| Hold expired, payment unknown | Show expiry and continuing payment review | Release stock without inventing a decline |
| Late success | Explain refund handling is required | Save refund review; do not fulfil |

Success is terminal for charging **that attempt**, not the entire financial lifecycle. Refunds and chargebacks need separate records and states. A new attempt after definitive decline receives a new reference; retries of an uncertain submission keep the original reference.

## Implemented guarantees

| Behaviour | Implementation |
|---|---|
| Repeated checkout request | Unique checkout key; reject reuse with a changed payload |
| Repeated Pay while pending | Return the existing attempt; do not submit a fresh payment |
| Unknown provider result | Durable pending payment and recovery job exist before submission |
| Provider retry | Reuse the original payment reference and unchanged amount |
| Callback and poll race | Order-row lock; re-read payment status inside the transaction |
| Reliable success notification | Payment result and outbox insert commit together |
| Duplicate fulfilment delivery | Order lock and unique fulfilment key |
| Worker dies while processing | Durable job with an expiring lease and lease token |
| Poison processing failures | Five technical failures lead to DLQ; manual redrive after remediation |
| Provider stays unavailable | Backoff and continued reconciliation; no false payment decline |
| Expired stock hold, late successful payment | Refund-review event; no fulfilment against released stock |

The **outbox** is a durable list of notifications to deliver. It closes the gap where payment succeeds locally but the application crashes before notifying fulfilment.

The local dispatcher and consumer currently share a database transaction. A separate queue will introduce publish/acknowledgement boundaries and possible redelivery; consumer idempotency must remain. This prototype does not claim exactly-once network delivery.

## Run locally

Use a **Java 17+ JDK** and **Maven 3.6.3+**. The default uses a persistent H2 database, so Docker is optional.

```bash
mvn test
mvn spring-boot:run
```

Open http://localhost:8080 for the demo and http://localhost:8080/actuator/health for health.

The downloadable package also includes a prebuilt JAR. For the fastest first demo, use Java 17+ and run:

```bash
java -jar runnable/resilient-payments-0.1.0.jar
```

On Windows you can also run `start-demo.cmd`. The generated JAR is excluded from Git; the Maven source remains the canonical project.

The database is saved under `data/`. Stop the application before deleting that folder to reset the local demo. Tests use an isolated in-memory database and do not modify this data.

### Run with PostgreSQL

Set `DB_PASSWORD` to your own local development password before running Compose. Do not commit it.

```bash
export DB_PASSWORD='your-local-development-password'
docker compose up -d
export DB_URL='jdbc:postgresql://localhost:5432/payments'
export DB_USER='payments'
mvn spring-boot:run
```

PowerShell equivalents:

```powershell
$env:DB_PASSWORD = 'your-local-development-password'
docker compose up -d
$env:DB_URL = 'jdbc:postgresql://localhost:5432/payments'
$env:DB_USER = 'payments'
mvn spring-boot:run
```

The schema is initialised on startup using `CREATE TABLE IF NOT EXISTS`; versioned migrations will be added before AWS deployment.

## Demonstrate the recovery flow

1. In the demo, select **Charge then timeout** and click **Apply behaviour**.
2. Create an order, then click **Pay**.
3. The payment initially shows `CONFIRMATION_PENDING` and Pay remains disabled.
4. The worker looks up the original payment reference and finds the successful charge.
5. The payment becomes `SUCCEEDED`, with one outbox event and one fulfilment record.

For a longer outage, select **Unavailable** and enable the outage reservation rule. Create and pay for an order, then restore **Normal** mode. Recovery happens automatically.

For a delayed outcome, select **Processing**, pay, and use the demo control to complete that payment. Triggering the callback and polling repeatedly must still produce only one fulfilment record.

### Other simulator scenarios

| Behaviour | Expected result |
|---|---|
| Normal | Payment confirms and one fulfilment record appears |
| Timeout before charge | Starts pending; after switching to Normal, worker submits using the original reference |
| Processing; delayed result | Remains pending until completed using the demo control |
| Decline | Releases stock; an eligible customer can make a new attempt |
| Unavailable | Remains pending with backoff; recovery resumes after Normal is restored |

Apply each behaviour before testing. Enable **Apply outage stock-reservation limit** to exercise the 50% rule. A reservation-limit message is distinct from an actual out-of-stock condition.

Expand **Inspect recovery and event records** to see jobs, outbox events, provider charge counts, fulfilments and refund-review requests. These records demonstrate the outcome; they do not perform shipping or real refunds.

The four-hour expiry, simultaneous callbacks, rollback and technical-failure DLQ scenarios are covered by automated tests.

## API reference

| Method | Path | Purpose |
|---|---|---|
| GET | `/api/products` | Browse products and available stock |
| POST | `/api/orders` | Checkout and reserve stock; body: `checkoutKey`, `sku`, `quantity` |
| GET | `/api/orders/{id}` | Read order state |
| POST | `/api/orders/{id}/pay` | Start or read the current payment attempt |
| GET | `/api/payments/{id}` | Read payment state |
| POST | `/demo/provider` | Set simulator mode and outage flag |
| POST | `/demo/provider/payments/{id}/complete` | Complete a processing payment |
| POST | `/demo/callbacks/{id}` | Simulate callback; verify result by querying provider |
| POST | `/demo/reconcile/{id}` | Reconcile one attempt manually |
| POST | `/demo/workers/run` | Run one worker pass and dispatch outbox |
| POST | `/demo/recovery/{id}/redrive` | Redrive a DLQ job after fixing its cause |
| GET | `/demo/status` | Inspect jobs, outbox, fulfilments and refund requests |

## Validation

| Executed check | Result |
|---|---|
| Automated H2 scenarios | **19 passed; 0 failures; 0 errors** |
| Forced process kill and recovery | Passed with persistent H2 and immediate writes |
| HTTP health, request replay and input validation | Passed |
| Demo serving and JavaScript syntax | Passed |
| Rendered browser interaction testing | Not performed |
| PostgreSQL-specific integration and restart tests | Pending |

Run `mvn test` for failure, idempotency, inventory and concurrency scenarios. See [validation.md](docs/validation.md) for actual results and their limits, and [the test source](src/test/java/dev/saquib/payments/PaymentScenariosTest.java).

Run the process-restart drill after building:

```bash
mvn package
python scripts/restart_smoke_test.py
```

Or use the supplied application:

```bash
python scripts/restart_smoke_test.py runnable/resilient-payments-0.1.0.jar
```

To run the same database scenarios against a **dedicated, disposable PostgreSQL test database**, set `TEST_DB_URL`, `TEST_DB_USER`, and `TEST_DB_PASSWORD`, then run `mvn test`. The tests delete their application tables' contents. Never point those variables at a database containing data you need.

The optional `portable-compiler` Maven profile uses the Eclipse compiler for an environment with a Java runtime but no `javac`; normal local development should use a JDK and plain `mvn test`.

## What remains before public portfolio release

| Stage | Planned additions | Evidence to produce |
|---|---|---|
| Database and build hardening | PostgreSQL validation, migrations, CI and dependency review | Repeatable builds and database failure tests |
| Distributed boundaries | Separate provider process, queue delivery and service boundaries | Redelivery and network-failure drills |
| Security | Customer authorization, secrets handling and signed callbacks | Access-control and callback-verification tests |
| AWS deployment | Networking, load balancing, compute, database and scaling | Deployment diagrams, infrastructure code and cost estimates |
| Operations | Metrics, tracing, alarms and runbooks | Observable failure drills and recovery evidence |
| Financial completion | Idempotent refund execution and reconciliation | Refund retry and recovery tests |

ECS/Fargate, ALB, RDS/PostgreSQL and SQS are **candidate components**, not currently deployed infrastructure or final decisions. Service choices and costs will be evaluated as prerequisites are completed.

The remaining release work includes:

- PostgreSQL execution of the integration suite and the restart drill.
- Authentication, per-customer authorization and signed provider callbacks.
- Real provider contract: lookup guarantees, idempotency retention, timeout/cancellation behaviour.
- Automatic refunds with their own idempotency and reconciliation lifecycle.
- Separate queue/service boundaries, production observability, bounded retention and pagination.
- Flyway migrations, CI, dependency review and repeatable container builds.
- AWS network, IAM, deployment, scaling, secrets and cost design.
- Load tests and failure drills with documented evidence.

The demo binds to localhost and has unauthenticated simulator controls. Keep it local until the security controls are implemented.

The persistent H2 URL sets `WRITE_DELAY=0`. The actual process-kill drill exposed loss of recent commits with the default buffered-write setting; the corrected setting passed the drill. This local result does not substitute for PostgreSQL durability testing.

## Project documents

- [Business rules and state flow](docs/specification.md)
- [Architecture decisions and trade-offs](docs/architecture-decisions.md)
- [Action tracker](docs/action-items.md)
- [Validation evidence](docs/validation.md)

## Primary technical references

- [Spring Boot system requirements](https://docs.spring.io/spring-boot/3.5/system-requirements.html)
- [PostgreSQL SELECT and locking clauses](https://www.postgresql.org/docs/16/sql-select.html)

Framework dependencies are pinned for reproducibility. A fresh dependency/security review is part of the release work.
