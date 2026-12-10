# Octopus JMeter 扩展

除数据库与中间件验证外，还支持 [请求加密、签名及预处理工具](request-preparation.md)。

业务描述 → LLM 验证草稿 → 人确认 TestPoint → Test IR → JMX → JMeter 扩展执行。生成阶段只允许读取 DDL 结构，不查询业务行；运行时不再次调用 LLM。

## Agent 数据校验工具

数据校验与函数扩展共用 `/api/business-testing/functions` 目录：`search_functions` 检索，`describe_function` 读取契约，`prepare_verification` 准备执行计划。响应校验阶段为 `RESPONSE_VERIFY`。

| 工具 | 用途 |
| --- | --- |
| `verify.response@1` | 完整 API 返回体与数据库／缓存一致，包括嵌套对象、数组身份、空值和明确的时间规则 |
| `verify.sql@1` | 数据库字段、记录数或有依据的业务状态检查 |
| `verify.redis@1` | 缓存字段、存在性、剩余有效期检查 |
| `verify.kafka@1` | 本次调用后的关联消息检查；源码用例设计入口当前仍仅支持 SQL／Redis |

`prepare_verification` 的参数为 `{name:"verify.response@1", arguments:{plan:结构化计划}}`，也可通过 `POST /api/business-testing/functions/prepare-verification` 调用。返回 `state=NOT_EXECUTED` 和 `check={kind,path,expectedJson}`。它复用 JMeter 扩展的计划解析与规则检查，不访问业务数据，也不产生通过结论。Agent 在 `DESIGN_CASES` 中通过 `FUNCTION_TOOLS` 调用目录；SQL 工具准备前检查本轮环境的 DDL 证据与连接范围，最终仍检查请求关联和完整契约覆盖。现有断言格式、确认版本和历史用例保持兼容。

数据校验工具的运行结果依赖实际观测，标记为 `OBSERVATION`，不能通过只允许纯函数的 `try_function` 提前执行。查询、JSON 解析、精确数值比较、数组关联和时间处理都由 JMeter 扩展负责。转换依据契约，不把字符串数字、缺失/null 或无时区日期时间随意视为相等。

用例库、候选预览、编辑卡片默认展示业务检查目标；查询计划与字段映射放在“技术详情”。运行报告默认展示通过、失败或无法判定，以及接口值和存储值的具体差异；完整查询、结果及原始检查证据仍可展开查看。数量、TTL 和部分字段检查不会显示为完整响应一致性。

## 空字段与序列化兼容

完整响应检查默认严格区分字段缺失与 JSON `null`。如果契约或序列化约定明确允许省略某个空字段，可在该检查的技术详情中「允许省略空值的字段」添加路径与依据，或在 `verify.response@1` 计划中设置：

```json
"nullEquivalences": [
  {"path": "$.data.repoConfigId", "reason": "契约允许此可选字段在空值时省略"}
]
```

路径必须指向已映射的具体对象字段，可用 `[*]` 指定列表中每项的字段；不接受全局通配、根对象、列表元素或身份字段。只有一侧缺少字段、另一侧明确为 `null` 时视为等价，双方非空值、字符串 `"null"`、空字符串、零、false、缺少记录及未配置字段仍严格比较。规则缺省、null 或空数组均保持旧的严格行为；不修改原始接口或查询证据。

报告逐项记录实际使用的兼容规则、字段存在性与依据，通过文案明确为「按已声明的兼容规则比较通过」。有其他差异时仍失败并标红。规则会纳入已确认预期的快照与 hash，修改后需生成新版本，历史运行不改判。Agent 仅在用户明确要求或取得契约/序列化依据时生成规则，不从失败结果反向放宽预期。

## 在工作台使用

1. 在「项目背景」选择项目、模块和环境，保存连接。用途与数据结构中写清楚表与字段、Redis key 格式，或 Kafka topic、消息 key 与消息字段。主机与凭据填独立字段。
2. 在 Flow 的接口步骤里点击「验证数据库 / Redis / Kafka」，选择背景中的连接，填写业务目标，例如“支付后，orders 表中本次 order.id 对应的 status 为 PAID”。
3. 点击「AI 生成验证」，检查表、字段、参数绑定与预期值。可以直接编辑表单，也可以手工配置。缺少结构信息时模型应返回待补充问题；不会自动连接、扫描数据库或补造表结构。
4. 点击「加入当前测试点」，保存并确认整个 Flow。修改查询或预期值会改变 TestPoint 的 oracle hash，需要重新确认版本与生成场景。
5. 运行时填写环境标识和测试地址。连接按已确认计划中的项目/模块/连接 ID，在该环境解析；不会回退到其他环境。模块覆盖替换整个连接，未覆盖的连接继承项目凭据。
6. 报告区分接口响应检查、Kafka 观察起点和每项数据验证。业务预期未满足是 FAIL；连接/权限/结构/扩展或观察范围故障是 INCONCLUSIVE。

