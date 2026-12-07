# Performance experiments

This document separates measured results from planned experiments. No historical prototype throughput figures are reused.

## Baseline: distributed request path without Redis

**Status:** exploratory baseline, not a production SLO or parser-only measurement.

- **Date:** 2026-12-03.
- **Flow measured:** localhost HTTP POST → PostgreSQL job/outbox → RabbitMQ → worker → PostgreSQL findings → HTTP polling.
- **Dataset:** read-only `fixtures` directory in the repository: `ContaService.java` (973 bytes), `TransacaoRepository.java` (297 bytes), nine findings.
- **Warmup:** 3 jobs; measured samples: 20 serial jobs and 20 jobs submitted concurrently.
- **Workers:** one worker process with configured listener concurrency 1, max-concurrency 2, prefetch 1.
- **Runtime:** Java 21 JRE in the application container; Linux x86_64 host, kernel 7.0.0-44-generic; Docker reported 4 CPUs and 15.03 GiB host memory. Compose ceilings were 2.75 CPU and 1,664 MiB across core services.
- **Redis:** disabled. Cache code was not used for this baseline.

| Mode | Samples | Mean | P50 | P95 | P99 | Max | Throughput |
|---|---:|---:|---:|---:|---:|---:|---:|
| Serial jobs | 20 | 1.4904 s | 1.3699 s | 2.2862 s | 3.2922 s | 3.2922 s | 0.6710 jobs/s |
| Concurrent submissions | 20 | 2.2738 s per job | 2.6909 s | 3.9611 s | 4.3833 s | 4.3833 s | 1.6921 jobs/s wall-clock; 11.8195 s total |

These are end-to-end API/job latencies and include scheduling, database, broker, worker, polling, and local container contention. They do **not** isolate JavaParser time. Five findings from each? No: each completed job produced nine findings. Sample size is small; P95/P99 are effectively extreme order statistics, so they are not reliable tail-latency estimates. A prior idle/post-run `docker stats` snapshot showed roughly 215 MiB API, 173 MiB worker, 32 MiB PostgreSQL, and 115 MiB RabbitMQ; that snapshot is not peak memory or a sustained load measurement.

### Reproduction

```bash
# Cache-disabled baseline (default)
docker compose -f compose.distributed.yml --profile distributed up -d --build
python3 scripts/benchmark-cache.py --samples 20 --warmups 3
```

The script uses only Python's standard library. It records submit-to-COMPLETED latency and result count. It is an end-to-end smoke benchmark, not a JMH substitute.

## JavaParser microbenchmark

`paranoia-engine/src/test/java/com/paranoia/engine/benchmark/JavaParserBenchmark.java` is a JMH harness that generates 10- and 100-file synthetic projects. It measures the deterministic analyzer only; it excludes HTTP, PostgreSQL, RabbitMQ, Redis, and container startup. Run it explicitly (it is not a unit test):

```bash
JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64 ./scripts/benchmark-engine.sh \
  -wi 3 -i 10 -f 2 -w 500ms -r 500ms -prof gc \
  -rf json -rff ../docs/benchmarks/javaparser-jmh.json
```

The shell script compiles test sources, resolves the test classpath and launches a proper forked JMH runner. Maven `exec:java` alone is not used because JMH forks require the full test runtime classpath.

### JMH measured result: synthetic deterministic analyzer

Command above, 3 warmup and 10 measurement iterations of 500 ms, 2 JVM forks, one worker thread, `SampleTime`, GC allocation profiler. JDK 21.0.13.1, Linux x86_64, 4 CPUs, same synthetic source per dataset. The JMH sample count is the number of recorded sample times, not a number of forked tests.

| Files per analysis | Samples | Mean | P50 | P95 | P99 | GC allocation per operation |
|---|---:|---:|---:|---:|---:|---:|
| 10 | 787 | 12.955 ms | 10.535 ms | 27.519 ms | 55.365 ms | 1,551,043 B/op |
| 100 | 99 | 113.054 ms | 101.581 ms | 213.385 ms | 330.301 ms | 15,309,073 B/op |

These small synthetic datasets have only a transactional method and mutable state per file. Their timings cannot be extrapolated to a real codebase. `gc.count` was 8 total for the 10-file run and 10 for the 100-file run; GC time was 53 ms and 101 ms respectively. Mean runtime and per-operation allocation grow roughly with file count here, but the two points do not establish algorithmic complexity. No JVM tuning was applied based on this short investigation. Raw JSON is stored at `docs/benchmarks/javaparser-jmh.json`.

## Redis comparison plan and current verification

The real-Redis Testcontainers suite currently verifies versioned serialization, TTL, invalidation, size bound, scope/content/rule/config key variation, lock ownership, cold/warm result equivalence, and analysis fallback when Redis is unreachable. These correctness tests are not performance evidence.

The end-to-end script can compare cache-disabled mode with `PARANOIA_CACHE_REDIS_ENABLED=true` using `--profile redis`. For a cold run, start the isolated project Redis container, clear only its disposable local cache (`docker compose -f compose.distributed.yml --profile redis exec -T redis redis-cli FLUSHDB`), then run with `--warmups 0`; for warm samples, run with `--warmups 3`. Do not run `FLUSHDB` against any shared/non-project Redis. Redis-enabled cold/warm and Redis-unavailable benchmark results have not yet been recorded in this evidence file.

## Limitations and next experiments

- The fixture is very small and does not model large repositories or private codebases.
- The 20-sample end-to-end run was affected by concurrent container startup/CI-style resource contention; it cannot establish a general speedup.
- Cache cold path hashes content and runs the parser; warm path still hashes the input before lookup. Compare those costs on larger public/synthetic datasets before claiming a benefit.
- No P50/P95/P99 with statistically meaningful repetitions, CPU profile, sustained throughput, memory peak, 1/2/4 independent worker process scaling, Amdahl analysis, or precision/recall experiment has been completed.
- No optimization or speedup percentage is claimed.
