<div align="center">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="docs/assets/paranoia-logo-white.png">
    <img src="docs/assets/paranoia-logo.png" alt="Logo do Paranoia" width="196">
  </picture>
  <h1>ParanoiaEngine</h1>
  <p><strong>Da leitura do código ao experimento de falha.</strong></p>
  <p>Um laboratório de engenharia de confiabilidade para aplicações Java.</p>
  <p>
    <a href="#primeira-análise">Primeira análise</a> ·
    <a href="docs/README.md">Documentação</a> ·
    <a href="https://paranoia-launcher-engineering-case.vercel.app/pt/">Estudo interativo ↗</a>
  </p>
</div>

---

Um método tem `@Transactional` e faz uma chamada HTTP. Se a chamada tiver efeito e o banco abortar a transação, o que precisa ser compensado? O Paranoia ajuda a encontrar **onde investigar**: lê o código Java com JavaParser, aponta sinais de fragilidade e oferece um laboratório separado para observar falhas em execução.

| Etapa | O que entrega | O que a evidência permite afirmar |
| --- | --- | --- |
| **Analisar** | Achados sobre transações, dependências externas e estado mutável, com contexto do código | Há um padrão que merece revisão humana. |
| **Propor** | Cenários estruturados gerados por Spring AI com um provedor configurado | Há uma hipótese de teste; a saída precisa ser revisada. |
| **Experimentar** | Resultado de operações contra o Finance Control, com perturbações controladas no laboratório | O comportamento observado vale para a configuração e as condições do ensaio. |

> **Qual versão estou lendo?** O `main` público contém o protótipo acima, com Java 21, Spring Boot, PostgreSQL e Toxiproxy. O [estudo de caso](https://paranoia-launcher-engineering-case.vercel.app/pt/) também apresenta a [evolução distribuída](docs/evolucao-distribuida/README.md), que ainda não está disponível neste `main`. A simulação no site roda no navegador.

## Como as peças se encaixam

```mermaid
flowchart LR
    A[Arquivos Java] --> B["ParanoiaEngine · JavaParser"]
    B --> C[Achados para revisão]
    C --> D["Spring AI · proposta de cenários"]
    D --> E[Executor do laboratório]
    E -->|REST| F[Finance Control]
    E -->|Controla a perturbação| G[Toxiproxy]
    F --> G --> H[(PostgreSQL do alvo)]
    E --> I[Relatório consolidado]
```

## Primeira análise

Com **JDK 21 e Maven**, rode o teste que exercita o analisador sobre as fixtures Java do repositório. Esse caminho não depende de Docker, banco ou chave de IA.

```bash
git clone https://github.com/MartinesEmanuel/ParanoiaEngine.git
cd ParanoiaEngine
mvn -B -f paranoia-engine/pom.xml -Dtest=JavaParserAnaliseServiceTest test
```

Para subir a API e ler os achados em JSON, siga o [guia de execução local](docs/execucao-local/README.md).

## Documentação

| Guia | Pergunta que responde |
| --- | --- |
| [Análise estática](docs/analise-estatica/README.md) | O que cada heurística identifica e o que exige revisão humana? |
| [Execução local](docs/execucao-local/README.md) | Como executar uma primeira análise e preparar o Finance Control? |
| [Referência de API](docs/api/README.md) | Quais rotas existem e como ler o progresso e os resultados? |
| [Experimentos e testes](docs/validacao/README.md) | O que observar, como reproduzir os testes e onde termina a evidência? |
| [Evolução distribuída](docs/evolucao-distribuida/README.md) | O que acontece se um processo morrer entre o commit e o ACK? |

Projeto de **[Emanuel Martins](https://github.com/MartinesEmanuel)**. Este repositório público não declara uma licença de reutilização.
