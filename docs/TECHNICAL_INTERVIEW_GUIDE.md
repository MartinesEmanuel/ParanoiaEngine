# Technical interview guide — Paranoia Launcher

This guide is tied to the current code. Distinguish implemented-and-tested behavior from planned or partial work when discussing it.

## Distributed processing and delivery semantics

### Why use a Transactional Outbox?

**Answer:** Creating a PostgreSQL job and publishing directly to RabbitMQ is a dual-write problem: the database commit and broker publish cannot share one ACID transaction. Here, `JobStore.create` persists `analysis_job` and `outbox_event` in one PostgreSQL transaction. `OutboxPublisher` claims pending rows with `FOR UPDATE SKIP LOCKED`, publishes persistent messages, waits for confirms/returns, and then marks the row published. If publish succeeds but the database commit fails, it can publish again. The contract is at-least-once, not exactly-once.

**Files:** `paranoia-distributed/src/main/java/com/paranoia/distributed/JobStore.java`, `OutboxPublisher.java`; V1/V2 migrations.

**Test:** `DistributedBrokerIntegrationTest.outboxRetriesUnroutablePublicationAndRecoversAfterBindingReturns`.

### Why can’t publisher confirms provide exactly-once delivery?

A broker confirm does not atomically commit the outbox row. A crash after broker acceptance and before `published_at` commits leaves the row eligible for republishing. A stable outbox event ID is carried in message/correlation IDs; the job claim transition and database uniqueness guards make duplicate effects a no-op.

### How is an unroutable publication handled?

Publisher returns are enabled and mandatory routing is set. The publisher treats a negative confirm or returned message as failure, increments persisted publication attempts, writes a bounded error and moves `available_at` using exponential delay. An integration test removes the binding, observes the pending event, restores the route, and waits for completion.

### How are retries bounded?

Analysis retries are persisted in the job attempt count and capped at three total analysis attempts. Transient I/O errors are retried; invalid paths, parse errors and unknown failures default to terminal. Retry events use an outbox `available_at` delay. Rabbit quorum queues separately cap broker redelivery at five for infrastructure NACKs and dead-letter exhausted/poison deliveries.

Do not multiply client retries, Spring retries and Rabbit retries without calculating the combined attempt budget. The project currently has application retry, outbox retry, and quorum redelivery as distinct failure domains.

### What does the DLQ mean here?

The durable DLQ is a quarantine, not an automatic retry queue. Malformed contracts, unknown job IDs, permanent analysis failures and exhausted analyses are rejected without requeue. There is no redrive UI or retention policy yet; an operator must inspect messages before any manual recovery.

### What is the fencing token?

The monotonically incremented job attempt is the fencing token. A worker claims only `QUEUED` jobs with attempts below the cap and receives its attempt number. Result commits require that the job is still `RUNNING`, the attempt number still matches, and the lease has not expired. A worker from an expired/recovered run cannot commit after a newer attempt or cancellation changes state.

**Test:** `JobStoreIntegrationTest.expiredLeaseSchedulesRetryAndFencesTheOldWorker`.

### Why use both a lease and a fencing token?

The lease detects abandoned `RUNNING` state after a worker stops. The fencing token prevents an old, slow worker from writing after recovery has scheduled a newer attempt. Lease expiry alone cannot stop a process that is still running. The current lease is ten minutes and has no heartbeat; long analyses may be recomputed, although stale results are fenced.

### Is cancellation guaranteed to stop JavaParser immediately?

No. The API atomically changes state and closes the attempt. The analyzer can continue consuming CPU until it returns, but `complete` cannot write findings after cancellation wins. This is a consistency guarantee, not cooperative CPU cancellation.

**Test:** `DistributedBrokerIntegrationTest.cancellationDuringAnalysisWinsWithoutPersistingPartialFindings`.

### What is covered with real infrastructure?

Tests use Testcontainers PostgreSQL and RabbitMQ. They cover normal processing, duplicate delivery, two concurrent listener consumers in one test JVM, injected failure after result commit before ACK, invalid messages, bounded analysis retry/DLQ, running cancellation, unroutable outbox recovery, Flyway, lease fencing, and stale dispatch recovery.

**Not covered yet:** a separate worker JVM competing with another JVM, abrupt OS process termination, automated PostgreSQL outage/restart, RabbitMQ stop/restart using a proxy, and full worker restart recovery. Two listener consumers are not equivalent to two processes.

## Redis cache

### How is the cache key built?

