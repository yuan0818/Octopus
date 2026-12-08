# 业务 API 测试与 IR

本文保留业务模型、IR 与执行接口的详细语义；使用流程见[工作台与核心流程](../guides/workflows.md)，首次部署见[环境与首次启动](../getting-started/installation.md)。带日期的 Phase 章节记录对应阶段的实现背景。

本模块新增 `/api/business-testing`，前端入口为 `/business-testing`。已有 `/api/scenarios` 原型继续保留；新的业务测试链路使用独立的业务知识模型、人工确认、固定版本 IR 和外部 JMeter CLI。

```mermaid
flowchart LR
  D[Git 双版本 Diff] --> M[版本化 MethodNode / CALLS]
  M --> A[受影响 API]
  O[OpenAPI / 已有 Endpoint] --> N[Normalized API Operation]
  N --> F[Business Flow + Context + State + Test Point]
  F --> H[人工确认版本和 Oracle]
  A --> I[业务依赖传播与影响证据]
  H --> I
  I --> IR[固定 Test IR]
  IR --> V[语义和 Capability 校验]
  V --> J[可下载 JMX]
  J --> R[JMeter 5.6.3 CLI]
  R --> E[逐节点结果与来源映射]
```

## 已实现范围

- 从 OpenAPI 3 JSON 导入 method/path、类型、Schema、enum、Bearer/API key 及实现定位；解析本地 `$ref`。从已有 Endpoint 导入实现事实，匹配同一 system/service/method/path 的已导入契约，避免重复填写实现坐标。缺少契约的入口可以进入目录和流程草稿，不能生成可执行场景。
- 可视化业务依赖图；连线保存原因和 DATA/STATE/AUTH/BUSINESS/ORDERING 类型。Context 的生产者和消费者自动构成依赖，画布显示推导连线。
- 业务流程使用不可变修订版。保存请求中的 `revision` 是预期当前版本；并发修改返回错误。确认绑定该版本的 hash、服务端确认人和时间。草稿、拒绝版本不能生成或运行场景。
- 一条 Flow 的多个 Test Point 可使用独立断言和输入覆盖。生成使用已确认的完整 Flow，保留全部前置与独立检查；当前不做最小路径裁剪、自动重排业务关系或自动认可新 Oracle。预期提前终止、条件分支等负向路径需要单独的已确认 Flow，不能依靠当前 Test Point 隐式跳过后继节点。
- IR 0.1 支持 HTTP/JSON、明确状态码、JSON 字段/数组下标断言、类型化输入/输出、单一 Context 写入者、实体状态前置与后置校验、每步最多 60 秒固定等待。按稳定拓扑顺序串行执行一次。
- JMX 使用固定的编译模板；变量与测试输入作为数据传入，不插入可执行脚本。HTTP 请求由 JMeter 执行。前置校验在独立 guard 中完成，失败后停止线程，不发送该操作的 HTTP 请求；全部断言通过才提交提取的 Context。
- HTTP 接口提交有界异步队列（2 个执行进程，最多 32 个等待项），支持取消和 1–3600 秒总超时。HTTP 200、进程退出码 0 都不单独构成 PASS。只有完整必需采样集合且全部业务校验通过才能 PASS；中断、超时和基础设施异常为 INCONCLUSIVE。

## 启动

确认流程版本需要服务端审阅者身份：有登录认证时使用当前 `Principal`；本地无登录部署需给 scenario-runner 设置 `BUSINESS_REVIEWER=local-console`，并重新创建容器或重启服务。该名称会写入版本的 `confirmedBy`，用于标识本地控制台的人工确认，不代表经过认证的个人账号。默认不配置身份时仍拒绝确认；前端提交的审阅者名称不会被信任。

需要 Java 21、项目现有 MySQL/Neo4j，以及完整的 **Apache JMeter 5.6.3** 发行目录。只有编译/下载 JMX 时不要求安装外部 JMeter；服务内只使用 JMeter 序列化库和随模块携带的 Apache 配置资源。执行前检查外部运行时版本与 HTTP/Groovy JSON 文件。

