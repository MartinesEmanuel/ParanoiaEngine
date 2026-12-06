# Evolução distribuída

[Documentação](../README.md) · [Estudo interativo](https://paranoia-launcher-engineering-case.vercel.app/pt/)

Este guia acompanha a arquitetura da evolução do projeto apresentada no estudo. O `main` público ainda contém o protótipo; as rotas e componentes abaixo não fazem parte do guia de execução deste checkout.

## O problema: há mais de uma gravação

Se a API grava um job e o broker cai antes de receber a mensagem, o banco passa a conhecer um job que nenhum worker recebeu. Na outra ponta, se o worker persiste os achados e morre antes de confirmar a entrega, o broker pode entregar a mesma mensagem outra vez. São janelas de falha diferentes.

```mermaid
flowchart LR
    A[API de análises] -->|"1 · Job e evento em uma transação"| B[(PostgreSQL)]
    B -->|"2 · Evento pendente"| C[Publicador do outbox]
    C -->|"3 · Publicação com confirmação"| D[RabbitMQ]
    D -->|"4 · Entrega do job"| E[Worker]
    E -->|"5 · Grava achados e estado"| B
    E -->|"6 · ACK após persistência"| D
```

| Mecanismo | Propriedade que protege | Limite |
| --- | --- | --- |
| Outbox transacional | O job e a intenção de publicar ficam persistidos juntos | A republicação pode gerar duplicatas |
| Claim atômico e idempotência do consumidor | Uma entrega duplicada não deve gravar o resultado novamente | Não garante entrega exatamente uma vez |
| Lease e fencing por tentativa | Outra execução pode recuperar o job após expiração; a tentativa antiga perde o direito de gravar | O lease não impede que o processo antigo continue usando CPU |
| Retry com backoff e DLQ | Falhas transitórias podem ser repetidas; entregas inválidas ou esgotadas são isoladas | A DLQ pede diagnóstico; não é uma recuperação automática |
| Cache Redis opcional | Entradas equivalentes podem reutilizar achados por chave derivada do conteúdo | Cache indisponível não deve mudar os achados; não há ganho geral demonstrado |
| Métricas e painéis | Permitem observar espera, tentativas, fila, outbox e cache | O painel descreve os sinais instrumentados, não prova que a arquitetura está correta |

## Roteiro pelo estudo

1. [Arquitetura](https://paranoia-launcher-engineering-case.vercel.app/pt/#architecture): visualize o caminho da requisição ao worker.
2. [Laboratório de falhas](https://paranoia-launcher-engineering-case.vercel.app/pt/#failure-lab): compare queda do broker, janela commit–ACK e expiração de lease na simulação.
3. [Medição](https://paranoia-launcher-engineering-case.vercel.app/pt/#measure) e [registro de evidências](https://paranoia-launcher-engineering-case.vercel.app/pt/#evidence): confira a origem dos números e o que foi verificado, documentado, tratado como experimental ou planejado. Cobertura de instruções e de branches são medidas diferentes.
4. [Decisões](https://paranoia-launcher-engineering-case.vercel.app/pt/#decisions): leia as alternativas e os limites assumidos.
