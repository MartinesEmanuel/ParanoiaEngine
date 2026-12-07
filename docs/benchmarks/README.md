# Benchmark artifacts

Benchmark runs are empirical observations for this local host, not production SLAs. Preserve the raw JMH JSON files alongside the exact command and environment.

## JavaParser JMH

```bash
JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64 ./scripts/benchmark-engine.sh \
  -wi 3 -i 10 -f 2 -w 500ms -r 500ms -prof gc \
  -rf json -rff ../docs/benchmarks/javaparser-jmh.json
```

The harness generates deterministic 10-file and 100-file Java projects in a temporary directory, analyzes the sources as data, and deletes the temporary tree. It measures the analyzer only, not the API, database, broker, cache, or Docker startup.

## Distributed/cache end-to-end harness

See `../PERFORMANCE_BENCHMARKS.md`. `../../scripts/benchmark-cache.py` measures localhost job submit-to-completion latency and reports serial and concurrent throughput. Its small repository fixture and HTTP polling make it a system smoke benchmark, not a parser microbenchmark.
