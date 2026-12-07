# Paranoia Launcher 2.0

A reliability engineering tool for Java applications. Its core parses Java source as data and reports potential transaction, external dependency, and shared mutable state concerns. Findings are hypotheses for human review, not proof of failure.

## Current status

The offline CLI and two independently runnable Spring Boot API/worker processes share the JavaParser analyzer. The distributed path persists jobs and an outbox in PostgreSQL, publishes versioned tasks through RabbitMQ, and stores findings in PostgreSQL. Retry state/backoff is persisted, quorum redelivery is bounded, poison/exhausted tasks go to a DLQ, and workers are fenced by attempt and lease state. Optional Redis cache, a Resilience4j circuit breaker at the cache boundary, Prometheus metrics, and three provisioned Grafana dashboards are available locally. The original API also contains an AI scenario flow and Toxiproxy chaos executor inherited from the prototype; these are separate from the distributed workflow. OpenTelemetry, Kubernetes, and Jev integration are not implemented.

## Public pilot

A reliability engineering platform for Java applications, combining static analysis, distributed processing, fault tolerance, and observability.

- Deterministic Java static analysis and an offline CLI.
- Distributed API and worker with transactional outbox and idempotent message processing.
- RabbitMQ, PostgreSQL, optional Redis, and a circuit breaker at the cache boundary.
- Prometheus metrics and Grafana dashboards.

The local validation covered 45 automated tests, four controlled network failure experiments, independent worker termination and lease recovery, and an end-to-end analysis. A GitHub Actions workflow is configured; a successful remote run has not been verified.

The pilot supports local, single-operator execution in trusted environments. Public API deployment requires additional security controls, and multi-tenant isolation is not implemented.

## Quick start

Requires JDK 21 and Maven. From `paranoia-engine`:

```bash
mvn test
mvn -q compile exec:java -Dexec.mainClass=com.paranoia.engine.cli.ParanoiaCli -Dexec.args="analyze src/test/resources/fixtures --format json"
```

Other commands: `rules list`, `version`, and `analyze <directory> --format text`. CLI exit codes: 0 success, 1 analysis failure, 2 invalid arguments. The analyzer does not execute analyzed code. It rejects files above 1 MB and inputs above 1,000 Java files.

## API and architecture

The inherited `POST /api/analise` endpoint accepts a **server-local** path and is unauthenticated; keep it on a trusted local machine. The distributed API is `POST /api/v1/analyses` with a path relative to `/workspace`, followed by `GET /api/v1/analyses/{id}` and `GET /api/v1/analyses/{id}/findings`. The supplied Compose file requires a Bearer token for `/api/**` and binds the API to host loopback. Set `PARANOIA_API_TOKEN` to replace its local development token. A standalone API with no token only starts on loopback. This is a single-operator boundary, not multi-user job isolation; Actuator metrics are available to the trusted local/Compose network. Do not expose this setup to the Internet. The distributed worker treats source as data, rejects path traversal and symlinks, and never executes source or build scripts.

```mermaid
flowchart LR
  CLI --> Engine[JavaParser engine]
  API[Distributed API] --> DB[(PostgreSQL + Flyway)]
  API --> Outbox[Transactional outbox]
  Outbox --> MQ[RabbitMQ]
  MQ --> Worker[Analysis worker]
  Worker --> Engine
  Worker --> DB
  API --> AI[Optional inherited Spring AI]
  API --> Chaos[Experimental inherited Toxiproxy executor]
```

### Run the distributed path locally

Requires Docker Compose and JDK 21/Maven to build the artifact first. From the repository root:

```bash
mvn --batch-mode verify
docker compose -f compose.distributed.yml --profile distributed up -d --build
curl -X POST http://127.0.0.1:8081/api/v1/analyses \
  -H "Authorization: Bearer ${PARANOIA_API_TOKEN:-local-development-only}" \
  -H 'Content-Type: application/json' -d '{"path":"fixtures"}'
```

`path` is relative to the read-only fixture mount `/workspace`. The API returns HTTP 202 and a job id. Poll `/api/v1/analyses/{id}` until `COMPLETED`, then retrieve findings at `/api/v1/analyses/{id}/findings`. `--profile minimal` starts API + infrastructure without consumers; `--profile distributed` starts API and worker. `--profile worker` remains an alias for the complete stack. Local development defaults for database and broker credentials are intentionally not production secrets.

## Analysis and limits

The three current heuristics detect `@Transactional` methods, selected HTTP/JPA use, and writes to non-final fields in public methods. They can report false positives and do not perform symbol resolution or prove race conditions. Output is sorted for repeatability. Input files are untrusted data; the CLI never runs builds or source code. Parsing may still consume substantial CPU for adversarial inputs.

## Tests, deployment, and status

Run `mvn --batch-mode verify` from the repository root. The latest available test reports contain 45 tests with no failures, errors, or skips. A full Maven verify completed successfully with JDK 21. Docker image build: `docker build -f Dockerfile.distributed -t paranoia-distributed:local .`. CI builds and tests the Maven reactor and builds the distributed image; no remote CI run is claimed here.

The local Compose flow was exercised with separate API and worker containers, PostgreSQL, and RabbitMQ. A broker outage/restart was exercised while an outbox event was pending; the job completed after broker recovery. This is a local smoke experiment, not a performance benchmark. Historical throughput figures were not remeasured.

Redis cache is optional: `PARANOIA_CACHE_REDIS_ENABLED=true docker compose -f compose.distributed.yml --profile redis up -d --build`. The `observability` profile adds Prometheus and Grafana. A small warm/disabled cache comparison and raw observations are in [implementation status](docs/IMPLEMENTATION_STATUS.md); it does not establish a general performance gain. Toxiproxy tests cover Redis, RabbitMQ and PostgreSQL interruptions and broker latency. A separate-process worker test exercises abrupt termination and lease recovery. Broader cache benchmarks, OpenTelemetry, SARIF, Kubernetes, and Jev integration remain pending. See [distributed reliability design](docs/DISTRIBUTED_RELIABILITY.md), [Jev research](docs/AI_DECISION_MODEL_RESEARCH.md), and [engineering evidence](docs/ENGINEERING_EVIDENCE.md). This project is licensed under the [Apache License 2.0](LICENSE).
