# Octopus — 代码智能与业务 API 测试平台

[English](README.en.md) | [Agent 架构](AGENT_ARCHITECTURE.md) | [业务测试说明](octopus-scenario-runner/BUSINESS_TESTING.md)

Octopus 把固定代码版本的源码、API 契约、调用链、测试用例和运行证据连接起来。通过 Agent 工作台委派 API 文档生成、用例生成、代码审查和精准测试，再在专业控制台审阅、编辑和执行，追溯每一项结论的来源。

## 从目标到可检查的结果

| 你要完成的工作 | Octopus 提供的能力 | 主要产物 |
| --- | --- | --- |
| 理解仓库及接口 | Java/Kotlin 与 Go 分析、跨模块源码探索、仓库背景分析 | 版本化调用图、源码证据、待采用背景 |
| 生成 API 文档 | 提取参数、校验约束、响应结构、状态码及适用条件 | 可查看和下载的 OpenAPI 文档、解析缺口 |
| 新建或完善用例 | 基于需求、源码与契约规划步骤，补全参数与预期，生成正常/异常/边界候选 | 可审阅草稿、覆盖说明、静态检查结果 |
| 管理并执行测试 | 用例库、业务流程编辑、环境与变量、固定场景版本、JMeter 执行 | 实际请求/响应、检查点预期与实际值、执行报告 |
| 评估代码变更 | 上下游调用查询、跨版本链路对比、代码审查、影响分析与批量回归 | 修改/测试要点、审查问题、影响证据、回归结果 |
| 诊断失败 | 结合已脱敏的真实运行证据分析原因 | 原因假设、证据引用和后续验证建议 |

**草稿、静态检查和实际运行是三个不同阶段。** 模型生成的设计需要审阅；执行需要确认场景及环境；运行结论来自执行器，AI 诊断不会改写 PASS / FAIL / INCONCLUSIVE。

## 界面与工作流

以下截图采自 2026-12-04 的本地运行界面，使用 Octopus 自验证数据；显示的通过、失败和解析缺口仅对应图中的记录。

### 1. Agent 工作台

根地址 `/` 默认进入 `/agent`。选择仓库、分支、提交、模块、环境和模型，输入目标或使用 `@` 任务，也可以上传需求参考文件。会话保存历史、任务进度、产物和已确认记忆；专业页面可携带对象上下文返回 Agent。

![Agent 工作台：会话历史、任务入口与参考文件](images/agent-workspace.png)

当前内置任务：

| 任务 | 用途 |
| --- | --- |
| `@生成API文档` | 生成固定版本的接口文档与源码依据 |
| `@生成用例` | 统一处理新建、演进、补全及覆盖增强；先检查 API 文档，再生成和静态校验 |
| `@运行测试` | 确认范围后执行已确认场景并观察结果 |
| `@诊断运行` | 分析运行证据及失败原因 |
| `@分析仓库` | 生成带来源和待确认项的仓库背景报告 |
| `@查询背景` | 查询指定版本已采用的背景知识 |
| `@精准测试`（兼容 `@变更回归`） | 分析变更、评估属性与行为覆盖、补齐缺口，确认固定清单后执行 |
| `@代码审查` | 审查指定版本及入口的代码与调用链，保存问题和覆盖缺口 |

工作台按有界、顺序任务推进，保留检查点和子任务标识；关闭页面后可恢复查看。生成用例不会自动执行被测接口；运行授权与草稿采纳分别处理。

### 2. API 文档与源码证据

文档按 Header、Path、Query、Cookie、Body 展示参数，记录必要性、类型、约束、默认值、响应字段和状态来源。文档与用例生成共用不可变契约快照；跨模块探索补充带适用条件的规则。无法确定的字段、动态行为和探索缺口会明确列出。

![API 文档：请求参数、响应契约与解析缺口](images/api-documentation.png)

源码探索支持目录浏览、文本/正则搜索、按行读取、符号及直接引用查询，限定在选定仓库与代码版本内。仓库背景报告需采用后才成为可查询背景。

### 3. 用例库与执行版本

在 `/business-testing/cases` 按项目、API、类型和状态查询用例，检查步骤、预期、流程版本和最近运行。Agent 草稿经采用后进入用例库；人工参数、断言与已有测试点在更新时保留并检查冲突。

业务流程确认后生成固定场景版本，编译为 Test IR / JMX，再由 Apache JMeter 执行。支持 YAML DSL、数据驱动执行、授权轮询、可选清理步骤，以及数据库/Redis/Kafka 检查和自定义函数扩展。

