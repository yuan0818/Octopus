# LLM 生成 SQL / Redis 查询验证

SQL 和 Redis 验证已接入 Octopus 原生源码测试设计：`DESIGN_CASES → GENERATE_CASES → Flow/TestPoint → IR → JMX → JMeter`。也可以在用例编辑器中单独生成、预览和修改数据验证。生成前通过只读工具访问数据库结构元数据，不读取业务行，不自动执行候选；执行沿用已有用例确认流程。

## 使用方式

1. 在项目或模块的目标环境配置连接，并填写结构说明：SQL 表名、字段、类型及业务关联；Redis key 前缀、业务 ID、Hash 字段、JSON 结构和过期规则。凭据仍由环境配置管理，模型只接收逻辑连接标识、结构说明和变量声明。
2. 选择仓库、源码版本、模块和环境，要求 Agent 验证真实业务结果。例如“支付成功后，用响应中的订单 ID 查询该订单，确认恰好一条 PAID 记录；缓存状态同样为 PAID，且存在有效 TTL”。
3. 审阅生成的 HTTP 提取和 `DATASTORE_VERIFY` 断言。每条查询应关联本次业务对象；涉及租户或用户时还需对应范围条件。结构说明不足时先补充信息；连接存在不代表模型推断的表和 key 正确。
4. 编译和执行后，在 `verify:<步骤>:<断言>` 样本查看实际值与预期。业务不匹配为 FAIL；连接、类型、查询或观测失败为 INCONCLUSIVE，不计为缺陷检出。

结构化检查的外层 `path=null`，`expectedJson` 是完整验证计划的 JSON 字符串。计划的 `connection` 必须来自当前环境允许的连接。变量允许当前 HTTP 调用提取值、已完成上游输出及已声明普通环境变量；不允许未来输出或敏感输出。编译保留生成阶段的原始计划，后续补全不能静默改写预期。

## API 与存储一致性

存在性、固定业务状态与 API 字段一致性分别计量。`COUNT = 1` 不能证明 API 返回的数据正确；两边各自等于一个常量也不作为动态响应一致性的证据。

将待比较的本次响应标量字段声明为当前 HTTP 调用的 `outputs`，例如 `task.branch -> $.body.data.branch`；SQL 读取 `branch` 后配置 `expect={"path":"$.rows[0].branch","operator":"EQ","value":{"source":"response","value":"task.branch"}}`。Redis GET/HGET 同样用 `source=response` 与 `$.value.data.branch` 等路径比较。多字段逐项添加，报告只证明实际比较过的字段。

服务端要求 response 变量来自同一调用的非敏感标量输出，拒绝环境/上游/未来值冒充。SQL 必须按业务实体 context 参数关联、读取业务列；不能 COUNT、不能把被比较列/预期变量放进 WHERE。执行器在同一次 SELECT 中确认恰好一行后比较，零行、多行、缺失字段、不同类型均不能通过。合法的独立 COUNT、状态、TTL 检查保持原语义。

以上 `DATASTORE_VERIFY` 保留普通标量兼容路径。完整响应使用 `DATASTORE_RESPONSE`，无需提取标量 outputs，支持 null、字段缺失、嵌套对象、集合关联与明确时间转换；连接/提取失败不作为缺陷检出。

## 一次读取、多字段比较

编译器在同一 HTTP 调用内合并兼容的 `source=response` 一致性断言，保留原始用例、字段预期和 IR/hash。SQL 连接、表、身份过滤、等待时间相同时合并读取列；Redis 连接、命令、key、Hash field、等待时间相同时共享一次 GET/HGET 返回 JSON。每组每轮只查询一次，并用这一份结果比较所有字段；只有同一轮全部匹配才通过，不能累积不同轮次的成功。报告保留每个字段的 PASS/FAIL、所属查询组和最终观测轮次。

只读本次目标字段和限定业务实体，沿用最多 30 列、100 行、结果大小限制；超过合并列数上限会拆组。不同 SQL 条件、连接、等待窗口、Redis key/命令/Hash field 不合并。TTL 是独立命令。传统固定状态检查可能有先后等待语义，保留其独立查询与顺序，并作为合并边界。

