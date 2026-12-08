# Octopus — Code Intelligence & Business API Testing

[简体中文](README.md) | **[Project documentation](docs/index.md)** | [Getting started](docs/getting-started/installation.md)

Octopus connects source code, API contracts, call chains, test cases, and execution evidence at a fixed code version. Delegate API documentation, test generation, code review, and precision testing through the Agent workspace, then inspect, edit, and execute in the professional console with traceable evidence.

## From a goal to inspectable results

| Your goal | Capabilities | Outputs |
| --- | --- | --- |
| Understand a repository and its APIs | Java/Kotlin and Go analysis, source exploration across modules, repository background analysis | Versioned call graphs, source evidence, background reports awaiting adoption |
| Generate API documentation | Extract parameters, validation constraints, response structures, status codes, and applicability conditions | Viewable/downloadable OpenAPI documents and explicit extraction gaps |
| Create or improve tests | Plan steps from requirements, source, and contracts; fill inputs and expectations; generate normal, negative, and boundary candidates | Reviewable drafts, coverage notes, static validation |
| Manage and run tests | Case library, flow editor, environments and variables, fixed scenario versions, JMeter execution | Actual requests/responses, expected and observed checkpoint values, run reports |
| Assess code changes | Caller/callee queries, cross-version chain comparisons, code review, impact analysis, batch regression | Change/test highlights, review findings, impact evidence, regression results |
| Diagnose failures | Analyze redacted evidence from actual runs | Cause hypotheses, evidence references, and suggested verification |

**Drafts, static validation, and actual execution are separate stages.** Generated designs require review; execution requires a confirmed scenario and environment. The executor determines PASS / FAIL / INCONCLUSIVE; AI diagnosis does not overwrite that verdict.

## Getting started

Follow the [installation guide](docs/getting-started/installation.md) for prerequisites, database initialization, stable encryption keys and local services. Start language analyzers separately, then complete your [first code analysis](docs/getting-started/first-analysis.md).

The complete documentation is currently maintained in Chinese:

- [Introduction: background, principles, implementation, and walkthrough](docs/introduction/background.md)
- [Workspace and workflows](docs/guides/workflows.md)
- [Architecture](docs/architecture/overview.md) and [modules](docs/modules/index.md)
- [API navigation](docs/reference/api.md) and [configuration](docs/reference/configuration.md)
- [Deployment](docs/operations/deployment.md) and [troubleshooting](docs/operations/troubleshooting.md)
- [Development and tests](docs/development/index.md), [Agent evaluation](docs/development/agent-evaluation.md)
- [Contributing](CONTRIBUTING.md) and [documentation maintenance](docs/development/documentation.md)

Documentation lives in `docs/` alongside the code. MkDocs / Material builds the site; the Documentation workflow validates pull requests and deploys successful `main` builds to GitHub Pages after Pages is enabled with GitHub Actions as its source.

```bash
python3 -m venv .venv-docs
.venv-docs/bin/python -m pip install -r requirements-docs.txt
.venv-docs/bin/python -m mkdocs serve
```

Open the URL printed by MkDocs (normally `http://127.0.0.1:8000/Octopus/`).

## License

[Apache License 2.0](LICENSE)
