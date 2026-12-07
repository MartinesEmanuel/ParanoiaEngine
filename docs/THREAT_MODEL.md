# Local distributed deployment threat model

Status: scoped to the supplied Compose deployment, 2026-12-05. This is a design review, not a penetration test or a claim of OWASP compliance.

## Assets and trust boundaries

| Asset | Boundary | Current control | Remaining risk |
| --- | --- | --- | --- |
| Java source mounted at `/workspace` | Operator host → API path input → worker parser | Relative path validation, normalized/real path checks, symlink rejection, read-only mount, 1,000-file and 1 MB/file caps; no submitted build or code execution | Parser CPU and heap limits are enforced by container ceilings, not a per-file execution deadline |
| Jobs, findings and outbox rows | HTTP API → PostgreSQL; worker → PostgreSQL | Bearer token on `/api/**` in Compose, SQL state transitions, attempt fencing, database constraints | One operator identity; no per-user ownership or retention policy |
| Dispatch messages | PostgreSQL outbox → RabbitMQ → worker | Durable versioned messages, publisher confirms, manual ACK, quorum delivery limit, DLQ, idempotent claim | DLQ retention and authorized redrive procedure are not implemented |
| Cached source-derived findings | Worker → Redis | Content hash with scope/version, TTL and payload cap; Redis is not host-published | Scope is a deployment setting, not authenticated tenant identity; Redis has no per-user isolation |
| Operational metrics | API/worker → Prometheus → Grafana | Prometheus/Grafana ports publish to host loopback; Grafana login; broker/database/Redis have no published host ports | Actuator `/prometheus` is unauthenticated on the trusted Compose network and on the API's host-loopback port |
| Credentials | Local environment → containers | Compose variables override development defaults; no credentials are logged by application code | Development defaults are public and unsuitable for non-local deployment; HTTP Bearer tokens require TLS on any remote network |

## Threats and mitigations

- **Spoofing / horizontal access:** A missing or invalid API token is rejected before job creation, reading findings, or cancellation. The current credential represents a single local operator, so any holder can access every job. Do not enable multi-user access until ownership is persisted and checked on every endpoint.
- **Tampering / lost work:** At-least-once RabbitMQ delivery and an outbox can duplicate dispatch. Atomic claim, unique result constraints, fencing and lease checks prevent duplicate or stale result commits. Toxiproxy and two-process tests exercise broker/database outages and worker death.
- **Repudiation:** Job attempts, outbox publication attempts and lifecycle state are persisted. There is no authenticated per-human audit trail or administrative redrive audit.
- **Information disclosure:** Source snippets can appear in findings and Redis entries. The API and Redis must remain on trusted local networks. The supplied Compose does not mount a Docker socket into the worker. No external AI call is enabled by default.
- **Denial of service:** Input count/size caps, bounded worker concurrency, queue prefetch, Rabbit delivery limit, JDBC/Rabbit timeouts and container CPU/memory ceilings bound several resources. No per-identity HTTP rate limit or parser wall-clock deadline exists.
- **Elevation of privilege:** The worker reads source as data and does not run Maven, Gradle, scripts or submitted executables. The inherited prototype API/chaos path is separate and remains local-only; it is not covered by this distributed API token.

## Deployment boundary

The distributed Compose API port is published on `127.0.0.1:8081`; Prometheus and Grafana also publish only on host loopback. A tokenless standalone API refuses a non-loopback bind. The token in Compose defaults to `local-development-only` solely for local demonstrations; set `PARANOIA_API_TOKEN` to a distinct secret for other trusted environments. Remote/public deployment needs TLS, an isolated authenticated management endpoint, per-user authorization if more than one operator is allowed, and a separate security review.