验证 query 与被测 query 独立：允许依据实体定义、DDL、migration、主键/唯一键和环境结构说明确定表、列及身份，不能照搬业务源码 SQL、@Query、Mapper、ORM 查询的投影、WHERE、JOIN、排序或分页。模型生成约束与 Skill 均按此要求；运行器仍从受限结构化计划生成参数化 SQL，不执行源码中的查询文本。缺少独立身份/字段依据时保留缺口。

## 查询和断言语义

| 能力 | 支持范围及判定 |
| --- | --- |
| SQL | MySQL / PostgreSQL，单表只读 SELECT；标识符校验与引用、PreparedStatement 参数绑定；最多 100 行、1 MB 结果 |
| SQL 条件 | EQ / NE / GT / GE / LT / LE；IS_NULL / IS_NOT_NULL 不绑定参数，其 `value=null` |
| SQL 唯一性 | COUNT 查询必须比较 `$.rows[0].count`，如 EQ 1。聚合结果的一行不证明匹配记录存在或唯一；业务字段状态使用另一条字段查询验证 |
| SQL 空结果 | 普通查询 `$.rowCount EQ 0`；字段路径只能引用已选择的列；不会把空列表当业务通过 |
| Redis | GET / HGET / EXISTS / TTL；key 由前缀及普通值或变量构成，只有 HGET 接受 field |
| Redis EXISTS | 在 `$.value` 与 boolean 比较；不能以“返回值存在”证明 key 存在 |
| Redis TTL | `-2` 表示 key 不存在，`-1` 表示无过期。GT 0 验证有效剩余 TTL；如需期限上限，再增加 LE 上限断言，避免不稳定的秒级精确比较 |
| 结果语义 | EXISTS 表示非 null；IS_NULL 表示路径存在且值为 null；NOT_EXISTS 表示路径缺失；容器类型错误不能当字段缺失通过 |
| 比较 | EQ / NE / GT / GE / LT / LE；数值按数值比较。缺失值、错误类型不能用 NE 绕过 |

没有增加任意 SQL、JOIN、写操作、Redis 扫描或 Lua 脚本执行。额外 `query` / `script` / 连接参数字段会被拒绝。查询语法安全和业务断言有效是两个条件：按 `status=PAID` 查到其他订单仍可能误报，必须审阅对象关联、唯一性和业务字段。

执行节点需要同步安装新版扩展：`./gradlew :octopus-jmeter-ext:distribution`，将 `octopus-jmeter-ext/build/jmeter-extension/` 安装到 JMeter。扩展 manifest 的 `Octopus-Verification-Version` 必须为 `8`；旧节点会明确拒绝运行数据验证，防止缺少查询证据或比较语义时静默降级。SQL/Redis 缺省单轮读取，异步重试须显式指定次数、间隔及原因；评测同时断言实际读取次数和 HTTP 调用次数。

### 查询与结果记录

平台运行报告的每项 SQL / Redis 数据检查下，展开「查询与完整结果」即可查看每次实际观测，包括等待窗口内的重试。SQL 保留真实 PreparedStatement 模板、按顺序绑定的参数及类型、数据库与方言、返回的全部行和 `rowCount`；Redis 保留命令、解析后的完整 key、Hash field（如适用）及原始返回内容。每次还记录开始时间、查询耗时和返回/错误状态。没有把参数插入 SQL 字符串来伪造“最终 SQL”。

这些证据在运行期间生成，经 `requests.jsonl` 合并进平台持久化的 `reportJson.samples[].datastore`，可在页面复制或通过「下载完整报告」导出。旧报告不会事后补造查询内容；需要重新运行。当前只为 SQL / Redis 记录逐次查询证据，Neo4j 尚未接入原生执行器。

记录沿用执行证据脱敏与大小策略：连接凭据不进入查询记录，敏感列/JSON 字段/已声明敏感值先脱敏；单项默认 256 KiB、单次运行默认 16 MiB，可用 `scenario.testing.evidence.max-body-bytes` / `max-run-bytes` 配置。超限会明确标为截断、总量超限或遗漏次数；查询本身仍受 100 行及既有结果大小限制，超限是观测失败。NULL 返回与未取得结果分开记录，采集失败不改写业务判定。