初始数据与当前步骤/上游步骤的输出均可作为查询参数或预期值。引用其他步骤输出时自动参与依赖排序和循环检测。本步骤的输出在 HTTP 响应提取成功后供验证使用。

## 已实现范围

| 类型 | 查询 | 返回值与限制 |
| --- | --- | --- |
| MySQL / PostgreSQL | 单表参数化 SELECT，明确字段或 COUNT(*)，1–10 个 AND 过滤条件 | `$.rows[0].status`、`$.rows[0].count`、`$.rowCount`；最多 100 行，超限不作通过判断 |
| Redis | GET、HGET、EXISTS、TTL | `$.value` 或 `$.value.status`；GET/HGET 的 JSON 自动解析，EXISTS 为布尔值、TTL 为秒数；明确 key，不执行扫描/写入/脚本 |
| Kafka | 指定 topic、精确匹配消息 key、验证 JSON 字段 | `$.value.status`；接口调用前记录各分区日志末端，之后读取已提交消息；最多 100 分区、1000 条记录；不创建 topic、不加入消费组、不提交消费位点 |

勾选「只统计匹配数量」时，断言字段必须使用 `$.rows[0].count`。例如恰好匹配一条记录：`$.rows[0].count EQ 1`，预期值类型选择数字。`$.rowCount` 表示查询返回的结果行数；`COUNT(*)` 在匹配 0、1、2 条时都返回一行，因此计数模式下使用 `$.rowCount EQ 1` 会产生误报。此配置现在会被拒绝；已有配置需要改为 `$.rows[0].count`，重新确认测试点并生成场景。普通字段查询仍可使用 `$.rowCount` 检查返回行数。

预期条件支持等于、存在且非 null、大于、大于等于。普通数值按数值比较。SQL/Redis 默认只批量读取一轮，发现差异立即报告；这同时适用于字段检查和完整返回体检查。旧计划只填写 `timeoutMillis` 时也不再隐式轮询，历史运行证据不改写。

仅对明确的异步同步目标配置 `retry={maxAttempts:3,intervalMillis:250,reason:"订单消息异步刷新缓存"}`，含首次最多读取 3 轮，间隔 250 毫秒，总等待受 `timeoutMillis`（1–30 秒）限制，匹配即停止。总轮数范围 2–100，间隔范围 100–5000 毫秒且小于总等待上限，异步原因必填。每轮重新批量读取并比较全部字段，不能跨轮累积通过项；只重读存储，不重复执行 HTTP。不同重试策略不合并查询。`retry` 缺省或 null 均为单轮。

Kafka 仍在窗口内等待新消息，不使用存储重试配置。每次连接/查询 I/O 另有 5 秒超时，整个运行仍受 JMeter 进程总超时和取消控制；已发出的 I/O 可能超出重试窗口，但不会因此开启下一轮。结果大小超过上限会报告无法确定，不截取部分数据当成成功。

SQL 由封闭的结构化查询规则生成，标识符校验并引用，值全部经 PreparedStatement 绑定；JDBC 连接设为只读事务且结束时回滚。建议为测试验证使用只读账号。暂不接受任意 SQL、JOIN、子查询、用户函数、DDL/DML，其他数据库及消息系统仍仅保存背景资产。

TLS 校验证书和主机；Kafka 支持无凭据、TLS、SASL/PLAIN + TLS、SCRAM-SHA-256/512 + TLS。证书使用驱动/JVM 的信任配置，本期没有上传私有 CA、客户端证书或 SSH 隧道界面。MySQL 普通连接不会开启不安全的 RSA 公钥自动获取；使用认证所需的 TLS/信任配置。Redis 暂支持单节点 DB 0–15，不支持 Cluster/Sentinel。

## 最低版本要求

