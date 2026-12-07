<div align="center">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="docs/assets/paranoia-logo-white.png">
    <img src="docs/assets/paranoia-logo.png" alt="Paranoia logo" width="196">
  </picture>
  <h1>ParanoiaEngine</h1>
  <p><strong>Find reliability risks in Java code. Test what happens when a dependency fails.</strong></p>
  <p>
    <strong><a href="https://paranoia-launcher-engineering-case.vercel.app/">Explore the interactive case study</a></strong>
    (<a href="https://paranoia-launcher-engineering-case.vercel.app/pt/">PT-BR</a>)
    · <a href="#run-the-analyzer-tests">Quickstart</a>
    · <a href="docs/README.md">Documentation</a>
  </p>
</div>

---

A method annotated with `@Transactional` calls an external service. The service accepts the request, then the database rolls back. **Which effects survive?** ParanoiaEngine helps you find code worth asking that question about. Its JavaParser analyzer flags patterns for review, and its local lab lets you observe how a sample application behaves under controlled failures.

| Stage | What you get | How to read it |
| --- | --- | --- |
| **Analyze** | Source locations and context for transactions, external calls, and shared mutable state | A finding is a lead for code review. |
| **Propose** | Structured scenarios from Spring AI when a provider is configured | Review each proposed scenario before treating it as a test. |
| **Experiment** | Results from operations against the Finance Control demo application | Observations apply to the conditions of that run. |

> **What can I run?** This repository contains the Java 21 prototype: static analysis, scenario generation, and a local Spring Boot, PostgreSQL, and Toxiproxy lab. The case study also covers a [distributed design](docs/distributed-evolution/README.md) beyond this public checkout. Its interactive lab is a browser simulation; the [site source](https://github.com/MartinesEmanuel/paranoia-launcher-engineering-case-study) is published separately.

## How the prototype fits together

```mermaid
flowchart LR
    A[Java source] --> B["ParanoiaEngine · JavaParser"]
    B --> C[Findings for review]
    C --> D["Spring AI · scenario proposals"]
    D --> E[Experiment runner]
    E -->|REST| F[Finance Control]
    F -->|Database connection| G[Toxiproxy]
    G --> H[(Finance Control database)]
    E --> I[Experiment report]
```

See the [known proxy mismatch](docs/validation/README.md#what-the-prototype-exercises) before interpreting database fault experiments.

## Run the analyzer tests

With **JDK 21 and Maven**, run the analyzer tests against the Java fixtures. This needs no Docker, database, or AI key.

```bash
git clone https://github.com/MartinesEmanuel/ParanoiaEngine.git
cd ParanoiaEngine
mvn -B -f paranoia-engine/pom.xml -Dtest=JavaParserAnaliseServiceTest test
```

To start the API and get findings as JSON, follow the [local setup guide](docs/local-execution/README.md).

## Documentation

| Guide | What it covers |
| --- | --- |
| [Static analysis](docs/static-analysis/README.md) | The three heuristics and how to interpret a finding |
| [Local setup](docs/local-execution/README.md) | Start the engine, analyze fixtures, and configure Finance Control |
| [API reference](docs/api/README.md) | Request fields, endpoints, and how to track an analysis |
| [Experiments and tests](docs/validation/README.md) | What the suites cover and what a lab run can establish |
| [Distributed evolution](docs/distributed-evolution/README.md) | Outbox, redelivery, and what happens when a worker dies between commit and ACK |

Created by **[Emanuel Martins](https://github.com/MartinesEmanuel)**. No project license is specified in this repository.