### 在当前 Octopus 平台验证

`platform-compose.yml` 在现有 `octopus-all_default` 网络中启动独立 Redis 与测试缓存适配层，入口只绑定 `127.0.0.1:18088`，转发真实 `GET /api/analysis/tasks/5`。它不是 Octopus 业务源码的原生 Redis 功能。环境 `datastore-validation` 使用 `business_mysql` 与 `task_cache`，并配置 `analysisTaskId`、`expectedCommit`。

在平台 Agent 选择固定提交、模块和环境 → `@生成用例` → 审阅此用例 → 生成运行版本 → 交给 Agent 运行。测试控制接口 `POST /__evaluation/control` 支持 `REFERENCE`、`STALE_STATUS`、`MISSING`、`NO_EXPIRY`，仅修改该适配层的独立测试缓存。故障对照复用同一已确认场景，不修改 LLM 生成的查询和预期；结束后恢复 `REFERENCE`。

## 固定回放与真实执行评测

无需数据库的 12 个新增回放加入 [Agent 测评集](agent-evaluation.md)，覆盖模型输出约束、连接和变量范围、设计到 JMX、NULL、计数、Redis 标量语义以及预期保留。SQL 参数和 NULL 测试使用 H2 的两种兼容模式；这不等于真实 PostgreSQL 集成已验证。

```sh
export JAVA_HOME=$(/usr/libexec/java_home -v 21) # macOS；其他系统配置 JDK 21
python3 evals/agent/run.py replay
python3 evals/datastore/run_integration.py --runtime podman \
  --jmeter-home data/tools/apache-jmeter-5.6.3 \
  --out evals/agent/results/datastore-local
```

真实集成需要本地 Podman 或 Docker 和已安装 JMeter；脚本不安装 JMeter。它创建独立 MySQL 8.4、Redis 7 容器，使用随机 loopback 端口，复制 JMeter 后安装扩展，最后删除自身容器和临时 JMeter，不修改现有实例。输出目录必须是新目录。

8 个 JUnit 测试实际执行 10 个独立实验：正常 SQL/Redis/TTL、HGET/EXISTS/缺失 Hash 字段、数据库未写入、重复记录、缓存未更新、无过期、key 缺失、错误凭据，以及同一缺陷上的弱/强查询对照。SQL 验证连接只授予 SELECT。每次实验单独保存计划、IR、JMX、JTL、日志和实际判定；报告包含镜像标识、文件 SHA256、JUnit 和清理结果。验证凭据临时文件被删除且不留在证据中。跳过测试、缺失样本或混合运行证据均不能通过。

**模型响应在这里固定，MySQL、Redis、JMeter 是真实执行。** 缺陷场景得到 FAIL 是测试检出缺陷；弱查询得到 PASS 是有意保留的无效断言对照。这些结果验证工程链路与 oracle 校准，不是在线 LLM 生成成功率。现有 HTTP campaign 暂不执行数据验证；不把本集成结果混入其 22 个缺陷分母。在线模型评测仍需独立任务、冻结候选、重复采样及未公开业务数据。

## 真实 LLM 单轮测评