`AnalysisCacheKey` hashes sorted Java relative paths and file bytes plus serialization version, analyzer version, rules version, analysis configuration, and isolation scope. It does not key on absolute path alone. The key is namespaced and contains only the digest, not source text.

### Why is PostgreSQL still authoritative?

Redis is optional and stores only deterministic analysis output with a TTL and size bound. The worker always persists job state/findings in PostgreSQL. A cache miss or Redis error runs the analyzer and follows the normal PostgreSQL transaction path.

### How is cache stampede controlled?

A Redis `SET NX` lease on a key-specific lock admits one analyzer. Other workers wait briefly for the cache fill. If the lease holder does not fill the cache within the bounded wait, the waiter computes locally rather than blocking indefinitely. Lock release checks the owner token atomically.

### What happens when Redis is unavailable?

Connection errors become cache misses; lock acquisition falls back to local work and cache writes are skipped. There are no retry loops in the analyzer. The cache integration suite validates a real Redis container, expiry, version mismatch, lock ownership, cold/warm equivalence, key variation and analysis when the client points to an unavailable endpoint.

### What performance claim is safe?

The benchmark harness measures the end-to-end HTTP/job path. A small no-cache baseline was recorded in `docs/PERFORMANCE_BENCHMARKS.md`; it is not parser-only and has too few samples for reliable tail-latency claims. No Redis speedup claim is made until cold/warm runs on larger datasets are captured under comparable conditions.

**Files:** `AnalysisCacheKey.java`, `AnalysisResultCache.java`, `RedisAnalysisResultCache.java`, `JavaParserSourceAnalysis.java`.

## Observability and quality

### What metrics are available?

Actuator/Micrometer exports HTTP/JVM/Hikari metrics. Custom low-cardinality metrics include job lifecycle counters, retries, redeliveries, queue wait and analysis duration, outbox publication/failures/backlog, Redis hits/misses/failures, and queue ready depth. Labels do not contain job IDs, paths, or user IDs. Prometheus and Grafana are optional local Compose services with configuration and three provisioned dashboards (system overview, processing and delivery, analysis cache), each panel validated against live Prometheus data.

**Reproduction:** `docker compose --profile observability up -d --build`, then inspect Prometheus on `127.0.0.1:9090` and Grafana on `127.0.0.1:3000`. This is a local stack, not a production deployment.

### What does JaCoCo establish?

JaCoCo creates per-module coverage reports during Maven `verify`. Coverage is evidence about exercised lines/branches, not proof of correctness. A project-specific coverage threshold has not yet been established. SpotBugs runs at the high-severity threshold; the complete verification run determines whether it passes.

### Is the JMH benchmark a distributed benchmark?

No. `JavaParserBenchmark` measures deterministic parser work on generated 10/100-file projects. `scripts/benchmark-cache.py` measures API-to-completion latency including queue/database/polling. Those measurements answer different questions and must not be conflated.

## AST and deterministic rules

### Why JavaParser instead of executing a build?

Source is untrusted. Parsing Java files as data avoids running Maven/Gradle plugins, scripts, annotation processors, or submitted code. The current rules are heuristics for transaction annotations, selected external calls, and mutable shared state; they are not proofs of defects.

### Complexity and limitations

The analyzer walks a bounded directory, parses files, visits AST nodes and sorts findings. It enforces at most 1,000 Java files and 1 MB per Java file. There is no symbol resolution, whole-program call graph, or proof of race conditions. Adversarial parser CPU usage is not fully sandboxed.

## Security and operations

- The distributed API accepts a configurable Bearer token in Compose, rejects missing/invalid tokens for `/api/**`, and refuses an unauthenticated non-loopback bind. It has one operator identity; per-user job isolation is not implemented. The inherited API remains a separate local-only prototype. Actuator metrics are reachable on the trusted local/Compose network.
- Source mount is read-only; worker has no Docker socket and does not execute source/build scripts.
- Redis and RabbitMQ admin services are not host-published. Prometheus/Grafana are loopback-only.
- Redis can hold source-derived finding snippets for its TTL; keep the Redis network private and use an explicit scope if tenancy is added.
- No source code is sent to AI by default.
- No public license has been confirmed; no release or image push is authorized by this work.

## Unimplemented or unverified integrations

Resilience4j/Toxiproxy experiments, Redis outage over a proxy, OpenTelemetry propagation, JaCoCo threshold, external TypeSafe Jev calls and labeled evaluation, Kubernetes, and multi-process scaling are not yet evidenced. The TypeSafe research note explains why no default external source upload is enabled.
