# Referência de API

[Documentação](../README.md) · [Execução local](../execucao-local/README.md)

## ParanoiaEngine · porta 8080

O contrato executável está no OpenAPI do serviço: [`/swagger-ui.html`](http://127.0.0.1:8080/swagger-ui.html) e [`/api-docs`](http://127.0.0.1:8080/api-docs) quando o motor estiver rodando.

| Método e rota | Entrada | Resultado |
| --- | --- | --- |
| `POST /api/analise` | JSON com `caminhoDiretorio` local ao servidor | `200` com ID da análise, estado e achados (`pontos`) |
| `POST /api/cenarios` | JSON com lista `pontos` | Cenários propostos pelo provedor de IA |
| `POST /api/execucao/{cenarioId}` | ID de cenário persistido | Resultado da execução individual |
| `POST /api/executar-tudo/{analiseId}` | ID retornado pela análise | `202 Accepted` e `Location` para consultar o progresso |
| `GET /api/executar-tudo/{analiseId}/status` | ID da análise | Estado, contadores de progresso e horários |
| `GET /api/relatorio/{analiseId}` | ID da análise | Relatório consolidado |

`202` significa que a requisição foi aceita; não indica que o ensaio terminou. Use o endpoint de status para acompanhar a execução e consulte o relatório para ler os resultados do ensaio.

## Finance Control · porta 9000

A autenticação JWT pertence ao **alvo**. O motor chama a API do alvo por REST; os serviços não compartilham objetos ou repositórios.

| Método e rota | Operação |
| --- | --- |
| `POST /api/auth/register` | Cadastro |
| `POST /api/auth/login` | Autenticação e emissão do JWT |
| `GET`, `POST /api/transactions` | Listar e criar transações |
| `GET`, `PUT`, `DELETE /api/transactions/{id}` | Consultar, editar e excluir uma transação |
| `GET /api/transactions/balance` | Consultar saldo |
| `GET /api/transactions/balance/period` | Consultar saldo por período |
| `GET /api/transactions/period`, `GET /api/transactions/simplePeriod` | Consultar transações por período |
| `GET /api/transactions/category` | Consultar transações por categoria |

## Fronteira de confiança

O protótipo do motor aceita caminhos locais e oferece rotas que disparam experimentos. Ele foi feito para uso controlado. A geração de cenários envia contexto ao provedor de IA configurado: use fixtures ou material autorizado para envio externo.

[Controladores do motor](../../paranoia-engine/src/main/java/com/paranoia/engine/controller/) · [Controladores do alvo](../../finance-control/src/main/java/com/emanuel/finance_control/controller/)
