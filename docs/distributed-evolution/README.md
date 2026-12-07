# Distributed evolution

[Documentation](../README.md) · [Interactive case study](https://paranoia-launcher-engineering-case.vercel.app/)

This guide explains the distributed design presented in the case study. The public `main` contains the prototype; use the [local setup guide](../local-execution/README.md) for what you can run from this checkout.

## Two gaps, two failure modes

1. **Job stored, message missing.** PostgreSQL commits the job, but RabbitMQ is unavailable before it can accept the message. The job exists and no worker has been notified.
2. **Result stored, acknowledgement missing.** The worker commits its findings and dies before acknowledging the delivery. RabbitMQ can deliver that message again.

```mermaid
flowchart LR
    A[Analysis API] -->|"1 · Store job and event in one transaction"| B[(PostgreSQL)]
    B -->|"2 · Read pending event"| C[Outbox publisher]
    C -->|"3 · Publish and await confirmation"| D[RabbitMQ]
    D -->|"4 · Deliver job"| E[Worker]
    E -->|"5 · Commit findings and state"| B
    E -->|"6 · Acknowledge delivery"| D
```

| Mechanism | What it protects | Limit |
| --- | --- | --- |
| Transactional outbox | The job and the intent to publish are stored together | Publishing again can produce duplicate messages |
| Atomic claim and idempotent consumer | Redelivery does not commit the result a second time | Messages can still be delivered more than once |
| Lease and attempt-based fencing | Another worker can recover an expired job; writes from the stale attempt are rejected | A stale worker can continue computing until it stops |
| Backoff and dead-letter queue (DLQ) | Transient failures can be retried; invalid or exhausted deliveries are isolated | A dead-lettered task still needs investigation |
| Optional Redis cache | Equivalent inputs can reuse findings via a content-based key | The analysis can run without Redis; speed depends on the workload |
| Metrics and dashboards | Waiting time, attempts, queue, outbox, and cache activity can be observed | Metrics report instrumented behavior under the observed conditions |

## Follow the case study

1. [Architecture](https://paranoia-launcher-engineering-case.vercel.app/#architecture) follows a request from the API to a worker.
2. [Failure Lab](https://paranoia-launcher-engineering-case.vercel.app/#failure-lab) simulates broker downtime, a crash between commit and ACK, and lease expiry.
3. [Measurements](https://paranoia-launcher-engineering-case.vercel.app/#measure) and the [evidence register](https://paranoia-launcher-engineering-case.vercel.app/#evidence) distinguish verified, documented, experimental, and planned work. Some records describe backend runs outside the public checkout.
4. [Engineering decisions](https://paranoia-launcher-engineering-case.vercel.app/#decisions) explains the trade-offs behind the design.
