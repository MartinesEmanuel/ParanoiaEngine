# Análise estática

[Documentação](../README.md) · [Execução local](../execucao-local/README.md)

O [`JavaParserAnaliseService`](../../paranoia-engine/src/main/java/com/paranoia/engine/service/JavaParserAnaliseService.java) percorre um diretório Java. O JavaParser transforma cada arquivo em uma árvore sintática (AST): declarações, chamadas e atribuições passam a ser nós consultáveis. O analisador lê o código-fonte sem executar a aplicação analisada.

| Achado (`tipo`) | Sinal procurado | Próxima pergunta para a revisão |
| --- | --- | --- |
| `TRANSACAO` | Métodos anotados com `@Transactional`, com contexto do corpo | Quais efeitos entram na transação? O que acontece se houver uma falha após um efeito externo? |
| `CHAMADA_EXTERNA` | Uso reconhecido de clientes HTTP e operações de repositório JPA | A chamada tem timeout? Uma repetição é segura? Onde o erro aparece? |
| `ESTADO_COMPARTILHADO` | Atribuições ou operações unárias em campos considerados mutáveis, em métodos públicos | A instância é compartilhada? Há sincronização ou outra garantia de acesso? |

## Como ler um achado

O [`FragilidadePoint`](../../paranoia-engine/src/main/java/com/paranoia/engine/model/FragilidadePoint.java) inclui tipo, classe, método quando aplicável, linha, trecho de código e descrição técnica. Use a linha como ponto de partida: siga as chamadas, confira o escopo real da instância e formule uma hipótese que possa ser testada.

Por exemplo, `contador++` em um campo de uma instância compartilhada pode indicar uma atualização não atômica. A AST identifica a forma da expressão; a conclusão sobre concorrência depende do ciclo de vida da instância e de como ela é acessada.

## Limites

As heurísticas trabalham com padrões sintáticos. Elas podem deixar passar chamadas indiretas ou confundir identificadores com o mesmo nome em escopos diferentes. Um achado não prova corrida de dados, rollback incorreto ou indisponibilidade. A ausência de achados também não prova segurança ou resiliência.

Veja as [fixtures do analisador](../../paranoia-engine/src/test/resources/fixtures/) ou explore a relação entre código, nós e regra no [explorador AST do estudo](https://paranoia-launcher-engineering-case.vercel.app/pt/#inspect).
