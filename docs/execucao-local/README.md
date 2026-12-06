# Execução local

[Documentação](../README.md) · [Referência de API](../api/README.md)

## 1. Subir o motor

Use JDK 21, Maven e Docker Compose. Rode a partir da raiz do clone público. O Compose do protótipo publica portas no host; utilize apenas uma máquina ou VM de laboratório isolada, sem expor os serviços a redes não confiáveis.

```bash
docker compose up -d postgres
docker compose ps
```

Quando o Postgres estiver pronto, inicie o motor. A configuração do aplicativo usa a variável `OPENAI_API_KEY`; carregue-a no ambiente por um meio local seguro. O endpoint de análise estática não chama o provedor, embora a aplicação configure o cliente de IA na inicialização.

```bash
SPRING_APPLICATION_JSON='{"server":{"address":"127.0.0.1"}}' \
  mvn -f paranoia-engine/pom.xml spring-boot:run
```

## 2. Analisar as fixtures

Em outro terminal, a partir da raiz, envie o caminho absoluto de um diretório de exemplo. O caminho precisa existir **na máquina do motor**: esta API recebe uma referência local, não um upload.

```bash
curl --fail-with-body -sS http://127.0.0.1:8080/api/analise \
  --json "{\"caminhoDiretorio\":\"$PWD/paranoia-engine/src/test/resources/fixtures\"}"
```

A resposta inclui `id`, `status`, `pontos` e os dados da análise. Abra o [guia dos achados](../analise-estatica/README.md) para interpretar `pontos`.

## 3. Preparar o alvo de demonstração

O Finance Control só é necessário para o ensaio que usa o alvo REST. O [`docker-compose.yml`](../../docker-compose.yml) inicializa dois bancos e os proxies. A porta `5435` é o caminho do proxy para o banco **finance_control**; o banco do motor fica em `5432`. Verifique se o alvo usa `5435` para que as operações passem pelo proxy do banco correto.

```bash
docker compose up -d
SPRING_DATASOURCE_URL=jdbc:postgresql://127.0.0.1:5435/finance_control \
SPRING_APPLICATION_JSON='{"server":{"address":"127.0.0.1"}}' \
  mvn -f finance-control/pom.xml spring-boot:run
```

O alvo escuta em `9000`. Use apenas dados descartáveis e mantenha esse laboratório separado de aplicações e bancos reais. O fluxo do protótipo usa uma conta de demonstração; consulte a configuração do alvo e o [`RestPipelineConfig`](../../paranoia-engine/src/main/java/com/paranoia/engine/config/RestPipelineConfig.java) antes de alterar o login. Antes de rodar um cenário de rede ou banco, confira a [diferença entre o proxy configurado e o selecionado pelo executor](../validacao/README.md#o-que-o-protótipo-exercita).

## Diagnóstico rápido

| Sintoma | Onde conferir |
| --- | --- |
| Motor não inicia | JDK (`mvn -v`), Postgres pronto, variável `OPENAI_API_KEY` e porta `8080` |
| Diretório rejeitado | O processo do motor precisa enxergar e ler o caminho enviado |
| Alvo não conecta ao banco | Banco `finance_control`, inicializador do Toxiproxy e URL JDBC via `5435` |
| Cenário não é gerado | Configuração do provedor, chave e disponibilidade do modelo |

Ao terminar, encerre os processos Maven e rode `docker compose stop`.
