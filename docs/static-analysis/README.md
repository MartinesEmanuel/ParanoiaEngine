# Static analysis

[Documentation](../README.md) · [Local setup](../local-execution/README.md)

[`JavaParserAnaliseService`](../../paranoia-engine/src/main/java/com/paranoia/engine/service/JavaParserAnaliseService.java) walks a directory of Java source. JavaParser represents declarations, method calls, and assignments as nodes in an abstract syntax tree (AST). The analyzer searches those nodes without running the application.

| Finding (`tipo`) | Pattern | What to check next |
| --- | --- | --- |
| `TRANSACAO` | A method annotated with `@Transactional` | Which effects are covered by the transaction? Could an external side effect survive a rollback? |
| `CHAMADA_EXTERNA` | Recognized uses of HTTP clients or JPA repositories | Where is the timeout enforced? Is it safe to repeat the call? |
| `ESTADO_COMPARTILHADO` | An assignment or increment/decrement involving a mutable field in a public method | Can requests reach the same instance concurrently? What protects the update? |

## Read a finding

[`FragilidadePoint`](../../paranoia-engine/src/main/java/com/paranoia/engine/model/FragilidadePoint.java) records the category, class, method when applicable, source line, excerpt, and technical explanation. Start at that line, then check the instance lifecycle and follow the relevant calls before deciding what to test.

For example, the AST shows that `counter++` updates a field. Whether that update can race depends on whether multiple threads reach the same instance and whether access is synchronized.

## Limits

The rules are syntactic. They can miss indirect calls and can confuse identifiers that share a name across scopes. A finding can motivate a test; proving a race or incorrect rollback requires more evidence. An empty result only means these rules found nothing to report.

See the [Java fixtures](../../paranoia-engine/src/test/resources/fixtures/) or step through the [interactive AST explorer](https://paranoia-launcher-engineering-case.vercel.app/#inspect).
