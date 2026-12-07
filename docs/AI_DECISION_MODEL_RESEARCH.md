# TypeSafe Jev integration research

**Review date:** 2026-12-03

## Official interface reviewed

- [TypeSafe documentation index](https://docs.typesafe.ai/llms.txt)
- [Introduction](https://docs.typesafe.ai/introduction): Jev accepts a state plus typed questions and returns typed answers, probability distributions, and confidence for supported primitives. It is not a text-generation model.
- [System One API](https://docs.typesafe.ai/api/system-one.md): the documented HTTP operation is `POST https://api.typesafe.ai/v1/systemone`, authenticated with a bearer API key. The request includes `model`, `state`, and one or more typed `questions`; the response includes named answers, model, and usage.
- [Client SDK index](https://docs.typesafe.ai/sdk.md) and official index: the listed SDKs are Python and JavaScript. No official Java SDK was listed in the reviewed documentation.
- [TypeSafe release announcement](https://typesafe.ai/blog/introducing-system-one-models-and-jev): Jev is described as early access, so API/model behavior should be treated as an evolving external dependency.

## Decision

No Jev client or network call was added in this phase. The repository currently has no authentication/tenant boundary and handles source code that must remain local by default. A direct REST implementation is technically possible, but adding it before an explicit data-consent model, sanitization contract, and local mocked contract tests would create an unsafe default for private source.

If pursued later, keep it behind a `DecisionModel` port and an explicit opt-in configuration requiring credentials. The only initial state should be minimized finding metadata (rule/type, bounded description, and derived non-sensitive context); source text, snippets, paths, credentials, and identifiers must be excluded unless an operator explicitly authorizes them. Model output may add a probability-ranked assessment, but must never delete, rewrite, or suppress the deterministic finding. The default implementation remains offline/no-op.

## Validation and limitations

This was documentation research only. No account, API key, SDK dependency, request, benchmark, evaluation, or claim of improved accuracy was created. A Java REST adapter would need contract tests against a local stub, explicit egress controls, and a labeled dataset before any quality claim. The requested A/B/C/D precision/recall/F1 and calibration comparison remains unperformed.
