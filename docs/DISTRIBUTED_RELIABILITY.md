# Distributed reliability notes

This note documents the reliability mechanisms in the current API/worker path. The delivery contract is **at least once**. The design makes effects idempotent; it does not claim exactly-once delivery.

## State and attempt lifecycle

- The API commits `analysis_job` and its `outbox_event` in one PostgreSQL transaction.
- New outbox messages use versioned JSON (`version=2`, `jobId`) and carry the outbox UUID as both RabbitMQ `messageId` and `correlationId`. The exchange/queue names also moved to v2 because RabbitMQ durable queue arguments cannot be changed in place; no old queues are deleted. Consumers accept v1 and v2 payloads so existing pending outbox rows can drain through the new exchange.
- A consumer claims work with one conditional SQL update: only `QUEUED` jobs with fewer than three analysis attempts can transition to `RUNNING`. The update increments the attempt number and sets a ten-minute lease.
- That attempt number is the fencing token. Result writes require `status=RUNNING`, the same attempt number, and an unexpired lease. Recovery/cancellation changes the state before a stale worker can commit; the old attempt then becomes a no-op.
- `finding(job_id, ordinal)` and `analysis_run(job_id, attempt)` uniqueness constraints are the final duplicate guards. The status transition and finding writes share a PostgreSQL transaction.
- A running cancellation is serialized by locking the job row. If cancellation wins, it closes the attempt and a late worker cannot publish findings. If result commit wins first, cancellation returns conflict rather than rewriting a completed job.

## Retry and delivery limits

- Analysis failures are classified conservatively: source path/parse errors are permanent; I/O failures are transient. Unknown failures default to permanent rather than retrying indefinitely.
- There are at most three persisted analysis attempts. Transient failures create a new outbox row with an `available_at` time using exponential delay: 1 second after attempt 1 and 2 seconds after attempt 2. A third failed analysis is terminal. The outbox publisher changes `RETRY_PENDING` back to `QUEUED` only after broker confirmation.
- Publisher failures (including unroutable messages) keep the outbox row pending, store an error and attempt count, and use a persisted capped exponential delay (2 seconds doubling to a 256-second ceiling). Pending rows are claimed using `FOR UPDATE SKIP LOCKED`; publication batches are deliberately small.
- Work and dead-letter queues are durable quorum queues. The work queue's RabbitMQ `x-delivery-limit=5` bounds infrastructure redeliveries (for example, repeated database exceptions before a job can be claimed). Malformed, unknown, permanent-failure, and exhausted-analysis messages are rejected without requeue and routed to the durable DLQ.
- Recovery scans expired `RUNNING` leases. It either schedules a persisted analysis retry or records terminal failure at the attempt limit. Stale `QUEUED` jobs with no pending outbox row get up to three persisted dispatch recoveries; after that they fail instead of being republished forever.

## Outbox publication semantics

The publisher waits for correlated publisher confirms and checks returned messages. A broker ACK with an unroutable return is not treated as publication success. If the broker accepts a message and the API process dies before the database marks `published_at`, the event can be published again after restart. A duplicate consumer claim/completion is safe, so this is deliberately at-least-once.

Publisher confirm and the PostgreSQL update cannot be made one atomic transaction across RabbitMQ and PostgreSQL. There is a duplicate window after broker acceptance and before the outbox commit; idempotency is the mechanism for that window.

## Local verification

Run `JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64 mvn --batch-mode verify` from the repository root. `DistributedBrokerIntegrationTest` starts PostgreSQL and RabbitMQ using Testcontainers, enables two simultaneous listener consumers, and tests:

- normal HTTP → outbox → RabbitMQ → worker → persisted findings;
- concurrent duplicate deliveries and a failure after result commit but before ACK;
- malformed-message DLQ routing and exhaustion of transient analysis retries;
- cancellation while analysis is blocked;
- an unroutable publication followed by binding restoration and outbox recovery.

`JobStoreIntegrationTest` starts a fresh PostgreSQL container and tests Flyway, the outbox transaction, duplicate claims/completions, lease recovery/fencing, and bounded recovery of stale queued dispatches.

## Known limits / not yet demonstrated

- The concurrency test uses two listener consumers in one test application process. A separate two-JVM worker test is still needed.
- The post-commit/pre-ACK crash is an injected exception that causes a real broker NACK/redelivery, not an OS process kill.
- RabbitMQ shutdown/restart and PostgreSQL shutdown/restart are not yet automated through a network fault proxy. Phase II had a local manual RabbitMQ outage/recovery smoke run; that is not a substitute for these tests.
- The DLQ is a durable quarantine queue with no automated redrive/admin UI or retention policy. Messages remain for operator inspection. The old v1 RabbitMQ queue is not deleted or consumed by the v2 worker; its ready/unacknowledged depths were zero in the local environment when inspected. Any old ready messages in another deployment require a deliberate operator-managed migration before the topology rename.
- The lease is ten minutes and currently has no heartbeat. Fencing protects data integrity, but very long analyses can be recomputed after lease expiry.
- Retry ceilings are code defaults rather than externally configurable policies. The API has no auth and remains for trusted local networks only.