![用例库：测试范围、断言、已确认版本及最近运行](images/case-library.png)

### 4. 运行报告与诊断

完整报告展示实际请求、响应、检查点的预期与实际值、执行状态和失败原因，并支持下载。证据先脱敏再按预算截断；旧运行缺失的证据需要重新执行才能补齐。失败诊断保留原执行结论，并区分确证与待验证假设。

![业务测试报告：运行结论、请求目录与实际请求响应](images/run-report.png)

异步接口是否真正成功，取决于用例是否包含状态轮询及终态断言；提交请求返回成功本身不代表后台任务已完成。

### 专业控制台入口

| 路径 | 用途 |
| --- | --- |
| `/console` | 平台概览与专业工具入口 |
| `/repos`、`/analysis` | 仓库配置、Git 同步、分析任务与步骤状态 |
| `/query/callgraph`、`/query/class`、`/query/endpoints` | 调用链、类详情、入口查询 |
| `/change-summary` | 入口在两个版本间的变化与测试要点 |
| `/review` | 审查结果、源码证据、建议采纳/拒绝；发起审查使用 Agent |
| `/background/query`、`/background/tasks` | 已采用背景、分析历史与报告审阅 |
| `/business-testing/cases` | 用例库、待采纳建议、运行版本；“更多工具”提供 DSL |
| `/business-testing/results` | 单次运行、批量回归；`/business-testing/results/:runId` 为完整报告 |
| `/business-testing/apis` | 接口目录、外部 OpenAPI 契约导入 |
| `/business-testing/environments` | 服务地址、变量组、环境变量与连接凭据 |
| `/business-testing/tools` | 扩展函数、工具和轮询授权 |
| `/admin` | 模型配置及第三方集成（如 Jira）；内置任务由代码与 Skill 资源维护 |

旧的 `/review/history`、`/background/analysis` 及业务测试子页面保留兼容跳转；`/scenarios` 是早期原型入口。

## 本地启动

### 前置条件

- JDK 21；构建使用仓库自带 Gradle Wrapper。
- Docker 或 Podman 及 Compose，用于 MySQL 8、Neo4j 5、RabbitMQ。
- Node.js 22.x（22.13+）或 24+，npm、Git；需同时满足前端开发、测试与 lint 工具要求。
- IntelliJ IDEA 2025.3：运行 JVM PSI 分析服务时需要，本地脚本面向 macOS。
- Go 1.26+：运行 Go 分析服务时需要，版本以 [go.mod](go-project-analyzer/go.mod) 为准。
- Apache JMeter 5.6.3：实际执行测试时需要；仅编译和下载 JMX 不需要。

### 首次启动完整工作台

在仓库根目录执行。以下数据库和密钥示例仅用于本地开发：

```bash
export OCTOPUS_REPO_ROOT="$PWD/data/repos"
export OCTOPUS_ENCRYPTION_KEY=0123456789abcdef0123456789abcdef
export BUSINESS_REVIEWER=local-dev
# 已安装 JMeter 时指向其目录；这是 dev-start.sh 使用的默认位置
export JMETER_HOME="$PWD/data/tools/apache-jmeter-5.6.3"

docker compose -f docker-compose.infra.yml up -d --wait

# 仅全新数据库：scenario-runner 的 ddl-auto 为 none，需要先建表
# 已有数据库请按下文“升级已有数据库”处理
docker exec -i octopus-mysql mysql -uroot -proot octopus \
  < octopus-scenario-runner/src/main/resources/db/business-testing.sql

./dev-start.sh --no-infra
```

