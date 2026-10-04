# Project specification — local prototype v0.1

## Business problem

Protect customers from duplicate charges and lost payment outcomes during a payment-provider outage. Preserve browsing and cart activity, provide honest status, and recover automatically when possible.

## Decisions agreed with Saquib

| Decision | Rule |
|---|---|
| Availability | Browsing and cart remain available during payment outages |
| Price | Cart price is indicative; checkout snapshots the price for the order's reservation window |
| Pending period | Four-hour stock reservation window, provisionally selected from the discussed three-to-four hours |
| Stock assurance | Reserve actual units at checkout; do not promise fulfilment without a reservation |
| Outage policy | Up to 50% of each product's available stock at outage onset may enter new pending reservations |
| Recovery | Internal worker reconciles pending payments automatically |
| Source of truth | Payment state lives in the database from the start |
| Pending UI | Show “Payment confirmation pending”; disable Pay again |
| Backend enforcement | Pending repeats return the same attempt regardless of the UI |
| Provider correlation | Generate and persist the payment reference before submission |
| Retry safety | Retry an unknown submission only with the original reference under a verified provider contract |
| Concurrency | Lock the specific order row and re-read the payment before finalizing |
| Notification | Final payment update and outbox event share one transaction |
| Duplicate delivery | Fulfilment deduplicates by order ID |

## Explicit prototype assumptions to review

These are implementation choices, not claims of additional requirements already supplied by Saquib.

- One product per order, integer minor-unit prices, one demo currency (USD), no tax or shipping calculation.
- The price snapshot and stock reservation both expire after four hours; pricing policy can later be separated.
- A payment still unknown after four hours remains pending for reconciliation while its order expires and stock is released.
- A successful payment arriving after reservation expiry goes to refund review. The prototype does not automatically issue a refund or re-reserve stock.
- A definitive decline releases stock. A new attempt on the same order is allowed before its original expiry if stock can be reserved again.
- The fake provider exposes strongly consistent lookup by client reference, retains references, and applies at most one charge per reference.
- Provider final results are immutable in this simulator. Real refunds, chargebacks and provider corrections need a separate lifecycle.
- Recovery backoff starts at five seconds and caps at sixty seconds. Five **technical** processing failures lead to DLQ; routine provider unavailability does not.
- No alternative payment-provider failover is implemented; an unknown payment must never be silently routed to another provider.

## Payment state flow

```mermaid
stateDiagram-v2
    [*] --> CONFIRMATION_PENDING: Persist before sending
    CONFIRMATION_PENDING --> CONFIRMATION_PENDING: Timeout or processing
    CONFIRMATION_PENDING --> SUCCEEDED: Verified provider success
    CONFIRMATION_PENDING --> DECLINED: Definitive provider decline
    SUCCEEDED --> [*]
    DECLINED --> [*]
```

`DECLINED` is terminal for one attempt. A customer-authorized retry creates a new attempt and reference. Reconciliation of the original unknown attempt preserves its reference.

Payment success is terminal **for charging this attempt**, not for the entire financial lifecycle. Refunds and chargebacks require separate records and states.

## Order state flow

| Current situation | Order state | Customer message |
|---|---|---|
| Stock held, payment not yet confirmed | `AWAITING_PAYMENT` | Awaiting payment / confirmation pending |
| Verified success within hold window | `PAID` | Payment confirmed |
| Provider definitively declined | `PAYMENT_DECLINED` | Payment declined; retry if still eligible |
| Hold expired | `EXPIRED` | Reservation expired; payment may still be under review |
| Success discovered after hold expiry | `REFUND_REQUIRED` | Payment received; refund handling required |

## Acceptance criteria

1. Repeating checkout does not reserve twice.
2. Repeating Pay while pending does not create another attempt.
3. Timeout after charge recovers one successful payment with one provider charge.
4. A concurrent callback and poll create one success event.
5. Payment and outbox state cannot commit independently.
6. Duplicate consumer delivery creates one fulfilment record.
7. Parallel reservations cannot oversell stock.
8. An abandoned worker lease is reclaimable.
9. Reservation expiry does not fabricate a payment decline.
10. Late success creates a refund-review record rather than fulfilment.
11. Outage reservations respect the per-product 50% quota.
12. Technical failures can be dead-lettered and redriven after remediation.

## AWS direction, deferred

ECS/Fargate, ALB, private application subnets, controlled outbound access, RDS/PostgreSQL, SQS, CloudWatch and secrets management are candidate building blocks. Final choices, IAM boundaries, availability targets and cost limits will be documented after the relevant study sections and deployment requirements are established.
