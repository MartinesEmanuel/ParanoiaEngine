# Experiments and tests

[Documentation](../README.md) · [API reference](../api/README.md) · [Distributed evolution](../distributed-evolution/README.md)

Start with a property you can check: for example, if an operation fails, the balance should still match the committed transactions. Run the same workload without a fault first so you have a baseline for comparison.

## What the prototype exercises

| Scenario type | Mechanism | What to observe |
| --- | --- | --- |
| `CONCORRENCIA` | Concurrent operations against the same lab target | Each operation's result and the consistency of the final state |
| `FALHA_REDE`, `FALHA_BANCO` | Connection interruption through a proxy | Error, time to respond, and state after the interruption |
| `TIMEOUT` | Latency introduced through a proxy | Response time, how errors propagate, and behavior after latency is removed |

During the experiment, check that the workload actually reaches the dependency being perturbed. Compare the observed behavior with the baseline and record which settings you used.

> **Known proxy mismatch:** [`CenarioExecutor`](../../paranoia-engine/src/main/java/com/paranoia/engine/execution/CenarioExecutor.java) selects `postgres` in the fault path, while [Compose](../../docker-compose.yml) defines `finance-db` separately. When Finance Control connects through port `5435`, interrupting `postgres` does not interrupt the Finance Control connection. Interpret results accordingly.

[`RestPipelineConfig`](../../paranoia-engine/src/main/java/com/paranoia/engine/config/RestPipelineConfig.java) also points its state check at `/api/actuator/health`, while Finance Control exposes `/actuator/health`. The public checkout can therefore fail at the initial health check, before running the workload. A health response alone would still not verify a balance invariant.

## Run the suites

From the repository root with JDK 21 and Maven:

```bash
# Default suite: analysis, controllers, orchestration, and scenario generation
mvn -B -f paranoia-engine/pom.xml test

# Tagged integration suite; requires Docker for Testcontainers
mvn -B -f paranoia-engine/pom.xml -P integracao test
```

On **2026-12-06**, Maven Surefire reported **16 passing tests** in the default engine suite, including **8 analyzer tests**. The count excludes the tagged integration suite. For your run, check `paranoia-engine/target/surefire-reports/` for counts, failures, and skips.

## Read the evidence

- **Automated test:** verifies an assertion for a specific fixture and setup.
- **Manual experiment:** records an observation that can be compared with runs under the same conditions.
- **Browser simulation:** illustrates state transitions and invariants without running the backend.
- **Benchmark:** measures a named workload in a specific environment. A result for one workload does not establish a general speedup.
