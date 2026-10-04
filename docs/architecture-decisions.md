# Architecture decisions

## ADR 001 — Begin with a modular monolith

**Decision:** Keep order, payment, inventory and consumer modules in one Spring Boot application for the first local prototype.

**Why:** Validate payment correctness and recovery without introducing network and deployment complexity at every internal boundary.

**Trade-off:** This does not yet prove independently deployable services, independent scaling, or resilience between Orders and Payments. Those boundaries will be introduced deliberately and tested.

## ADR 002 — Persist before contacting the provider

**Decision:** Commit the pending payment, client-generated reference and recovery job before submission. Call the provider after releasing application database locks.

**Why:** A crash or timeout leaves enough durable information to discover the outcome. A remote charge cannot be rolled back by the application database transaction.

**Trade-off:** A crash before submission also leaves a pending record. The reconciler must distinguish no provider record from an in-progress provider payment, using the provider's contract.

## ADR 003 — Serialize finalization using a row lock

**Decision:** Lock the order row and re-read the payment state before handling a final result.

**Why:** Callback and worker share the same lock. The first transition records its event; the second sees the terminal result and returns.

**Trade-off:** Contention is concentrated on one order. Keep transactions short. An atomic conditional update with carefully designed dependent writes is an alternative.

## ADR 004 — Transactional outbox and consumer idempotency

**Decision:** Record a successful payment and the corresponding outbox event atomically. The local consumer deduplicates by order ID.

**Why:** Recovery must survive a crash between committing a payment and delivering its notification. Queue redelivery must not repeat fulfilment.

**Trade-off:** The first dispatcher and consumer share a database transaction. That simplifies local delivery but does not model a separate broker's acknowledgement boundary. Later SQS delivery must tolerate publish/ack duplicates and preserve consumer deduplication.

## ADR 005 — Durable jobs with leases

**Decision:** Use a database work table with due times, expiring leases and ownership tokens.

**Why:** Work survives restart and an abandoned claim becomes eligible again. `FOR UPDATE SKIP LOCKED` allows separate workers to claim different rows.

**Trade-off:** Database polling, indexing and cleanup need tuning at scale. The first prototype uses bounded batches and a fixed thirty-second lease; real provider timeouts must be lower than the lease or ownership must be renewed.

## ADR 006 — Separate stock expiry from financial certainty

**Decision:** Release an expired reservation but continue reconciling unknown payment outcomes. Late success produces a durable refund-review request.

**Why:** Time passing proves that the hold expired, not that a payment failed.

**Trade-off:** Refund operations are not automated in this version. A production release requires an idempotent refund workflow, reconciliation and operational alerts.

## ADR 007 — Snapshot outage reservation capacity

**Decision:** On outage onset, allow new outage reservations up to half the currently available units per product. Track outstanding outage reservations separately.

**Why:** Protect fulfilment for accepted pending orders while leaving inventory for normal operation after recovery.

**Trade-off:** The demonstration serializes outage changes and checkout using one control-row lock. It favours clarity over throughput; a production inventory design should use per-product coordination and a versioned outage policy.

## ADR 008 — Verify simulated callbacks through lookup

**Decision:** Treat the demo callback as a notification and query the fake provider for its result.

**Why:** A client-supplied “success” value should not be enough to mark payment successful.

**Trade-off:** This adds a lookup and cannot process a callback while lookup is unavailable. Production callbacks additionally require signature verification, timestamp/replay checks and durable ingestion before acknowledgement.