打开 [Agent 工作台](http://localhost:3000/agent)。在 [Agent 配置](http://localhost:3000/admin) 注册可用模型（Base URL、API Key、API 格式等），在环境与变量中配置被测服务地址。固定版本任务还需要先完成仓库分析。

`dev-start.sh` 构建并启动 **8080–8086 的七个后端服务及 3000 前端**，构建 JMeter 扩展并在有效的 `JMETER_HOME` 下安装。它**不启动 JVM/Go 分析器、不执行数据库迁移，也不安装 JMeter**。未设置加密密钥时会使用 `logs/.dev-encryption-key`；此密钥及显式配置的密钥都需保持稳定，否则已存凭据、会话和检查点无法解密。

```bash
./dev-start.sh             # 同时启动基础设施并构建服务
./dev-start.sh --no-build  # 使用已有构建产物
./dev-stop.sh              # 停止脚本管理的服务
./dev-stop.sh --infra      # 同时停止基础设施容器
```

日志在 `logs/`，PID 在 `logs/pids/`。脚本遇到已占用端口会跳过对应服务；更新代码后需停止并重启相关服务，不能仅凭脚本返回就认为运行的是新版本。

### 启动语言分析器

按目标语言在独立终端中运行，两个脚本均为常驻进程：

```bash
# JVM / Java / Kotlin，默认端口 8377
./run-jvm-analyzer-local.sh
# IDEA 不在默认安装位置时：
# IDEA_HOME="/Applications/IntelliJ IDEA.app" ./run-jvm-analyzer-local.sh
```

```bash
# Go，默认端口 8378
./run-go-analyzer-local.sh
# 自定义路由框架包白名单：OCTOPUS_GO_ROUTER_PKGS=pkg1,pkg2
```

PSI 不可用时 JVM 分析使用 JavaParser 降级；Go 分析器不可用时会标记降级，当前没有替代 Go 解析器。降级结果不代表完整语义分析。

### 发起第一次代码分析

在 `/analysis` 提交本地目录，或调用：

```bash
curl -X POST http://localhost:8080/api/analysis/local \
  -H 'Content-Type: application/json' \
  -d '{"projectPath":"/absolute/path/to/repository"}'
```

请求返回任务信息后，在分析页确认最终状态及步骤结果，再在 Agent 的任务上下文中选择仓库和版本。本地 Git 分析使用锁定提交的源码快照；非 Git 目录可做基础分析，但不能提供固定提交的契约事实。容器部署时路径必须在分析服务可见的挂载目录内。

### 升级已有数据库

全量 [business-testing.sql](octopus-scenario-runner/src/main/resources/db/business-testing.sql) 用于初始化新库，不能替代已有表的升级。根据已部署版本和实际表结构，按日期应用尚未执行的 [db/migrations](octopus-scenario-runner/src/main/resources/db/migrations) 脚本；其中部分包含 `ALTER TABLE`，不要无条件重复执行。

近期新增表的迁移包括：

| 迁移 | 内容 |
| --- | --- |
| `20261026_case_generation_agents.sql` | 用例生成任务、探测记录和环境授权 |
| `20261130_agent_workspace.sql` | Agent 会话和记忆 |
| `20261201_environment_variable_groups.sql` | 环境变量组 |

执行测试还需同步更新 `octopus-jmeter-ext` distribution。普通 `dev-start.sh` 会执行安装；手动构建或使用 `--no-build` 时，按 [JMeter 扩展说明](octopus-jmeter-ext/README.md) 安装匹配版本。

### 单服务开发与 Docker

使用 `./gradlew :<模块名>:bootRun` 启动单个后端；手动运行时需自行提供该模块的环境变量。核心后端示例：

```bash
GIT_PASSWORD=dummy \
OCTOPUS_ENCRYPTION_KEY=0123456789abcdef0123456789abcdef \
  ./gradlew :code-intelligence:bootRun
```

前端开发：

```bash
cd octopus-frontend
npm ci
npm run dev
```

默认 [docker-compose.yml](docker-compose.yml) 只启动 Git 服务和 nginx 前端，后端由宿主机提供。Dockerfile 复制已有产物，因此先构建：

```bash
./gradlew :octopus-git:bootJar
(cd octopus-frontend && npm ci && npm run build)
docker compose up -d --build git frontend
```

可选 [docker-compose.jvm-analyzer.yml](docker-compose.jvm-analyzer.yml) 额外容器化 JVM 分析器和 code-intelligence；它仍不是完整平台部署，其他后端与基础设施需另外运行。该模式还需预先构建 `:code-intelligence:bootJar`、`:jvm-project-analyzer:jar` 并设置 `OCTOPUS_ENCRYPTION_KEY`。不要与本地脚本同时占用相同端口。

## 架构与模块

```mermaid
flowchart TB
    UI["React 前端 · Agent 工作台 / 专业控制台 :3000"]
    UI --> S["scenario-runner :8086<br/>会话 · API 文档 · 用例 · 编译与执行编排"]
    UI --> C["code-intelligence :8080<br/>分析 · 版本 · 契约与源码查询 · 影响范围"]
    UI --> R["review-agent :8083<br/>模型网关 · 代码审查 · 规划与诊断"]
    S --> C
    S --> R
    S --> J["JMeter 5.6.3 + 扩展<br/>实际请求 · 检查点 · 运行证据"]
    C --> A["语言 Adapter<br/>JVM PSI :8377 / JavaParser · Go :8378"]
    C --> G["Git :8081 / 源码还原 :8082"]
    R --> C
    R --> G
    C --> D["MySQL · Neo4j"]
    S --> D
    Q["分析调度 :8085 / RabbitMQ"] --> C
    B["仓库配置 :8084"] --> G
```

| 模块 | 职责 | 端口 |
| --- | --- | --- |
| `code-intelligence` | 分析编排、语言分发、版本化图谱、契约/源码查询与影响分析 | 8080 |
| `jvm-project-analyzer` | IntelliJ PSI 插件，Java/Kotlin 语义与 Spring 框架关系提取 | 8377 |
| `go-project-analyzer` | `go/packages` + `go/types`，调用关系、接口实现与路由识别 | 8378 |
| `octopus-git` | Git 仓库操作 | 8081 |
| `octopus-code-reconstruct` | 按提交读取 Git tree/blob、源码切片与检索 | 8082 |
| `octopus-review-agent` | 模型管理与调用、代码审查、变更总结、业务规划及需求源集成 | 8083 |
| `octopus-code-base` | 仓库配置与同步 | 8084 |
| `octopus-analysis-scheduler` | 定时/批量分析调度 | 8085 |
| `octopus-scenario-runner` | Agent 协调、背景编排、API 文档、用例库、Test IR/JMX、报告与回归 | 8086 |
| `octopus-jmeter-ext` / `octopus-jmeter-sdk` | JMeter 执行扩展与自定义函数 SDK | — |
| `octopus-infra/*` | 共享模型、配置、MySQL、Neo4j、JGit 与记忆支持 | — |
| `octopus-frontend` | React SPA 与开发代理 | 3000 |

基础设施端口：MySQL `3306`、Neo4j Bolt `7687` / 浏览器 `7474`、RabbitMQ `5672` / 管理台 `15672`。

### 分析能力与边界

- **JVM 双引擎**：JavaParser 已使用 Symbol Solver 解析源码及兄弟模块中的类型/调用；PSI 补充 Java/Kotlin 深度语义与框架关系。JavaParser 不是纯文本解析，但当前未配置依赖 JAR 的类型解析器，未解析依赖仍可能造成缺边。
- **Go 类型分析**：基于语言类型系统解析调用与接口实现，路由识别依赖框架白名单。接口扇出为保守的静态候选，不能等同运行时路径。
- **版本与证据**：图谱和契约按代码版本保存；已提交源码从 Git 读取。跨版本对比及回归范围依赖对应版本的分析结果。
- **静态分析范围**：反射、动态注册、远程调用及未解析框架关系可能留下覆盖缺口。受影响入口帮助确定回归范围，不能保证所有运行时影响均已覆盖。
- **语言扩展**：当前 Adapter 为 JVM 与 Go；TypeScript/Python 尚未接入。新增语言实现 [ProjectAnalyzer](code-intelligence/src/main/java/io/yuan/octopus/analyzer/ProjectAnalyzer.java)，通过 Spring 注册，由 `supports()` 与优先级分发。

## 关键配置

| 变量 | 默认值 / 用途 |
| --- | --- |
| `OCTOPUS_ENCRYPTION_KEY` | 必填，16/24/32 字节；相关服务保持一致且稳定，用于凭据、会话与检查点加密 |
| `OCTOPUS_REPO_ROOT` | `/data/repos`；读写仓库的服务须共享一致路径，本地可用 `$PWD/data/repos` |
| `GIT_PASSWORD` | 核心配置无默认值；本地脚本用 `dummy`，远程 Git 按实际认证配置 |
| `MYSQL_PASSWORD` / `NEO4J_PASSWORD` | 本地基础设施使用 `root` / `octpus123`；单服务手动启动时按各模块配置提供 |
| `BUSINESS_REVIEWER` | 本地无登录模式的业务流程审阅者；确认流程需要身份 |
| `JMETER_HOME` | JMeter 5.6.3 安装目录；本地脚本默认 `data/tools/apache-jmeter-5.6.3` |
| `QUERY_SERVICE_URL` / `REVIEW_AGENT_URL` | 场景服务访问 code-intelligence / review-agent，默认 `http://localhost:8080` / `http://localhost:8083` |
| `PSI_SERVICE_URL` / `GO_SERVICE_URL` | 默认 `http://localhost:8377` / `http://localhost:8378` |
| `OCTOPUS_LOCAL_ALLOWED_ROOTS` | 本地分析允许的目录，逗号分隔；默认空 |
| `OCTOPUS_ANALYSIS_MAX_CONCURRENT` | 默认 `2`，分析管线并发上限 |
| `OCTOPUS_REGRESSION_CALLBACK_TOKEN` | code-intelligence 与 scenario-runner 共用的 Gerrit 回归回调 token |
| `OCTOPUS_DDL_AUTO` | code-intelligence 默认 `update`；scenario-runner 单独固定 `none` |

前端开发代理可用 `QUERY_API_TARGET`、`REVIEW_API_TARGET`、`SCENARIO_API_TARGET`、`RECONSTRUCT_API_TARGET` 覆盖。容器 nginx 使用 `API_HOST`、`REVIEW_HOST`、`SCENARIO_HOST`、`RECONSTRUCT_HOST`，详见 [Vite 配置](octopus-frontend/vite.config.ts) 与 [nginx.conf](nginx.conf)。

Gerrit 回归可由 CI 在测试环境部署完成后调用 `POST /api/change-review/{taskId}/regression` 发起，结束后校验共享 token 并回写摘要；详见业务测试文档。当前平台采用共享工作区模式，尚无完整用户登录、租户隔离与对象级授权。

## 开发验证

[CI](.github/workflows/ci.yml) 在 main 推送和 PR 时执行后端测试/编译、Go vet/test、前端 lint/单测/构建。后端部分测试需要真实 MySQL、Neo4j、RabbitMQ。

```bash
# 基础设施就绪后，在仓库根目录执行
GIT_PASSWORD=dummy \
OCTOPUS_ENCRYPTION_KEY=0123456789abcdef0123456789abcdef \
  ./gradlew :code-intelligence:test :octopus-review-agent:test :octopus-scenario-runner:test

(cd octopus-frontend && npm ci && npm run lint && npm test && npm run build)
(cd go-project-analyzer && go vet ./... && go test ./...)
```

PSI 独立使用 [golden 样例](jvm-project-analyzer/golden/README.md) 验证；[定时工作流](.github/workflows/psi-golden.yml) 需配置仓库变量 `IDEA_DOWNLOAD_URL` 才会运行。

[Agent 全流程与有效性测评集](evals/agent/README.md) 提供 64 个固定回放、3 个原生回归任务、14 个自主规划任务和 22 个有效缺陷变体。支持独立源码/执行证据核验、正确/缺陷版本配对测试、按家族保留集、重复运行统计与成本遥测。运行 `python3 evals/agent/run.py self-check` 校准评分器，`replay` 验证生产实现约束；真实 Agent 成绩与人工校准分别报告。 [SQL / Redis 验证](evals/datastore/README.md)另提供原生生成到真实 MySQL、Redis、JMeter 的隔离实验，覆盖业务关联、计数、缓存与 TTL。

## 文档导航

| 文档 | 内容 |
| --- | --- |
| [Agent 架构与演进](AGENT_ARCHITECTURE.md) | 工作台、任务契约、持久化、恢复、API 文档与源码探索；含历史实施记录 |
| [业务 API 测试](octopus-scenario-runner/BUSINESS_TESTING.md) | IR、执行语义、接口、证据、回归与数据库迁移 |
| [项目背景与步骤补全](octopus-scenario-runner/BUSINESS_CONTEXT.md) | 背景、环境、凭据、步骤记忆及整链补全 |
| [仓库背景分析](octopus-scenario-runner/REPOSITORY_ORCHESTRATION.md) | 分析计划、证据、报告和采用 |
| [YAML DSL](octopus-scenario-runner/DSL_REQUIREMENTS.md) | 声明式用例语法与能力边界 |
| [JMeter 扩展](octopus-jmeter-ext/README.md) / [函数 SDK](octopus-jmeter-sdk/README.md) | 安装、数据库检查、请求预处理与自定义工具 |
| [贡献指南](CONTRIBUTING.md) | 开发协作约定 |

主要技术：Java 21、Spring Boot 4.0.5、Gradle 9.4.1、IntelliJ Platform 2025.3、JavaParser 3.26.4、JGit 7.6、Go 1.26、React 19、TypeScript 6、Vite 8、Ant Design 5、MySQL 8、Neo4j 5、RabbitMQ、JMeter 5.6.3。版本以各构建文件和锁文件为准。

## License

[MIT License](LICENSE)
