# Octopus — Code Intelligence & Business API Testing

[简体中文](README.md) | [Agent architecture](AGENT_ARCHITECTURE.md) | [Business testing](octopus-scenario-runner/BUSINESS_TESTING.md)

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

## Interface and workflow

Screenshots were captured from the local application on December 4, 2026, using Octopus self-validation data. Passes, failures, and extraction gaps apply only to the records shown. The current screenshots use the Chinese interface.

### 1. Agent workspace

The root route `/` opens `/agent`. Select a repository, branch, commit, modules, environment, and model; describe a goal or select an `@` task, optionally attaching requirement documents. Sessions retain history, progress, artifacts, and confirmed memories. Console pages can hand their object context back to the Agent.

![Agent workspace: session history, task entry points, and attachments](images/agent-workspace.png)

Available built-in tasks:

| Task | Purpose |
| --- | --- |
| Generate API docs (`@生成API文档`) | Produce documentation and source evidence for a fixed version |
| Generate cases (`@生成用例`) | Create, evolve, fill, or extend coverage; inspect API documentation first, then generate and validate |
| Run tests (`@运行测试`) | Execute a confirmed scenario after scope confirmation and observe the results |
| Diagnose a run (`@诊断运行`) | Analyze execution evidence and failure causes |
| Analyze repository (`@分析仓库`) | Produce background reports with sources and unresolved questions |
| Query background (`@查询背景`) | Query adopted knowledge for the selected version |
| Precision testing (`@精准测试`, alias `@变更回归`) | Assess impact and property-level coverage, fill gaps, then confirm and execute a frozen test selection |
| Code review (`@代码审查`) | Review the selected version and entry point, retaining findings and coverage gaps |

The workspace advances through bounded, sequential tasks with persisted checkpoints and child-task identifiers. Results remain accessible after closing the page. Case generation does not automatically call the system under test; execution authorization and draft adoption are separate actions.

### 2. API documentation and source evidence

Documentation groups parameters by Header, Path, Query, Cookie, and Body, preserving requiredness, types, constraints, defaults, response fields, and status origins. Documentation and case generation share immutable contract snapshots. Cross-module exploration adds rules with applicability conditions; unresolved fields, dynamic behavior, and investigation gaps remain explicit.

![API documentation: request parameters, response contracts, and extraction gaps](images/api-documentation.png)

Source exploration supports directory browsing, text/regex search, line-based reads, symbol lookup, and direct reference queries within the selected repository and code version. Repository background reports become queryable knowledge after adoption.

### 3. Case library and execution versions

At `/business-testing/cases`, filter by project, API, category, and status, then inspect steps, expectations, flow versions, and recent runs. Adopted Agent drafts enter the library. Updates preserve manual inputs, assertions, and existing test points while checking for conflicts.

Confirmed flows produce fixed scenario versions, compiled into Test IR / JMX and executed by Apache JMeter. Capabilities include YAML DSL, data-driven execution, authorized polling, optional cleanup steps, database/Redis/Kafka checks, and custom function extensions.

![Case library: scope, assertions, confirmed versions, and recent runs](images/case-library.png)

### 4. Run reports and diagnosis

Full reports show actual requests and responses, expected and observed checkpoint values, execution status, and failure reasons, with a download option. Evidence is redacted before budget-based truncation. Missing evidence from older runs requires a rerun. Diagnosis preserves the executor's verdict and separates established evidence from hypotheses.

![Business test report: verdict, request index, and actual request/response evidence](images/run-report.png)

Verifying an asynchronous API requires status polling and terminal-state assertions in the test. A successful submission response alone does not establish successful completion of the background task.

### Professional console routes

