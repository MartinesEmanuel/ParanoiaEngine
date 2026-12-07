# ParanoiaEngine documentation

[Project README](../README.md) · [Interactive case study](https://paranoia-launcher-engineering-case.vercel.app/)

A **finding** identifies a source pattern worth inspecting. A **scenario** proposes a way to test what might go wrong. An **experiment result** records what happened under a specific set of conditions.

| If you want to… | Start here |
| --- | --- |
| Understand how source code becomes a finding | [Static analysis](static-analysis/README.md) |
| Start the services and analyze the sample files | [Local setup](local-execution/README.md) |
| Send a request or interpret a response | [API reference](api/README.md) |
| Check what the test suites and lab runs establish | [Experiments and tests](validation/README.md) |
| Follow a distributed job through retries and worker recovery | [Distributed evolution](distributed-evolution/README.md) |

## Repository map

| Path | Responsibility |
| --- | --- |
| [`paranoia-engine/`](../paranoia-engine/) | Source analyzer, scenario generation, orchestration, experiment runner, and reporting |
| [`finance-control/`](../finance-control/README.md) | Sample finance API used as the lab target |
| [`docker-compose.yml`](../docker-compose.yml) | PostgreSQL instances, Toxiproxy, and proxy initialization |
| [`paranoia-engine/src/test/`](../paranoia-engine/src/test/) | Tests for analysis, controllers, scenario generation, and execution |

The runnable instructions cover the public prototype. The distributed guide explains the architecture presented in the case study and identifies which evidence readers can inspect.