[live_cases.json](https://github.com/yuan0818/Octopus/blob/main/evals/datastore/live_cases.json) 预先固定 14 个任务：6 个 SQL、6 个 Redis 可执行任务，另有 2 个缺结构时应澄清的任务；每任务只生成一次。19 个缺陷场景为任务与变体的配对数，不能称为 19 种生产缺陷。正常业务结构和变量声明提供给模型，缺陷设置、评判规则及目标状态不进入模型输入。

```sh
python3 -m unittest discover -s evals/datastore -p 'test_*.py' -v
JAVA_HOME=$(/usr/libexec/java_home -v 21) python3 evals/datastore/run_live.py \
  --model deepseek-flash --runtime podman \
  --out evals/agent/results/datastore-live-round1
```

该入口需要已运行的本地 Docker `octopus-review-agent` 及其模型注册数据库，模型名称也可省略以使用注册列表首项。它只读选中模型配置，在子进程内存中解密凭据，通过当前源码的 `BusinessFlowSuggestionService → LLMIntegrationService.callOnce → HttpLLMAdapter` 实际调用供应商。不会重启、部署或更新现有业务服务；API 凭据不写入输出文件。临时模型服务、MySQL/Redis 容器、JMeter 副本在结束后清理。

生成走当前原生 `VerificationController`，所有候选先冻结，再经原生设计校验、IR、JMX 与真实 JMeter 执行。HTTP 步骤和上下文配置由夹具预先提供，模型负责数据查询及预期；这不是完整自主源码探索能力测评。输入输出完整保存，拒绝的模型输出也保留，不修改计划、不补跑生成、不按失败反馈调整断言。

指标口径：

- **计划接受率**：通过原生查询结构、连接和变量校验的计划数 / 12；与准确率分开。
- **首轮生成准确率**：符合预先定义的业务语义与对象关联、原生编译成功且正确版本真实执行 PASS 的任务数 / 12。语义规则见 [live_scoring.py](https://github.com/yuan0818/Octopus/blob/main/evals/datastore/live_scoring.py)，允许声明的等价布尔和整数 TTL 比较。
- **缺陷检出率下界**：同一冻结候选在正确版本 PASS，缺陷独立状态 oracle 为 false，且原生 verify 样本实际返回 VERIFY_MISMATCH 的场景数 / 19。无效生成、未执行和基础设施未知保留在分母，但分别列出，不能算漏检的已解析样本。
- **正确版本误报率**：正确版本原生运行 FAIL 的任务数 / 12；未知执行单列。
- **澄清正确率**：结构不足时返回 `plan=null` 和明确问题的任务数 / 2，不能混入可执行任务分母。

运行前独立校准所有目标变体，实际运行再保存数据库、缓存状态快照。SQL/Redis 各追加一个连接故障控制，应为 INCONCLUSIVE，不进入缺陷分母。报告含模型请求/响应、实际 tokens、候选 hash、每个场景的 IR/JMX/JTL/日志、源码摘要与清理记录。配置模型名不能证明网关底层路由模型身份；费用没有供应商账单时保持未知。一轮小样本没有稳定性或生产泛化结论。

### 数值生成约束与前后比较

查询生成使用 `verification_plan_v2` 类型契约。SQL COUNT 与 Redis TTL 的字面量预期限定为 number，Redis EXISTS 限定为 boolean；数值比较的 context 预期只能引用已声明的 integer/number 变量。文本字段的 `"001"` 保持字符串。没有自动把模型的 `"1"` 转为 `1`，也没有隐藏重试；后端仍拒绝不匹配的类型。

验证生成入口沿用模型注册的结构化输出配置：`json_schema` 发送原生 Schema，`json_object` 请求 JSON 模式并在提示中提供类型契约，未开启时使用相同契约提示。JSON 模式本身不能代替数值类型校验。每次实际调用的 `responseFormat` 保存在模型调用证据中。

```sh
python3 evals/datastore/compare_live.py \
  --before evals/agent/results/before \
  --after evals/agent/results/after \
  --out evals/agent/results/comparison
```

对比要求两轮完成、任务和缺陷分母一致、评分器与执行实现不变、模型配置/温度/输出预算与公开输入一致，并检查夹具镜像、原始证据摘要、候选冻结与基础设施控制。当前允许的源码差异明确限定为本次数值类型生成修复及对应测试/证据记录；其他变化会拒绝比较。报告保留未执行场景，单轮改善不等于稳定性结论；Schema 带来的输入 tokens 开销也需单独考虑。


## 已确认真实业务用例验证

```sh
JAVA_HOME=$(/usr/libexec/java_home -v 21) python3 evals/datastore/run_business.py \
  --out evals/agent/results/datastore-business-new
python3 evals/datastore/check_business_neo4j.py \
  --out evals/agent/results/datastore-business-neo4j-new
```

该入口面向当前本地 Octopus 自验证环境，固定读取三条已有 CONFIRMED 用例及 task=5、project=8、commit `7eda852fd72e38fb60bf6db695158ff5100396de`。环境前提变更应另建任务版本，不能替换为虚构订单后继续称为真实业务验证。脚本不会更改原用例或业务数据。它复制操作契约和流程，先执行原始用例，再用真实 LLM 一次生成每项 SQL 计划；通过当前原生设计、IR、JMX，在实际 HTTP API 与 MySQL 上执行。连接结构说明由实体源码提供，测试过程的逻辑连接只存在于隔离配置中，没有写入常驻服务。模型仅见结构和变量声明，运行凭据只在子进程环境和短期执行文件中使用。

业务查询目标包括状态、任务数量、已完成步骤数量、NULL、提交归属和不存在任务。404 用例不能声明成功响应才存在的 task.id；主键范围内的属性比较与 COUNT=1 允许等价表达。判定同时要求对象关联、语义、原生编译和真实执行。额外错误预期对照只验证断言能报错，**不能当作真实缺陷检出率**；连接不可达应为 INCONCLUSIVE。保留执行前后业务行快照、原用例 hash、原始模型输出、冻结候选和各次 JMeter 证据。

Neo4j 脚本对真实方法调用边做独立图查询与 HTTP 返回的多重集合比较，包括重复关系、属性、分支与提交范围。它不是原生 Neo4j 验证适配器。完整支持矩阵、纳入建议与最低测评要求见 [SUPPORT.md](../reference/datastore-support.md)。

### 真实 Octopus API 的 Redis 缓存场景

```sh
JAVA_HOME=$(/usr/libexec/java_home -v 21) python3 evals/datastore/run_business.py \
  --redis-cache --runtime podman \
  --out evals/agent/results/datastore-business-redis-new
```

Octopus 当前任务详情接口没有原生 Redis 缓存。这一入口按测试需要，在随机 loopback 端口启动隔离的 cache-aside 适配层：真实请求 `GET /api/analysis/tasks/5`，缓存完整响应；独立测试 String 与 Hash 配置、120 秒过期和仅对隔离缓存生效的 DELETE 失效接口。保留原始已确认用例的 HTTP 字段断言，新增数据验证经原生 CaseDesign / Flow / IR / JMeter 执行。该适配层不是对常驻 API 的部署或产品功能声明。

7 个真实 LLM 生成任务分别检查状态、提交版本、Hash payload、存在性、TTL 正数、TTL 上界、失效后不存在。模型只接收正常结构、目标和变量声明，每任务一次生成，所有候选冻结后执行。11 个 task×fault 配对覆盖旧状态、旧提交、错 key、漏写、漏 Hash 字段、永久缓存、超长过期、失效未删除；故障预先独立校准，运行时再次读真实 Redis 确认。正常态通过且有效故障被原生 VERIFY_MISMATCH 检出才计入检出数；无效或缺失候选保留在固定分母。另测连接故障的 INCONCLUSIVE。

功能前检还会实际验证冷读、缓存命中时不访问上游、失效后重新读取上游、真实 TTL 过期。脚本创建并清理独立 Redis 容器，不使用本机默认 Redis，不改动真实任务数据。报告的缺陷检出率适用于这个基于真实 API 的测试缓存场景，不能推广为已部署 Octopus Redis 缓存或线上缺陷召回率。

### API 字段一致性的平台配对测评

`platform_consistency_cases.json` 固定字段与缺陷；`run_platform_consistency.py --scenario <已确认新场景> --baseline-scenario <原场景> --context <Agent Context JSON> --out <新输出目录>` 通过平台 Agent 执行冻结用例。需要上述本地测试适配层、datastore-validation 环境和任务 5；不修改真实业务记录。测试适配层提供 API_BRANCH、API_CURRENT_STEP、CACHE_BRANCH、CACHE_CURRENT_STEP、BOTH_BRANCH 等故障。

使用 `--new-only --require-batched` 检查合并读取是否保持每个字段的独立判定，并确认同组字段来自同一轮读取。结果保存到本地输出目录，不纳入 Git。

### 完整返回体与数据库、缓存比较

生成流程先枚举完整响应契约，通过 `READ_DATASTORE_SCHEMA` 获取当前环境 DDL，再生成独立查询和映射。SQL 的全部读取表与字段必须有 DDL 证据；不能照搬业务源码 query。完整响应断言 `DATASTORE_RESPONSE` 包含 `reads`、`expected`、`arrays`、`times` 和 `timeoutMillis`：

- 每个 `reads` 指定受限 SQL 或 Redis 读取，引用已保存连接和本次请求变量。
- `expected` 用 `$row/$rows/$column` 将多个表的读取结果组装为完整 JSON；`$json` 引用 Redis 完整 JSON。包装字段可用契约常量，业务字段不能硬编码或遗漏。
- 对象按完整键集合比较，区分 null、缺失与额外字段；数组按身份键关联并检查漏项、多项及重复，只有明确要求才比较顺序。
- 时间规则区分 local_datetime、instant、date、time 和精度；无时区 DATETIME 不自动转 UTC，存在 DST 歧义时拒绝猜测。
- 各轮读取完成后统一比较，不能累积不同轮次的字段成功。正常数据首轮通过；差异在配置的等待窗口内重新读取。

完整映射在设计及 IR 阶段按响应契约校验。可空字段、多行和集合应使用完整映射；未展开引用或组合契约仍保留明确缺口。运行报告展示组装后的完整预期、实际 API 响应、差异路径以及全部查询和返回结果。单次查询的行数/大小限制与证据脱敏规则保持有效；超限不是通过或业务缺陷。

先在平台生成、审阅并确认 SQL 与 Redis 两个独立完整响应场景，将场景 ID 写入本地 `scenarios.json`，格式为 `{"SQL":"<scenario-id>","REDIS":"<scenario-id>"}`，再执行：

```sh
python3 evals/datastore/run_full_response_platform.py \
  --scenarios /path/to/scenarios.json \
  --out evals/agent/results/full-response-new
```

脚本通过平台正常执行入口复用冻结 IR，校验真实任务未变化，并在结束时恢复测试缓存。结果区分数据库比较与提前发生的 HTTP 断言拦截。API 和缓存同时出现相同错误时，Redis 一致性可能通过；应结合独立数据库 oracle 评估检出能力。

## 空值省略兼容回归

`run_null_equivalence_platform.py` 通过 `prepare-verification` 工具、正式 Flow/Scenario API 和 JMeter 验证 SQL 与 Redis 的字段级兼容规则。输入 `--scenarios` 为包含 SQL/REDIS 场景 ID 的 JSON；脚本创建明确标记的手工测试副本，只为 `$.data.repoConfigId` 添加规则，保留原始场景。运行 `python3 evals/datastore/run_null_equivalence_platform.py --scenarios /path/to/scenarios.json --out evals/agent/results/null-equivalence`。

覆盖严格模式与兼容模式的正常空值、空字段遗漏，以及兼容后仍须失败的该字段非空值变化、其他字段值变化和列表漏项，共 14 组。断言实际读数、HTTP 只调用一次、应用规则的字段存在性、失败差异与完整查询证据，最终恢复隔离缓存并核对业务原数据和原始 IR 未改变。此回归不调用 LLM，不作为生成准确率测评。

## 源码驱动的多存储生成与遗漏检查

真实模型回归必须从新建 Agent 任务开始，不复用手工完善后的查询。向模型提供固定提交、目标 API、实际测试入口源码及已配置环境，让模型先识别存储责任，再生成同一次 HTTP 下的检查。记录 `ASSESS_STORAGE`、DDL 读取、工具准备、`CHECK_STORAGE_COVERAGE`、生成草稿、确认版本及实际运行。

正常态应实际读取全部必要存储；配对故障至少包含缓存单独错误，以及 API 与缓存相同错误而数据库保持正确。后者检查独立数据库判定是否被遗漏。保留查询次数、完整 query/result、差异路径、模型修复记录和原始业务数据校验；结束后恢复隔离缓存。结果仅适用于该固定 API 和测试缓存入口，不能推广为全仓库存储发现召回率。

对完成生成且仅含一个用例草稿的真实 Agent 会话运行：

```sh
python3 evals/datastore/run_storage_planning_platform.py \
  --session <本轮会话ID> \
  --out evals/agent/results/storage-planning-new
```

该脚本通过正式 API 采纳并确认原始草稿，验证删掉存储断言会被平台拒绝，再运行正常态、缓存单独错误、接口与缓存相同错误以及恢复态。若生成结果有多个草稿或仍缺字段、连接、存储责任，将保留失败而不自动修改查询。