| Route | Purpose |
| --- | --- |
| `/console` | Platform overview and professional tools |
| `/repos`, `/analysis` | Repository configuration, Git synchronization, analysis tasks and step status |
| `/query/callgraph`, `/query/class`, `/query/endpoints` | Call chains, class details, entry points |
| `/change-summary` | Changes and test highlights for an entry point across two versions |
| `/review` | Review results, source evidence, and finding acceptance/rejection; initiate reviews through the Agent |
| `/background/query`, `/background/tasks` | Adopted background, analysis history, and report review |
| `/business-testing/cases` | Case library, pending suggestions, execution versions; DSL under additional tools |
| `/business-testing/results` | Individual runs and batch regression; full reports at `/business-testing/results/:runId` |
| `/business-testing/apis` | API catalog and external OpenAPI import |
| `/business-testing/environments` | Service URLs, variable groups, environment variables, and connection credentials |
| `/business-testing/tools` | Extension functions, tools, and polling authorization |
| `/admin` | Model configuration and integrations such as Jira; built-in tasks are maintained in code and Skill resources |

Legacy `/review/history`, `/background/analysis`, and business-testing subroutes retain compatibility redirects. `/scenarios` is an early prototype entry point.

## Local setup

### Prerequisites

- JDK 21; use the repository's Gradle Wrapper.
- Docker or Podman with Compose for MySQL 8, Neo4j 5, and RabbitMQ.
- Node.js 22.x (22.13+) or 24+, npm, and Git; the version must satisfy development, test, and lint tools.
- IntelliJ IDEA 2025.3 for the JVM PSI analyzer; the local launcher targets macOS.
- Go 1.26+ for the Go analyzer; see [go.mod](go-project-analyzer/go.mod).
- Apache JMeter 5.6.3 to execute tests; compilation and JMX download do not require it.

### First start of the complete workspace

Run from the repository root. These database credentials and encryption key are local-development examples:

```bash
export OCTOPUS_REPO_ROOT="$PWD/data/repos"
export OCTOPUS_ENCRYPTION_KEY=0123456789abcdef0123456789abcdef
export BUSINESS_REVIEWER=local-dev
# Point to an installed JMeter distribution; this is dev-start.sh's default
export JMETER_HOME="$PWD/data/tools/apache-jmeter-5.6.3"

docker compose -f docker-compose.infra.yml up -d --wait

# Fresh databases only: scenario-runner uses ddl-auto: none
# For existing databases, follow "Upgrading an existing database" below
docker exec -i octopus-mysql mysql -uroot -proot octopus \
  < octopus-scenario-runner/src/main/resources/db/business-testing.sql

./dev-start.sh --no-infra
```