1. 全新数据库执行初始化脚本 [`business-testing.sql`](https://github.com/yuan0818/Octopus/blob/main/octopus-scenario-runner/src/main/resources/db/business-testing.sql)。已有数据库根据实际版本应用尚未执行的[迁移](../operations/deployment.md)，全量初始化不能替代旧表升级；本模块 `ddl-auto` 保持 `none`。
2. 设置连接和执行环境，再启动服务：

```sh
export JAVA_HOME=/path/to/jdk-21
export SPRING_DATASOURCE_URL='jdbc:mysql://localhost:3306/octopus?characterEncoding=utf-8'
export SPRING_DATASOURCE_USERNAME='octopus'
# MYSQL_PASSWORD、NEO4J_PASSWORD 由运行环境提供
export NEO4J_URI='bolt://localhost:7687'
export NEO4J_USERNAME='neo4j'
export QUERY_SERVICE_URL='http://localhost:8080'
export JMETER_HOME='/opt/apache-jmeter-5.6.3'
export BUSINESS_REVIEWER='local-reviewer'
export TEST_ARTIFACT_DIR='/var/lib/octopus/business-tests'
./gradlew :octopus-scenario-runner:bootRun
```

默认端口 8086。确认优先使用已认证请求的 `Principal`；本地单人使用时可配置 `BUSINESS_REVIEWER`。请求体不能声明确认人。多人环境需要在接入层落实认证并把身份传到应用；本 MVP 没有新增账号、RBAC 或租户隔离功能。

3. 前端开发：

```sh
cd octopus-frontend
SCENARIO_API_TARGET=http://localhost:8086 npm run dev
```

打开 `/business-testing`。Vite 将 `/business-testing/api/*` 转到场景服务的 `/api/*`。发布静态前端时，反向代理须配置相同转发规则；SPA 页面路径与 API 前缀必须分开。

## 无需已有数据库的本地演示

从仓库根目录运行：

```sh
JMETER_HOME=/opt/apache-jmeter-5.6.3 ./gradlew :octopus-scenario-runner:businessTestingDemo
```

该 **test source set** 入口启动临时 Neo4j、内存 H2、回环 HTTP 模拟服务，在 `127.0.0.1:18086` 提供真实 Spring HTTP/JPA 接口。日志中的 `ISOLATED_BUSINESS_TESTING_READY` 给出模拟服务的 execution profile。前端使用 `SCENARIO_API_TARGET=http://127.0.0.1:18086`。退出后演示数据库不保留，不连接现有数据库；模拟 token 流程用于验证平台机制，业务规则需替换为实际系统的定义。

演示已保存一个未确认的两步流程。选择该草稿，检查输入、token 提取及 `ok == true` 断言，确认后生成场景，填入日志提供的 profile，再运行。示例定义位于 [`examples/business-testing`](https://github.com/yuan0818/Octopus/tree/main/octopus-scenario-runner/examples/business-testing)。示例 Flow 中的 `revision: 0` 适用于首次保存，实际 Operation 引用必须包含目录里的 revision。

## 数据与语义约定

### 两张图

实现图继续使用现有 `(MethodNode)-[:CALLS]->(MethodNode)`，每次查询同时限制 projectId、branch、commitId 与边版本，不沿 `SPRING_DI` 注入关系证明方法调用。

业务图增量：

| 节点 | 唯一键 | 关系 |
| --- | --- | --- |
| ApiOperation | operationId + revision | IMPLEMENTED_BY → 精确版本 MethodNode |
| BusinessFlow | flowId + revision | CONTAINS → FlowNode；HAS_TEST_POINT → TestPoint |
| FlowNode | flowId + flowRevision + nodeId | USES_OPERATION；DEPENDS_ON(kind, reason)；PRODUCES/REQUIRES → ContextVariable；USES_STATE_MODEL(ruleId) |
| ContextVariable | flowId + flowRevision + key | 保存类型与敏感标记 |
| StateModel | modelId + revision | 保存状态和迁移定义，不使用 CALLS |
| TestPoint | flowId + flowRevision + pointId | COVERS → FlowNode |
| BusinessImpactReport | hash | 不可变完整影响报告，包含代码证据与业务选择依据 |

`BusinessFlow.revision=0` 是写入版本分配用的内部记录，不参与业务查询。JSON 定义及图投影在同一事务写入。ApiOperation 契约修订不可改写，但允许追加实现坐标；IR 会固定生成时的完整契约快照。清理实现图后可通过 `POST /operations/refresh-implementation-links` 重建链接，声明的实现坐标仍保留。

### Context、状态和 Oracle

Context 是运行时 Map，使用 `auth.token` 等平面键；点号只是键名，不是表达式。支持 string/integer/number/boolean/object/array。每个键只能由一个初始声明或一个操作输出写入。实体 ID 建议使用 string；浏览器 JSON 编辑器遵循 JavaScript 数字精度。后端 JSON 读写保留 BigDecimal 精度，并对数值规范化后计算 hash。输入 `source` 为 `literal`、`context` 或 `secret`，后者映射到 execution profile 中声明的进程环境变量名称。

```json
{
  "inputs": {"token": {"source": "context", "value": "auth.token"}},
  "outputs": [{"key": "verification.id", "path": "$.data.id", "type": "string", "sensitive": false}],
  "states": [{
    "modelId": "order", "ruleId": "refund",
    "entityContext": "order.id",
    "observedContext": "order.observation.state",
    "observedEntityContext": "order.observation.id",
    "afterPath": "$.state", "afterEntityPath": "$.id"
  }]
}
```

状态模型示例：`{"modelId":"order","revision":"v1","entityType":"Order","states":["PAID","REFUND_PENDING"],"transitions":[{"ruleId":"refund","from":"PAID","to":"REFUND_PENDING"}],"origin":"HUMAN"}`。前置状态需要实际观察值或明确的初始事实；观察的实体 ID 必须等于目标 ID，响应中的实体 ID 和迁移目标也需匹配。后继操作使用新的输出键观察后续状态，不能覆写旧键。IR 不会因为调用了 refund 就自行认定状态已经改变。

每步必须有且仅有一个 `STATUS_EQUALS` Oracle，还可显式使用 `JSON_EQUALS`、`JSON_EXISTS` 或 `SCHEMA_CONFORMS`（见下文「回应契约校验」）。支持 `$`、`$.data.id`、`$.items[0].id`，不支持任意 JSONPath、表达式或脚本。预期拒绝的 4xx/5xx 只有明确状态码和全部业务断言通过才会 PASS。`intentionallyViolatedRule: "modelId/ruleId"` 必须对应实际使用的规则和拒绝 Oracle；执行时要求前置状态确实违反该规则，响应状态保持不变。

数组成员检查使用 `JSON_CONTAINS`（固定预期）或 `JSON_CONTAINS_CONTEXT`（预期为 `{key,type,field:null}` 变量引用）。路径必须定位到具体属性，如 `$.items[*].state`、`$.groups[*].members[*].role`；不要求固定下标。普通值数组可以使用 `$.tags[*]`。语义为“所选属性值至少一项严格相等”，不递归搜索对象中的其他字段，不做字符串/数字转换，也不允许整个对象作为成员预期。旧的数组路径加 `field` 配置继续按该属性比较，并在新报告中展示完整属性路径及选出的值。

`JSON_EXISTS` 的通配路径要求非空，且每个选中元素都有该属性；显式 `null` 仍算存在。成员比较中空集合、任一选中元素缺失目标属性或路径无法完整解析均不通过。`JSON_EQUALS` / `JSON_EQUALS_CONTEXT` 仍比较单个位置，不接受 `[*]`，避免混淆“至少一项”和“全部”。多个成员断言独立判断，不能据此证明它们命中同一个数组元素。输出提取和状态关联仍需指定单值路径。报告记录的是当次运行证据，旧报告不会被重新解释；更新配置后重新运行可生成属性级证据。

Schema 和 enum 是导入事实，不会自动变成业务断言；需要时显式添加 `SCHEMA_CONFORMS` 检查项。输入类型、确定性提取及人工确认的 Oracle 才决定执行判定。初始 Context 实际值不保存在场景或运行数据库中；secret 仅存引用。`literal` 会进入长期保存的 IR，应只用于可保存的测试数据。

### 影响证据

提交 `POST /api/query/business-test-impact`（code-intelligence）：

```json
{"projectIds":[1,2],"branch":"main","baseCommitId":"完整40位SHA","targetCommitId":"完整40位SHA"}
```

项目必须属于同一可访问 Git 仓库。应先完成两版本分析，并选择需要纳入传播的全部仓库模块。变更的旧坐标查询 BASE，新坐标查询 TARGET；删除 guard、方法或文件可从 BASE 图回溯。Reverse BFS 给出真实调用边组成的见证路径，不用固定深度截断，也不穷举全部路径。单版本节点/边各限制 10 万，超出返回错误。

缺少图/元数据、分析未完成或降级、读期间任务变化、未映射文件、非 Java/Go 文件改动会明确标记 `PARTIAL` 和原因。`STATIC_GRAPH` 只表示在选定的已分析静态范围内完成查询；反射、远程 RPC、动态注册等运行行为不因此获得完整覆盖保证。

场景服务的 `POST /impact` 将实现证据关联到 ApiOperation，再沿业务/Context/状态依赖传播到 Test Point。API 未映射会单独列出。完整报告持久化到 Neo4j；返回的 evidence ref 包含报告 hash。生成时验证该证据确实对应同一个 Flow 修订和 Test Point，不能随意注入字符串作为来源。

## 接口索引

以下路径均相对 `/api/business-testing`，成功响应直接返回 JSON；参数错误为 400、已知依赖不可用为 503。

| 方法与路径 | 用途 |
| --- | --- |
| GET /operations、POST /operations | 查询/保存规范化契约 |
| POST /operations/import-openapi | `{system, service, document, implementations}`；实现映射按原 OpenAPI operationId |
| POST /operations/import-endpoints | `{projectId, branch, commitId, system, service}` |
| GET /flows、GET /flows/{id}/{revision} | 查询业务知识 |
| POST /flows | 完整 Flow，revision 为预期当前版本 |
| POST /flows/{id}/{revision}/decision | `{expectedHash, accept}` |
| POST /impact | 同 code-intelligence 的双版本范围请求 |
| POST /scenarios | `{flowId, flowRevision, testPointId, changeEvidenceRefs?}` |
| GET /scenarios、GET /scenarios/{id}/ir、GET /scenarios/{id}/evidence | 固定场景与完整证据 |
| POST /ir/validate | 验证独立 IR 并返回执行顺序 |
| GET /capabilities | 当前编译器能力清单 |
| POST /scenarios/{id}/compile | execution profile → JMX、IR hash、source map、capability lock |
| POST /scenarios/{id}/runs | `{profile, timeoutSeconds}` → 202 + run |
| GET /runs、GET /runs/{id}、POST /runs/{id}/cancel | 生命周期与报告 |

Execution profile 的 `services` 按 **system.service** 取值，支持跨服务和跨系统使用同名服务。URL 仅含 HTTP(S) scheme/host/port/路径前缀，不含认证信息、query 或 fragment。请求不自动跟随重定向。

运行目录保存 `plan.jmx`、`source-map.json`、`capabilities-lock.json`、`knowledge-lock.json`、`change-evidence.json`、JTL 与进程日志。目录限制为当前 OS 用户访问；临时 `context.json` 使用 0600 并在 finally 删除。JTL 不保存请求/响应正文、头或 URL。业务报告同时保留脱敏后的请求、响应和检查点证据；详情见下文“执行证据采集与诊断上下文”。

导出的 JMX 可用完整 JMeter 5.6.3 单独运行；为 `-Joctopus.contextFile=/absolute/context.json` 提供初始 Context，并按生成时的 secret 引用配置环境变量。JMX 下载不包含运行时初始值。非平台运行的日志输出策略由执行者配置。

## Phase 1：变更闭环、契约校验、失败分析与建议度量（2026-10）

### 批量回归（变更 → 受影响测试点 → 批量执行）

`POST /api/business-testing/regression-batches`：

```json
{"projectIds":[1,2],"branch":"main","baseCommitId":"40位SHA","targetCommitId":"40位SHA（已部署到测试环境）",
 "environment":"test","timeoutSeconds":600,"initialContext":{"tenant":"qa"},"secretEnvironmentNames":{"api.key":"QA_API_KEY"},
 "triggerSource":"CI","externalRef":"jenkins#123","idempotencyKey":"ci:123","callbackUrl":"http://code-intelligence:8080/api/change-review/regression-callback"}
```

立即返回 202 和批次摘要；后台线程依次完成影响分析、为每个受影响的已确认测试点生成固定场景、按全局并发上限（`scenario.testing.regression.max-in-flight`，默认 2）提交运行，并汇总判定：任一 FAIL → FAIL；否则任一无法判定 / 跳过 / 错误 → INCONCLUSIVE；全部通过 → PASS；没有受影响测试点 → NO_AFFECTED_TESTS。

- 执行地址和初始变量来自项目背景（与运行页面「使用已保存的测试地址」相同的推导）；`initialContext` 只接受**普通测试值**，会随批次持久化。需要敏感变量的测试点会被标记为 SKIPPED 并写明原因，不会被当作通过。
- 执行队列满时条目保持 PENDING 下一轮重试；执行服务重启后遗留的 QUEUED/RUNNING 运行在超时后记为 INCONCLUSIVE。
- `GET /regression-batches`、`GET /regression-batches/{id}`、`POST /regression-batches/{id}/cancel`。前端入口「业务 API 测试 → 回归批次」。
- 回调只发往 `scenario.testing.regression.callback-allowed-prefixes` 内的地址，请求头携带 `X-Octopus-Callback-Token`（`OCTOPUS_REGRESSION_CALLBACK_TOKEN`），失败最多重试 5 次。

**接入 Gerrit**：CI 在把合入后的版本部署到测试环境后调用 code-intelligence 的 `POST /api/change-review/{taskId}/regression`（可选 `{environment, timeoutSeconds}`），它会用该变更审查任务的 base / merge commit 发起批次；批次结束后 code-intelligence 校验 token 并把摘要以评论回写到对应 change。只有为 patchset 提供预览部署时才建议开启 `octopus.change-review.regression.auto-trigger`。

### 回应契约校验 `SCHEMA_CONFORMS`

```json
{"id":"contract","kind":"SCHEMA_CONFORMS","path":"$","expected":null}
```

`expected` 为空时使用该步骤 `STATUS_EQUALS` 对应状态码在契约中的回应 Schema 校验整个回应体；也可以在 `expected` 中给出显式 Schema 并用 `path` 指向子文档。支持 type（含 null 与数组形式）、nullable、enum、const、properties、required、additionalProperties、items、长度/范围/pattern/multipleOf、uniqueItems、allOf/anyOf/oneOf/not；注释类关键字忽略。Schema 中有其他校验关键字或未展开的 `$ref` 时 IR 校验直接拒绝，避免"看似校验、实际忽略"。校验在 JMeter 子进程中由扩展执行（能力 `verify.schema`，需要更新 `octopus-jmeter-ext` distribution），违规信息只含路径与原因，最多 50 条，不含回应值。

**路径约定**：LLM 补全按「回应 JSON 位于 `$.body`」书写路径（如 `$.body.id`），人工编辑使用根路径（如 `$.id`）。运行时两种写法等价；若回应体根上确实有 `body` 字段，则按字面路径解析以兼容旧流程。LLM 不能提取或断言 `$.status`，状态码一律用 `STATUS_EQUALS`。

### AI 失败分析（只作建议）

`POST /api/business-testing/runs/{id}/triage`（可选 `{model}`）分析 FAIL / INCONCLUSIVE 运行，`GET` 读取已保存结果；报告抽屉中有「分析失败原因」按钮。模型收到失败步骤及其输入来源步骤的已脱敏请求、响应与检查值，其余采样的摘要（标签、状态码、耗时、检查结论），已确认的断言定义、输入的来源类型（不含字面值）与变更证据；总量受诊断上下文预算约束（见下节），不发送初始上下文实际值或凭据。输出必须符合固定结构（类别 PRODUCT_DEFECT / TEST_DATA / ENVIRONMENT / ORACLE_OUTDATED / TEST_DEFINITION / FLAKY / UNKNOWN、置信度、引用真实存在的步骤与断言），不合格的输出不保存。结果单独存放在 `business_run_triage`，**从不修改运行判定**；平台规则信号（基础设施错误、非 HTTP 状态码、5xx、Schema 违规、被阻断步骤、清理失败）与模型结论一起展示。

### 执行证据采集与诊断上下文

每次运行都需要 `octopus-jmeter-ext` 满足最低版本（`Octopus-Evidence-Version: 2`），见 [扩展 README 的最低版本要求](jmeter-extensions.md#最低版本要求)；升级场景服务时须同时重新安装 distribution。

请求、响应与检查值按“解析 → 脱敏 → 截断”的顺序写入运行目录的 `requests.jsonl`，并随报告保存。限制可通过环境变量调整：

| 配置 | 环境变量 | 默认值 | 说明 |
| --- | --- | --- | --- |
| `scenario.testing.evidence.max-body-bytes` | `EVIDENCE_MAX_BODY_BYTES` | 262144（256 KiB） | 单个请求/响应体及单个检查值上限，1 KiB–16 MiB；超出截断，`truncated=true` |
| `scenario.testing.evidence.max-run-bytes` | `EVIDENCE_MAX_RUN_BYTES` | 16777216（16 MiB） | 单次运行证据总量；超出后只保留大小与 sha256，`captureStatus=RUN_BUDGET_EXCEEDED` |
| `scenario.testing.evidence.capture-types` | `EVIDENCE_CAPTURE_TYPES` | JSON、`+json`、XML、`+xml`、`text/`、表单 | 采集正文的内容类型（精确类型、`+后缀` 或以 `/` 结尾的前缀）；其他类型 `captureStatus=TYPE_EXCLUDED` |
| `scenario.testing.evidence.triage-context-chars` | `TRIAGE_CONTEXT_CHARS` | 200000 | AI 失败分析的上下文上限，20000–230000 |

无论截断与否，`bodyBytes` 与 `sha256` 都描述原始正文。AI 失败分析发送失败步骤及为其提供输入的前序步骤的完整（已脱敏）证据，其余采样只发摘要；证据被截断或省略时以 `evidenceCompleteness` 和 `EVIDENCE_INCOMPLETE` 信号标明，模型在这种情况下不得给出高置信度。

### AI 建议度量

所有经 review-agent 的模型调用都会记录类型、模型、耗时、回应长度或失败类别（不记录提示词与输出原文）；单步记忆确认与整链统一采纳记为 ACCEPTED，前端也可通过 `POST /suggestion-metrics/feedback` 上报 REJECTED / EDITED。`GET /suggestion-metrics?days=30` 按类型/模型给出调用量、失败率、采纳率与 P50/P95 耗时；`POST /suggestion-metrics/evaluate {golden, candidate}` 对比模型补全结果与人工确认的黄金流程，给出 inputs / outputs / assertions 的 precision / recall / F1（忽略输出键与断言 id 的命名差异、`$.body` 前缀差异），用于换模型或改 prompt 前后的回归对比。

新增表：`business_regression_batch`、`business_run_triage`、`business_suggestion_event`（已有库执行 `db/migrations/20261010_phase1_regression_triage_metrics.sql`）。

## Phase 2：测试能力深化（2026-10）

### 轮询（异步接口）

在步骤上设置 `poll: {"intervalMillis": 2000, "timeoutMillis": 60000}`（编辑器「更多设置 → 轮询直到检查项通过」）：重复发送同一请求（含请求预处理），直到该步骤全部检查项（状态码、JSON 断言、Schema、状态观察）通过；超过时长或次数（`timeout/interval + 1`，最多 120 次）后按普通语义判定，超时即 FAIL 并附 `poll_timeout_after_N_attempts`。中间轮次在报告中记为 `POLL_RETRY`，不提交上下文、不触发失败停止；数据库 / Redis / Kafka 验证只在轮询结束后执行一次。间隔 200 ms–30 s，总时长 1–300 s；清理步骤不支持轮询。能力 `http.poll`，只依赖 JMeter 内置的 While 控制器。

### 运行租约与遗留运行回收

每个运行记录所属进程（`worker_id`）与心跳（`heartbeat_at`，默认每 15 秒）。心跳超过 `lease-seconds`（默认 120 秒）且不属于当前进程的 QUEUED / RUNNING 运行会被标记为 `INTERRUPTED`（判定 INCONCLUSIVE）：
QUEUED 说明“尚未开始执行，可直接重新运行”；RUNNING 说明“可能已部分调用被测接口，请检查测试数据后再重新运行”。**不会自动重放**。回收时会结束该运行目录下残留的 JMeter 进程，并删除 `context.json` / `connections.json` / `environment.json` 等含敏感值的临时文件，保留 JTL 等证据。多实例部署安全（只回收心跳过期的运行）。

### 运行历史与不稳定标记

`GET /api/business-testing/history?flowId=&testPointId=&limit=50` 返回测试点的运行历史，并按流程修订版给出不稳定判定：最近 10 次已结束运行中 PASS 与 FAIL 都出现且相邻翻转至少 2 次。这是启发式提示（部署版本变化也可能造成翻转）；批量回归中失败的测试点若被判为不稳定，原因中会附带提示，判定不变。

### 数据驱动执行

`POST /api/business-testing/data-runs`：`{scenarioId, services, environment?, secretEnvironmentNames?, initialContext?, rows:[{name, initialContext}], timeoutSeconds?}`。同一个已确认场景按行运行，每行只替换初始变量（流程通过 `source=context` 引用），不改变已确认的业务预期；需要不同预期的数据应建成独立测试点。数据行会持久化，只接受普通测试值，声明了敏感初始变量的场景请改用 secret 引用。判定：任一行 FAIL → FAIL；否则任一行无法判定 → INCONCLUSIVE；全部通过 → PASS。`GET /data-runs?scenarioId=`、`GET /data-runs/{id}`、`POST /data-runs/{id}/cancel`。

### AI 负向用例草稿

「生成用例候选 → AI 建议负向用例」或 `POST /api/business-testing/case-candidates/negative-suggestions {flowId, flowRevision, testPointId, limit≤10, goal?}`。模型只提出目标调用、输入覆盖值、拒绝状态码与业务拒绝断言；截止步骤、覆盖范围与输出抑制由平台按确定性负向规则构造。输入端口与类型、敏感参数、状态码与断言路径都对照已确认契约校验，不满足时候选标记为“待补充”（BLOCKED）并写明原因。结果只是草稿，加入流程后仍需保存并确认新版本。

新增表 `business_data_run` 与 `business_test_run` 的 `worker_id`、`heartbeat_at` 列（已有库执行 `db/migrations/20261012_phase2_run_lease_data_run.sql`）。

## DSL I1：YAML 场景、JMeter 扩展与轮询授权（2026-10）

需求见 [DSL_REQUIREMENTS.md](../decisions/dsl-requirements.md)，实施计划见 [DSL_IMPLEMENTATION_PLAN.md](../decisions/dsl-implementation.md)。本增量不调用 LLM 完成转换。

**DSL 工作台**（`/business-testing/dsl`）：编写 YAML 场景，实时 lint（一次报告全部问题，带行列号与建议），选择固定的分支/提交后「转换预览」或「保存为草稿」。

- 写法：`- POST /orders` 简写，或 `call` + `with`（路径参数 / 请求体顶层字段 / 查询 / 契约声明的请求头）+ `headers` + `as` + `expect` + `wait` + `poll` + `cleanup`。值可以是字面量、`${别名.字段}`、`${env.x}`、`${secret.x}`、`${input.x}`、`${fn.函数(参数)}` 或 `"Bearer ${secret.token}"` 这样的拼接；字面量中的 `${` 写作 `$${`。在 `{ }` / `[ ]` 中使用 `${...}` 需加引号。
- 断言：`status 200`、`$.state == "PAID"`、`$.id exists`、`conforms`，或映射 `{status: 409, $.code: ORDER_NOT_PAID}`。负向步骤（4xx/5xx）必须带业务断言且是最后一步，自动截止并抑制输出。自然语言与 `db:` / `redis:` / `kafka:` 验证在 I1 只提示“需要推导”，草稿列为待补充。
- 严格线性：`if`、`loop`、`retry`、`parallel` 等控制键直接报错；转换结果每步一个 SERIAL 阶段；编译后由 `JmxLinearGuard` 校验 JMX 只含固定脚手架（While 仅用于已授权轮询，脚本必须逐字等于平台模板）；JMeter 以 `httpclient4.retrycount=0` 运行，业务请求不做传输重试。
- 确定性推导（均标注来源）：契约中唯一的成功状态码；同名同类型（或 `别名Id` ↔ `id`）的必填参数依赖，标为“规则推导·待核对”；函数版本按目录固定。其余缺失项列为 pending，不猜测。
- 双向转换：`GET /dsl/render?flowId&revision` 把任意有序流程渲染为规范 DSL（只输出声明项）；DSL 来源的流程渲染再转换得到哈希相同的 Flow。含 PARALLEL、状态约束、数据层断言的流程会明确报错而不是静默丢失。保存草稿时若定义未变化（只改注释/格式）不产生新修订版，并在 `business_dsl_source` 记录 DSL 哈希与 Flow 哈希。

**JMeter 扩展与函数**（`/business-testing/extensions`）：

- 扩展开发：依赖 `octopus-jmeter-sdk`（仅编译期），在 JMeter 函数类上标注 `@OctopusTool`/`@ToolParam`/`@ToolOutput`/`@ToolExample`/`@ToolError`，建议继承 `OctopusFunction`；类名需含 `.functions.` 与版本段（如 `com.acme.functions.v1_0_0`）。见 [SDK 说明](jmeter-sdk.md)。
- 上传后：ASM 读取字节码与注解（不加载、不执行）→ JMeter 合规与元数据契约校验 → 安全扫描（进程、网络、脚本引擎、JNDI 等直接拒绝；文件、反射、线程、读写 JMeter 变量等作为警告）→ 与已发布扩展的版本 / 类名冲突检查 → 隔离 JMeter 子进程按 JMeter `ClassFinder` 规则发现并执行全部示例（PURE 执行两次）→ 通过即可由上传者直接发布（无人工审核）。发布时 JAR 安装到 `JMETER_HOME/lib/ext/octopus-x-*.jar` 并写入 `octopus-extensions.json`；运行前核对 SHA-256，不一致则拒绝运行。运行时与 JMeter 同进程，不做运行时隔离。
- I1 中扩展可用于 `REQUEST_VALUE` / `REQUEST_TRANSFORM` 阶段（作为预处理计划的 `x.<name>@<version>` 动作执行；参数逐个构造为 `CompoundVariable` 并按 JMeter 规则转义，不拼接 `${__fn()}` 文本）；`RESPONSE_DECODE` / `EXPECTED_VALUE` 的运行时接入在 I2。
- 统一函数目录：平台工具 + JMeter 内置函数白名单（`jm.digest`、`jm.timeShift` 等，不暴露写变量参数）+ 已发布扩展；`GET /functions`、`/functions/describe`、`/functions/docs`、`POST /functions/try`（仅 PURE、普通字面量；扩展在隔离进程中试算）。步骤补全时模型通过 `search_functions` / `describe_function` / `try_function` 按需发现（每次补全最多 10 次调用、6 轮、5 次试算），目录不会整体注入提示。

**轮询授权**：轮询只允许用于使用者在「轮询授权」中对具体 API（项目 + 方法 + 路径 + 签名）显式授权、并设定间隔 / 最大次数 / 超时的接口；平台不根据 HTTP 方法、只读标注或文档推断。步骤参数只能等于或严于授权；DSL `poll: true` 使用授权参数。Flow 固定 `授权ID@修订号`，授权被修改或撤销后引用它的流程不能确认或运行。Phase 2.1 已有的轮询流程需补充授权后才能继续运行。

迁移：执行 `src/main/resources/db/migrations/20261014_dsl_extensions_poll_authorization.sql`；重新安装 `./gradlew :octopus-jmeter-ext:distribution`（含 `ExtensionProbe` 与 SDK）。

接口：`POST /api/business-testing/dsl/lint`、`/dsl/translate`、`GET /dsl/render`、`/dsl/schema`；`/extensions`（上传、发布、停用、启用、弃用、文档）；`/functions`（检索、描述、文档、LLM 工具定义、试算）；`/poll-authorizations`（授权、撤销）。

## 扩展边界

当前 capability registry 包含 `http`、`json` 和受控数据验证 `verify.sql` / `verify.redis` / `verify.kafka`。SQL / Redis 已接入源码测试设计与用例生成，支持同一步 HTTP 提取值作为查询参数；详情、判定语义及真实执行评测见 [数据验证说明](../development/datastore-evaluation.md)。数据验证不是任意 JDBC/Redis/MQ 操作。`crypto.*`、gRPC、XML/protobuf、任意脚本、通用 poll/retry、并发和条件分支等不受支持的能力仍会明确拒绝，不会静默降级。运行数据验证需安装 `Octopus-Verification-Version: 6` 扩展，支持逐次 SQL / Redis 查询和返回结果的脱敏记录、页面查看及报告导出。

当前实现是单服务实例内的进程监督与队列，不是分布式 worker 调度器。服务意外退出后，遗留 RUNNING/QUEUED 记录不会自动重放；需检查残留 JMeter 进程后再处理，不能靠重新提交掩盖可能已执行的副作用。后续生产化需要 worker 所有权、恢复/租约、制品留存清理和服务访问控制。

代码状态事实抽取与自动生成更多负向 Test Point 是后续阶段；失败分析已在 Phase 1 以只作建议的形式提供（见上文）。本次的生成、依赖推导、影响传播、绑定和判定均为确定性处理；模型输出将来仍需经过同一确认与验证边界。

## 验证

```sh
JAVA_HOME=/path/to/jdk-21 JMETER_HOME=/opt/apache-jmeter-5.6.3 \
  ./gradlew :octopus-scenario-runner:test
JAVA_HOME=/path/to/jdk-21 ./gradlew :code-intelligence:test \
  --tests '*ChangeMethodDetectorTest' --tests '*GitImpactCoordinatesTest' \
  --tests '*BusinessTestImpactServiceTest' --tests '*QueryEndpointRoutesTest'
cd octopus-frontend && npm run build
```

未设置 `JMETER_HOME` 时，CLI 测试显式跳过；HTTP 测试仍验证持久化和编译，但跳过运行部分。测试使用真实临时 Git、Neo4j、HTTP 服务、H2/JPA 和 JMeter；源码分析器输出在跨模块测试中是明确的 metadata fixture，不等于已验证任意真实业务仓库的静态分析覆盖率。


### Agent 精准测试

`@精准测试`（原 `@变更回归`，任务 ID 保持 `REGRESSION`）在已有回归执行器前加入契约检查、源码行为覆盖评估和缺口用例生成。比较输入条件、响应分支及具体 property 预期，数组可用 `[*]`；只调用接口、只检查状态码或容器存在均不代表业务覆盖。已有用例即使来自旧提交，只要同模块/入口的请求与响应契约兼容，且输入、分支、属性预期匹配目标源码设计，即可保持原版本复用；契约或预期变化则形成缺口。非入口、配置和索引盲区触发保守扩大选例，并保留未知原因。

覆盖报告说明已有用例的纳入/排除依据及源文件到设计的关联。补充草稿需审阅确认后继续；真实执行还需确认环境与固定清单。批次持久化 flow/revision/hash 与选择摘要，执行时不重新计算候选，恢复时使用原批次幂等键。仍有未补齐的行为要求、未知范围或执行数量截断时，所有已执行用例 PASS 也只能得到总体 INCONCLUSIVE；单项结果原样保留。运行时代码覆盖率尚未采集，不将静态调用图或设计匹配计为运行触达。

该流程复用现有 API 文档、目录/内容搜索/按行读取、用例编译、审阅、执行和报告服务。旧的 CI/Gerrit `regression-batches` API 保持原批次语义，历史 Agent 任务按保存的能力快照恢复，无需数据库结构迁移。


## DDL 前置取证与完整响应覆盖

新建 SQL 数据验证时，`DESIGN_CASES` 在生成查询计划前通过 `READ_DATASTORE_SCHEMA` 读取所选环境的真实表结构。工具参数仅有已配置连接、模块和表名；空表列表列出目录。MySQL 保存 `SHOW CREATE TABLE` 原文，PostgreSQL 保存 JDBC 元数据投影并明确来源（不是原始迁移 DDL）。同时保存列、类型、可空性、主键、外键、读取时间及结构摘要。它不读取业务行，不接受任意 SQL，也不向模型提供连接凭据。单批最多 12 张表，超过结构预算会明确失败而不截断后继续生成。

结构读取发生在 SQL 计划生成前；源码实体和 migration 用于定位及解释，不能代替本次目标环境的 DDL。提交设计和编译候选时均校验结构证据，未读取的表、环境不匹配或不存在的列会被拒绝。独立验证编辑器也必须先选表；`POST /api/business-testing/verifications/schema` 可读取表目录或 DDL，`/suggest` 的 `tables` 指定生成前实际读取的表。

用户要求完整返回体/响应与存储一致性且已配置连接时，所有成功响应的设计按完整契约检查覆盖；任何显式 API 与存储字段比较同样触发覆盖检查。普通 API 契约测试和独立存储状态检查不因此被强制转换为完整返回体一致性测试。服务器枚举字段而不是信任模型选择的 outputs；`READ_RESPONSE_FIELDS` 保存清单，`CHECK_RESPONSE_COVERAGE` 保存每个字段关联的检查和缺口。普通响应包装字段只在识别到 data 包装结构时按契约检查，其余业务字段要求当前响应与存储的动态比较，COUNT、EXISTS、TTL 和字段存在性不算一致性覆盖。

完整响应使用独立的 `DATASTORE_RESPONSE`，保留旧 `DATASTORE_VERIFY` 的序列化与历史哈希。`reads` 每轮批量读取所有所需列，`expected` 用 `$row/$rows/$column` 组装完整嵌套对象，Redis 用 `$json` 引用整个 JSON。比较严格区分 null、缺失和类型，检查全部对象键；数组按声明的业务键关联并检出漏项、多项、重复身份，可额外检查顺序。`times` 明确 local_datetime/instant/date/time、精度及有证据的时区，未指定时区的 DATETIME 不隐式转 UTC。当前 HTTP 文档按调用 ID 捕获，直接比较，无需通过非空标量 outputs 中转。查询仅使用本次请求绑定，可比较作为请求定位条件的 id，禁止用响应 ID 列表过滤预期集合。未展开引用/组合契约仍阻断。该检查不升级旧的已确认场景，也不把静态字段覆盖当运行通过。DDL 结构证据与源码提交分别记录：DDL 反映读取时的目标环境，不能声称属于源码 commit。

服务器已能确定的执行器能力缺口直接转为不可执行设计（execution=null），逐路径保存阻断原因，并在 BLOCK_DATASTORE_DESIGN 中保留原始查询意图供审阅。纯粹漏掉可支持字段仍要求修复，不能借能力缺口跳过；不为已经确定无法表达的比较反复请求 LLM 修复。

每个完整响应计划最多 12 个读取，每次 SQL 最多 100 行、单次结果 1 MB；超限或连接/映射失败输出 VERIFY_ERROR，不作为业务缺陷或通过。缺失/额外/重复值输出 VERIFY_MISMATCH，报告保留差异路径、两边值和 presence，以及每次参数化查询、绑定参数和原始返回结果（统一脱敏与采集限额）。跨连接读取属于同一观测轮次，不保证分布式事务快照。SQL 仍是独立单表参数化读取，复杂关联在声明式映射中组装；没有支持任意 SQL、源码 query 复制或脚本。
