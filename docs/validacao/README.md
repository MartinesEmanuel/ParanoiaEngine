# Experimentos e testes

[Documentação](../README.md) · [API](../api/README.md) · [Evolução distribuída](../evolucao-distribuida/README.md)

O analisador aponta **onde olhar**. Um experimento diz **o que aconteceu** sob condições específicas. Para ligar os dois, descreva primeiro a propriedade a verificar: por exemplo, “se uma operação falhar, o saldo deve continuar consistente com as transações persistidas”.

## O que o protótipo exercita

| Tipo de cenário | Mecanismo | O que observar |
| --- | --- | --- |
| `CONCORRENCIA` | Operações simultâneas sobre o mesmo alvo | Resultado de cada operação e consistência do estado final |
| `FALHA_REDE`, `FALHA_BANCO` | Interrupção da conexão por um proxy | Se a operação retorna erro, quanto espera e se o estado permanece consistente |
| `TIMEOUT` | Latência introduzida no proxy | Tempo de resposta, propagação de erro e recuperação após retirar a latência |

Comece por um ensaio sem perturbação. Escolha uma hipótese, observe estado e resposta antes e durante o ensaio, retire a falha e compare com a linha de base. Um ensaio que nem chega à dependência pretendida não valida a hipótese.

> **Limite do checkout atual:** o [`CenarioExecutor`](../../paranoia-engine/src/main/java/com/paranoia/engine/execution/CenarioExecutor.java) seleciona o proxy `postgres` no caminho de falha, enquanto o [Compose](../../docker-compose.yml) define `finance-db` separadamente. Com o alvo via `5435`, derrubar `postgres` não interrompe a conexão do Finance Control. Verifique o trajeto real antes de interpretar o relatório como teste do banco do alvo.

## Rodar as suítes

Da raiz, com JDK 21 e Maven:

```bash
# Suíte padrão: analisador, controladores, orquestração e geração de cenários
mvn -B -f paranoia-engine/pom.xml test

# Suíte de integração marcada, com Docker acessível para o Testcontainers
mvn -B -f paranoia-engine/pom.xml -P integracao test
```

A suíte padrão do motor foi executada com JDK 21 para esta documentação: **16 testes passaram**, dos quais **8** exercitam o analisador. Isso não inclui a suíte de integração. Consulte os resultados da sua execução em `paranoia-engine/target/surefire-reports/` e verifique falhas, erros e testes ignorados separadamente.

## Como ler a evidência

- **Teste automatizado:** protege comportamentos específicos no ambiente e nas condições da suíte.
- **Ensaio manual:** registra uma observação; repita com as mesmas condições para comparar.
- **Simulação no site:** ilustra transições e invariantes; não é uma execução do backend.
- **Benchmark:** precisa declarar amostra, fixture, ambiente e o que foi medido. O material publicado não sustenta uma promessa geral de ganho de desempenho.