Open the [Agent workspace](http://localhost:3000/agent). Register a working model in [Agent configuration](http://localhost:3000/admin), including its base URL, API key, and API format. Configure the target service URLs under environments and variables. Tasks tied to a code version also require completed repository analysis.

`dev-start.sh` builds and starts **seven backend services on 8080–8086 and the frontend on 3000**. It builds the JMeter extension and installs it when `JMETER_HOME` points to a valid installation. It **does not start JVM/Go analyzers, run database migrations, or install JMeter**. If no encryption key is supplied, it uses `logs/.dev-encryption-key`. Keep either key stable: changing it prevents decryption of saved credentials, sessions, and checkpoints.

```bash
./dev-start.sh             # Also start infrastructure and build services
./dev-start.sh --no-build  # Reuse existing build artifacts
./dev-stop.sh              # Stop services managed by the script
./dev-stop.sh --infra      # Also stop infrastructure containers
```

Logs are in `logs/`, PIDs in `logs/pids/`. Occupied ports cause the corresponding services to be skipped. Stop and restart affected services after code changes; a completed launcher invocation alone does not establish that the new version is running.

### Start language analyzers

Run the relevant analyzer in a separate terminal. Both scripts are long-running processes:

```bash
# JVM / Java / Kotlin, default port 8377
./run-jvm-analyzer-local.sh
# Override the IDEA installation path if needed:
# IDEA_HOME="/Applications/IntelliJ IDEA.app" ./run-jvm-analyzer-local.sh
```

```bash
# Go, default port 8378
./run-go-analyzer-local.sh
# Custom router package allowlist: OCTOPUS_GO_ROUTER_PKGS=pkg1,pkg2
```

JVM analysis falls back to JavaParser when PSI is unavailable. An unavailable Go analyzer produces a degraded result; there is currently no alternative Go parser. Degraded results do not represent complete semantic analysis.

### Submit your first code analysis

Submit a local directory from `/analysis`, or call:

```bash
curl -X POST http://localhost:8080/api/analysis/local \
  -H 'Content-Type: application/json' \
  -d '{"projectPath":"/absolute/path/to/repository"}'
```

After receiving the task details, inspect its final status and step results on the analysis page, then select the repository and version in the Agent context. Local Git analysis uses a source snapshot of the locked commit. Non-Git directories support basic analysis but cannot supply fixed-commit contract facts. For container deployments, the path must be mounted and visible to the analysis services.

### Upgrading an existing database

The full [business-testing.sql](octopus-scenario-runner/src/main/resources/db/business-testing.sql) initializes new databases; it does not replace upgrades to existing tables. Based on your deployed version and schema, apply outstanding scripts from [db/migrations](octopus-scenario-runner/src/main/resources/db/migrations) in date order. Some contain `ALTER TABLE`; do not rerun every migration unconditionally.

Recent table additions include:

| Migration | Contents |
| --- | --- |
| `20261026_case_generation_agents.sql` | Case-generation tasks, probes, and environment authorization |
| `20261130_agent_workspace.sql` | Agent sessions and memories |
| `20261201_environment_variable_groups.sql` | Environment variable groups |

Test execution also requires the matching `octopus-jmeter-ext` distribution. A normal `dev-start.sh` installs it. For manual builds or `--no-build`, follow the [JMeter extension instructions](octopus-jmeter-ext/README.md).

### Individual services and Docker

Start an individual backend with `./gradlew :<module>:bootRun`, supplying that module's required environment variables. For example:

```bash
GIT_PASSWORD=dummy \
OCTOPUS_ENCRYPTION_KEY=0123456789abcdef0123456789abcdef \
  ./gradlew :code-intelligence:bootRun
```

Frontend development:

```bash
cd octopus-frontend
npm ci
npm run dev
```

The default [docker-compose.yml](docker-compose.yml) starts only the Git service and nginx frontend, using backends on the host. Its Dockerfiles copy existing build artifacts, so build them first:

```bash
./gradlew :octopus-git:bootJar
(cd octopus-frontend && npm ci && npm run build)
docker compose up -d --build git frontend
```

The optional [docker-compose.jvm-analyzer.yml](docker-compose.jvm-analyzer.yml) also containerizes the JVM analyzer and code-intelligence. It is still a partial deployment: other backends and infrastructure must run separately. Prebuild `:code-intelligence:bootJar` and `:jvm-project-analyzer:jar` and set `OCTOPUS_ENCRYPTION_KEY` for this mode. Avoid port conflicts with services started locally.

## Architecture and modules

```mermaid
flowchart TB
    UI["React frontend · Agent workspace / Console :3000"]
    UI --> S["scenario-runner :8086<br/>Sessions · API docs · Cases · Execution orchestration"]
    UI --> C["code-intelligence :8080<br/>Analysis · Versions · Contracts/source · Impact"]
    UI --> R["review-agent :8083<br/>Model gateway · Review · Planning and diagnosis"]
    S --> C
    S --> R
    S --> J["JMeter 5.6.3 + extensions<br/>Actual requests · Checkpoints · Run evidence"]
    C --> A["Language adapters<br/>JVM PSI :8377 / JavaParser · Go :8378"]
    C --> G["Git :8081 / Source reconstruction :8082"]
    R --> C
    R --> G
    C --> D["MySQL · Neo4j"]
    S --> D
    Q["Analysis scheduler :8085 / RabbitMQ"] --> C
    B["Repository configuration :8084"] --> G
```

| Module | Responsibility | Port |
| --- | --- | --- |
| `code-intelligence` | Analysis orchestration, language dispatch, versioned graphs, contract/source queries, impact analysis | 8080 |
| `jvm-project-analyzer` | IntelliJ PSI plugin for Java/Kotlin semantics and Spring relationships | 8377 |
| `go-project-analyzer` | `go/packages` + `go/types`, calls, interface implementations, and routes | 8378 |
| `octopus-git` | Git repository operations | 8081 |
| `octopus-code-reconstruct` | Versioned Git tree/blob reads, source slicing, and search | 8082 |
| `octopus-review-agent` | Model management/gateway, code review, change summaries, business planning, requirement integrations | 8083 |
| `octopus-code-base` | Repository configuration and synchronization | 8084 |
| `octopus-analysis-scheduler` | Scheduled/batch analysis dispatch | 8085 |
| `octopus-scenario-runner` | Agent coordination, background orchestration, API docs, case library, Test IR/JMX, reports, regression | 8086 |
| `octopus-jmeter-ext` / `octopus-jmeter-sdk` | JMeter execution extensions and custom function SDK | — |
| `octopus-infra/*` | Shared models, configuration, MySQL, Neo4j, JGit, and memory support | — |
| `octopus-frontend` | React SPA and development proxy | 3000 |

Infrastructure ports: MySQL `3306`, Neo4j Bolt `7687` / browser `7474`, RabbitMQ `5672` / management `15672`.

### Analysis capabilities and boundaries

- **JVM dual engines:** JavaParser already uses Symbol Solver for types and calls in source and sibling modules. PSI adds Java/Kotlin semantics and framework relationships. JavaParser is not a text-only parser, but dependency JAR type solvers are not currently configured, so unresolved dependencies can still leave missing edges.
- **Go type analysis:** Calls and interface implementations use the language's type system; route detection depends on a framework allowlist. Interface fan-out represents conservative static candidates, not actual runtime paths.
- **Versions and evidence:** Graphs and contracts are versioned; committed source is read from Git. Cross-version comparisons and regression scope depend on analysis of the corresponding versions.
- **Static scope:** Reflection, dynamic registration, remote calls, and unresolved framework relationships can leave coverage gaps. Affected entry points help scope regression without guaranteeing complete runtime impact coverage.
- **Language extensions:** JVM and Go adapters are implemented; TypeScript/Python are not yet integrated. Implement [ProjectAnalyzer](code-intelligence/src/main/java/io/yuan/octopus/analyzer/ProjectAnalyzer.java) and register a Spring component; dispatch uses `supports()` and priority.

## Key configuration

| Variable | Default / purpose |
| --- | --- |
| `OCTOPUS_ENCRYPTION_KEY` | Required, 16/24/32 bytes; stable and consistent across relevant services for credentials, sessions, and checkpoints |
| `OCTOPUS_REPO_ROOT` | `/data/repos`; services reading/writing repositories need consistent paths; use `$PWD/data/repos` locally |
| `GIT_PASSWORD` | No default in the core configuration; the local launcher uses `dummy`; configure real credentials for remote Git |
| `MYSQL_PASSWORD` / `NEO4J_PASSWORD` | Local infrastructure uses `root` / `octpus123`; supply values according to each module when starting it manually |
| `BUSINESS_REVIEWER` | Flow reviewer identity for local deployments without login; required to confirm a flow |
| `JMETER_HOME` | JMeter 5.6.3 installation; local launcher defaults to `data/tools/apache-jmeter-5.6.3` |
| `QUERY_SERVICE_URL` / `REVIEW_AGENT_URL` | Scenario service URLs for code-intelligence / review-agent; defaults `http://localhost:8080` / `http://localhost:8083` |
| `PSI_SERVICE_URL` / `GO_SERVICE_URL` | Defaults `http://localhost:8377` / `http://localhost:8378` |
| `OCTOPUS_LOCAL_ALLOWED_ROOTS` | Comma-separated allowed roots for local analysis; empty by default |
| `OCTOPUS_ANALYSIS_MAX_CONCURRENT` | Default `2`, concurrent analysis pipelines |
| `OCTOPUS_REGRESSION_CALLBACK_TOKEN` | Shared by code-intelligence and scenario-runner for Gerrit regression callbacks |
| `OCTOPUS_DDL_AUTO` | Defaults to `update` in code-intelligence; scenario-runner independently fixes it to `none` |

Frontend development proxies use `QUERY_API_TARGET`, `REVIEW_API_TARGET`, `SCENARIO_API_TARGET`, and `RECONSTRUCT_API_TARGET`. Container nginx uses `API_HOST`, `REVIEW_HOST`, `SCENARIO_HOST`, and `RECONSTRUCT_HOST`; see [Vite configuration](octopus-frontend/vite.config.ts) and [nginx.conf](nginx.conf).

For Gerrit regression, CI can call `POST /api/change-review/{taskId}/regression` after deploying to the test environment. Completion callbacks validate the shared token and post a summary; see the business-testing documentation. The platform currently operates as a shared workspace without complete user login, tenant isolation, or object-level authorization.

## Development checks

[CI](.github/workflows/ci.yml) runs backend tests/compilation, Go vet/test, and frontend lint/tests/build on main pushes and pull requests. Some backend tests require real MySQL, Neo4j, and RabbitMQ services.

```bash
# From the repository root, with infrastructure available
GIT_PASSWORD=dummy \
OCTOPUS_ENCRYPTION_KEY=0123456789abcdef0123456789abcdef \
  ./gradlew :code-intelligence:test :octopus-review-agent:test :octopus-scenario-runner:test

(cd octopus-frontend && npm ci && npm run lint && npm test && npm run build)
(cd go-project-analyzer && go vet ./... && go test ./...)
```

PSI has separate [golden fixtures](jvm-project-analyzer/golden/README.md). Its [scheduled workflow](.github/workflows/psi-golden.yml) runs only when the repository variable `IDEA_DOWNLOAD_URL` is configured.

The [Agent effectiveness evaluation suite](evals/agent/README.md) includes 64 fixed regressions, 3 native regression tasks, 14 autonomous planning tasks, and 22 valid fault variants. It supports independent source/execution verification, paired reference/faulty targets, family-level holdouts, repeated-trial statistics, and cost telemetry. Run `python3 evals/agent/run.py self-check` to calibrate the evaluator and `replay` to verify production constraints. Agent results and human calibration are reported separately. [SQL / Redis verification](evals/datastore/README.md) adds isolated native generation and real MySQL, Redis, and JMeter experiments for entity correlation, counts, cache state, and TTL.

## Documentation

Most detailed documents are currently in Chinese.

| Document | Contents |
| --- | --- |
| [Agent architecture and evolution](AGENT_ARCHITECTURE.md) | Workspace, task contracts, persistence, recovery, API docs, source exploration; includes historical implementation notes |
| [Business API testing](octopus-scenario-runner/BUSINESS_TESTING.md) | IR, execution semantics, APIs, evidence, regression, and database migrations |
| [Project context and step completion](octopus-scenario-runner/BUSINESS_CONTEXT.md) | Background, environments, credentials, step memory, and whole-chain completion |
| [Repository background analysis](octopus-scenario-runner/REPOSITORY_ORCHESTRATION.md) | Plans, evidence, reports, and adoption |
| [YAML DSL](octopus-scenario-runner/DSL_REQUIREMENTS.md) | Declarative test syntax and boundaries |
| [JMeter extensions](octopus-jmeter-ext/README.md) / [Function SDK](octopus-jmeter-sdk/README.md) | Installation, data checks, request preparation, and custom tools |
| [Contributing](CONTRIBUTING.md) | Development collaboration |

Main stack: Java 21, Spring Boot 4.0.5, Gradle 9.4.1, IntelliJ Platform 2025.3, JavaParser 3.26.4, JGit 7.6, Go 1.26, React 19, TypeScript 6, Vite 8, Ant Design 5, MySQL 8, Neo4j 5, RabbitMQ, and JMeter 5.6.3. Build files and lockfiles define the exact versions.

## License

[MIT License](LICENSE)