下表为当前代码要求的匹配值；执行器按版本字符串检查，不是任意更高版本都兼容。版本依据为 [distribution manifest](https://github.com/yuan0818/Octopus/blob/main/octopus-jmeter-ext/build.gradle) 与 [VerificationRuntime](https://github.com/yuan0818/Octopus/blob/main/octopus-jmeter-ext/src/main/java/io/yuan/octopus/verification/VerificationRuntime.java)。

**每次运行都需要加载本扩展**，包括只有 HTTP 调用、没有数据验证的流程：扩展作为调用工具，请求预处理、响应后处理与执行证据采集都依赖它。场景服务在启动 JMeter 前检查 `lib/ext/octopus-jmeter-ext-1.jar` 的清单（manifest）：

| 清单属性 | 当前匹配值 | 对应能力 |
| --- | --- | --- |
| `Implementation-Version` | `1` | 数据验证运行时 `VerificationRuntime` |
| `Octopus-Evidence-Version` | `2` | 受限的请求、响应与检查点证据采集（`ExecutionEvidence`：先脱敏再截断、类型白名单、单次运行总量预算） |
| `Octopus-Verification-Version` | `8` | 使用 `verify.*` 时检查；SQL / Redis 默认单轮读取，异步同步显式配置有限重试 |
| `Octopus-Preparation-Version` | `1` | 请求预处理（仅流程使用 `request.prepare` 时检查） |

不满足时运行直接拒绝，并提示更新 distribution。检查方法：

```sh
unzip -p "$JMETER_HOME/lib/ext/octopus-jmeter-ext-1.jar" META-INF/MANIFEST.MF | grep Octopus-
```

升级场景服务时须同时重新执行下方的 distribution 安装；只更新服务、不更新 JMeter 扩展会导致所有运行被拒绝。证据采集上限由场景服务的 `scenario.testing.evidence.*` 配置，经 `-Joctopus.evidence.*` 传入 JMeter。

## 安装与编译

使用 Java 21、JMeter 5.6.3：

```sh
./gradlew :octopus-jmeter-ext:distribution
# 将 build/jmeter-extension 的内容复制到一个独立的 JMeter 5.6.3 安装目录：
cp -R octopus-jmeter-ext/build/jmeter-extension/lib/. "$JMETER_HOME/lib/"
```

扩展主 JAR 位于 `lib/ext/octopus-jmeter-ext-1.jar`，协议驱动位于 `lib`。JMeter 原有 SLF4J、commons-pool2 继续复用；不要向原 JMeter 目录混装不同版本的同名驱动。场景服务启动时设置 `JMETER_HOME` 指向该安装。能力注册表声明 `verify.sql`、`verify.redis`、`verify.kafka`；执行前检查扩展版本与依赖，编译不会建立连接。

JMX 使用 JMeter 原生 JSR223 Sampler 调用这个扩展，脚本是固定编译模板，模型文本通过 Base64 JSON 参数传递。协议连接、读查询、消息观察和断言发生在 JMeter 子进程，不是场景服务的独立协议执行器。

## 凭据与产物

项目背景里的凭据仍使用 AES-GCM 加密；只有执行服务在明确环境下解析所需连接并解密。JMeter 接收私有运行目录中的 `connections.json`（0600），通过 `-Joctopus.connectionsFile` 注入文件路径，结束、失败、超时和取消均删除；原有初始上下文文件同样删除。进程被操作系统强杀时无法保证 finally 执行，运维清理已停止运行目录时需一并清除遗留临时文件。

Flow、IR、JMX、能力锁、模型输入及结果报告不包含连接用户名/密码。协议异常只返回固定原因，Kafka 客户端日志关闭。SQL / Redis 的查询和返回结果经脱敏后进入专用执行证据，报告可查看完整观测及差异；详情见[数据验证与证据](../development/datastore-evaluation.md)。证据预算超限或无法取得完整观察时不能据此判断成功。

## 开发接口

- `POST /api/business-testing/verifications/suggest`：逻辑连接 source、参考 environment、description、变量名→类型、可选 model。返回 plan、可读 preview、questions、assumptions、实际 model。
- `POST /api/business-testing/verifications/preview`：plan + environment；校验结构和连接类型并返回预览，不查询数据。
- Review Agent 内部 `POST /api/business-flow/verification` 复用既有模型配置与适配器。
- 业务检查使用 `Assertion.kind=DATASTORE_VERIFY`，expected 保存 `VerificationPlan`。它仍属于 TestPoint，沿用已有确认、版本和 oracle 锁；旧 Flow 的 JSON 字段及 hash 不变。
- 执行 Profile 新增 `environment`；没有数据验证的旧场景仍可省略。

## 验证

单元测试覆盖封闭查询规则、参数绑定与注入反例、真实 H2 行查询、范围上限、Kafka 关联与历史消息、凭据继承及隔离、模型输入投影、IR 依赖与能力锁。

`DatastoreJmeterIntegrationTest` 通过真实 JMeter CLI 连接明确的临时本地 MySQL 23306、Redis 26379、Kafka 29092。只有 `OCTOPUS_VERIFY_FIXTURES=true` 时才执行，不能指向已有业务环境。测试通过 HTTP fixture 更新测试数据/发布消息，再读取验证；覆盖成功、业务不符、历史消息和错误凭据，并检查临时文件删除与产物无密码。

参考：[JMeter JSR223 Sampler](https://jmeter.apache.org/usermanual/component_reference.html#JSR223_Sampler)、[Kafka Consumer API](https://kafka.apache.org/40/javadoc/org/apache/kafka/clients/consumer/KafkaConsumer.html)、[Redis Jedis 连接](https://redis.io/docs/latest/develop/clients/jedis/connect/)。

## 源码存储规划与执行边界

Agent 在生成数据检查前执行 `ASSESS_STORAGE`，由源码识别各存储的职责和分支，再按环境连接读取 SQL DDL 并独立生成查询。每个依赖须关联同一次 API 调用中的具体检查；平台验证连接、表/缓存键及响应字段映射，拒绝遗漏或用缓存比较替代数据库比较。锁和限流应验证对应行为，不冒充完整响应来源。

规划清单和覆盖结果不是 JMeter 的运行结论。已支持的检查仍经 `verify.response` 等工具准备，由扩展负责读取、解析、类型转换与比较；尚未支持的存储保留 GAP。新用例冻结源码评估与逐调用决策，历史用例保持兼容。
