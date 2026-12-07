#!/usr/bin/env bash
set -euo pipefail

ROOT="$(cd -- "$(dirname -- "$0")/.." && pwd)"
cd "$ROOT/paranoia-engine"

JAVA_HOME="${JAVA_HOME:-/usr/lib/jvm/java-21-openjdk-amd64}" mvn --batch-mode -DskipTests test-compile \
  org.apache.maven.plugins:maven-dependency-plugin:3.7.1:build-classpath \
  -DincludeScope=test -Dmdep.outputFile=target/test-classpath.txt

CLASSPATH="target/test-classes:target/classes:$(cat target/test-classpath.txt)"
exec "$JAVA_HOME/bin/java" -cp "$CLASSPATH" \
  com.paranoia.engine.benchmark.JavaParserBenchmark "$@"
