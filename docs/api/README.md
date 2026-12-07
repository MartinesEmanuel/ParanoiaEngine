# API reference

[Documentation](../README.md) · [Local setup](../local-execution/README.md)

## ParanoiaEngine · port 8080

With the engine running, open `/swagger-ui.html` for the interactive API reference or `/api-docs` for the OpenAPI document.

| Request | Input | Result |
| --- | --- | --- |
| `POST /api/analise` | JSON with `caminhoDiretorio`, a directory on the server | `200` with the analysis ID, status, and findings (`pontos`) |
| `POST /api/cenarios` | JSON with a `pontos` array | Scenarios proposed by the configured AI provider |
| `POST /api/execucao/{cenarioId}` | ID of a persisted scenario | Result of running that scenario |
| `POST /api/executar-tudo/{analiseId}` | Analysis ID | `202 Accepted` with a `Location` header for tracking progress |
| `GET /api/executar-tudo/{analiseId}/status` | Analysis ID | Status, progress counts, and timestamps |
| `GET /api/relatorio/{analiseId}` | Analysis ID | Consolidated report |

After a `202`, follow `Location` to track the accepted run. Once it finishes, read the consolidated report using the same analysis ID.

The prototype is intended for controlled local use: it accepts server-side directory paths, and its experiment routes can change lab behavior. Scenario generation can send source excerpts to the configured provider. Use fixtures or code approved for external processing.

## Finance Control · port 9000

The demo application owns its JWT authentication. The engine calls its HTTP API; the two services use separate database instances.

| Request | Operation |
| --- | --- |
| `POST /api/auth/register` | Register an account |
| `POST /api/auth/login` | Authenticate and obtain a JWT |
| `GET /api/transactions` | List transactions |
| `POST /api/transactions` | Create a transaction |
| `GET`, `PUT`, `DELETE /api/transactions/{id}` | Read, update, or delete one transaction |
| `GET /api/transactions/balance` | Read the current balance |
| `GET /api/transactions/balance/period` | Read the balance for a date range |
| `GET /api/transactions/period` | List transactions for a date range |
| `GET /api/transactions/simplePeriod` | List transactions for a month and year |
| `GET /api/transactions/category` | Filter transactions by category |

[Engine controllers](../../paranoia-engine/src/main/java/com/paranoia/engine/controller/) · [Finance Control setup and examples](../../finance-control/README.md)
