# Local setup

[Documentation](../README.md) · [API reference](../api/README.md)

## 1. Start the engine

Run these commands from the repository root with **JDK 21**, **Maven**, and **Docker Compose**. Compose publishes database and proxy ports on the host; use an isolated lab machine or VM.

```bash
docker compose up -d postgres
docker compose ps
```

Once PostgreSQL is healthy, set `OPENAI_API_KEY` in your environment and start the engine. Spring reads the variable when configuring the AI client; the static analysis endpoint does not call the provider. To try the analyzer without configuring a key or starting the services, run the [analyzer tests](../../README.md#run-the-analyzer-tests).

```bash
SERVER_ADDRESS=127.0.0.1 mvn -f paranoia-engine/pom.xml spring-boot:run
```

## 2. Analyze the fixtures

In another terminal at the repository root, send the absolute path to the sample files. The path is resolved on the machine running the engine.

```bash
curl --fail-with-body --silent --show-error \
  http://127.0.0.1:8080/api/analise \
  --json "{\"caminhoDiretorio\":\"$PWD/paranoia-engine/src/test/resources/fixtures\"}"
```

The response includes `id`, `status`, and `pontos`. Use the [static analysis guide](../static-analysis/README.md) to read the findings in `pontos`.

## 3. Start the demo application

Finance Control is only needed for experiments that call the demo REST API. [Compose](../../docker-compose.yml) starts the two databases and configures their proxies. Port `5435` forwards to the Finance Control database; port `5432` connects directly to the engine database.

```bash
docker compose up -d
SPRING_DATASOURCE_URL=jdbc:postgresql://127.0.0.1:5435/finance_control \
  SERVER_ADDRESS=127.0.0.1 \
  mvn -f finance-control/pom.xml spring-boot:run
```

The demo API listens on port `9000`. Use disposable data. Its login configuration must match the engine's [`RestPipelineConfig`](../../paranoia-engine/src/main/java/com/paranoia/engine/config/RestPipelineConfig.java). Read the [prototype's experiment limitations](../validation/README.md#what-the-prototype-exercises) before interpreting an end-to-end result.

## Troubleshooting

| Symptom | Check |
| --- | --- |
| The engine fails to start | JDK version (`mvn -v`), PostgreSQL health, `OPENAI_API_KEY`, and port `8080` |
| An analysis rejects the directory | The engine process can read the absolute path and see the Java files |
| Finance Control cannot reach its database | The `finance_control` database, Toxiproxy initialization, and the JDBC URL through port `5435` |
| Scenario generation fails | Provider settings, credentials, and model availability |

When finished, stop the Maven processes and run `docker compose stop`.
