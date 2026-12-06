# Guia do ParanoiaEngine

[Voltar ao projeto](../README.md)

O ParanoiaEngine combina três atividades: **encontrar um sinal** no código, **formular uma hipótese** e **observar o comportamento** de uma aplicação de laboratório. Um achado, um cenário e um resultado são artefatos diferentes.

| Se você quer… | Comece por… |
| --- | --- |
| Entender como o código vira um achado | [Análise estática](analise-estatica/README.md) |
| Fazer uma primeira requisição com a infraestrutura local | [Execução local](execucao-local/README.md) |
| Integrar uma chamada ou interpretar uma resposta | [Referência de API](api/README.md) |
| Conferir o que a suíte cobre ou preparar um ensaio | [Experimentos e testes](validacao/README.md) |
| Entender redundância, mensagens e recuperação de workers | [Evolução distribuída](evolucao-distribuida/README.md) |

## Mapa do código público

| Caminho | Responsabilidade |
| --- | --- |
| [`paranoia-engine/`](../paranoia-engine/) | Analisador, geração de cenários, orquestração, executor e relatório |
| [`finance-control/`](../finance-control/) | API financeira de demonstração, com autenticação JWT |
| [`docker-compose.yml`](../docker-compose.yml) | Bancos do motor e do alvo, proxies e inicialização |
| [`paranoia-engine/src/test/`](../paranoia-engine/src/test/) | Testes de análise, controladores, geração e execução |

As instruções executáveis destes guias se referem ao `main` público. A evolução distribuída é descrita separadamente, com links para a demonstração e o registro de evidências.
