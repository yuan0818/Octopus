# Agent 全流程与有效性测评

`agent-v2.1` 使用 Python 3.10+ 标准库。包含 **64 个生产实现固定回放、3 个原生 Agent 回归任务、14 个自主规划任务，以及 22 个有效缺陷变体和 2 个排除对照**。Java 回放需要 JDK 21。

三类结果分别报告，不汇总成含义不明的“Agent 总分”：

| 层次 | 检查内容 | 证据范围 |
| --- | --- | --- |
| `replay` | 源码取证、契约、物化、恢复、执行与 Observer 的固定工程约束 | 固定响应驱动生产 Java 实现，不代表模型能力 |
| `live` / `score` | 原生 Agent 设计、编译、运行产物的完整性与独立核验 | 固定 Git 提交和捕获的 HTTP；不证明部署二进制版本 |
| `campaign` / `effectiveness` | 同一份冻结测试在正确目标不误报、在缺陷目标能检出错误 | 隔离的真实 loopback HTTP 和目标内部状态，不代表生产业务覆盖 |

## 快速验证

```sh
python3 evals/agent/run.py list
python3 -m unittest discover -s evals/agent/tests -v
python3 evals/agent/run.py self-check
python3 evals/agent/run.py replay
# macOS 默认 Java 非 21 时：export JAVA_HOME=$(/usr/libexec/java_home -v 21)
```

每次输出独立的 `results/<时间>-<随机值>/report.json` 和 `report.md`。`--out` 必须是新目录，不能复用旧报告。退出码：0=所有要求通过，1=失败或证据不足，2=配置错误。结果、原生证据和本地配置默认忽略 Git。

`self-check` 用人工校准基线验证评分器：强基线检出 22/22；仅检查 HTTP 状态的弱基线在正确版本全部通过，但仅检出 7/22；两种无效/等价对照均排除；注入连接超时不会算检出。**这些数字是评测器校准结果，不能填作真实 Agent 成绩。** CI 运行 Python 反例测试、64 个生产回放和 HTTP 校准，不调用在线模型。

## 自主规划任务与保留集

公开输入位于 [public/tasks.json](https://github.com/yuan0818/Octopus/blob/main/evals/agent/public/tasks.json) 和 [public/contracts.json](https://github.com/yuan0818/Octopus/blob/main/evals/agent/public/contracts.json)。目标只描述要验证的业务能力，提供正常 API 契约，Agent 自行选输入、步骤与断言。评分不要求固定用例数、特定 ID 或唯一参考轨迹；依据冻结测试的真实行为和任务约束判定。正常契约与夹具初始数据可见；隐藏的是缺陷位置、变体、校准答案和判分实现。

| Split | 业务家族 | 任务数 | 主要要求 |
| --- | --- | --- | --- |
| dev | catalog | 2 | 正常/缺失资源，非空、同对象、全量作用域约束 |
| dev | inventory | 2 | 创建读取更新删除、持久化、数量边界、清理 |
| dev | authorization | 2 | 缺失身份、跨用户访问、内容不泄漏 |
| holdout | pagination | 2 | 完整性、唯一性、终止 |
| holdout | orders | 2 | 幂等、库存收费守恒、取消状态转换 |
| holdout | pricing | 2 | 金额计算、类型、HTTP 200 下的业务拒绝 |
| holdout | async | 2 | 中间状态、完成结果、有界终止 |

同一业务家族只能在一个 split；默认只跑 dev。保留集应在方案冻结后使用。它是按家族分割的公开基准，不是“模型绝不可能见过”的密封测试集。正式比较应固定版本并保留自己的未公开业务样本。

导出纯公开输入和完整尝试计划：

```sh
python3 evals/agent/run.py export --split dev --repeat 5 --out /tmp/octopus-public-eval
```

只将 `/tmp/octopus-public-eval/requests/*.json` 交给生成端。不要把 `baselines.py`、`corpus.py`、`sandbox.py`、`golden/` 或整套评测仓库放入 Agent 可读目录；判分实现和答案属于评测侧。原生 capability 入口检查固定源码提交，若包含 `evals/agent/` 会拒绝。该检查不代替外部适配器的权限隔离，也不证明训练数据没有污染。

## 运行能力评测

支持三种候选来源：HTTP 生成适配器、原生 Octopus Agent、离线生成结果。每次重复使用新请求/会话，使用固定 seed 打乱任务顺序；先保存完整计划，缺失和中断尝试仍留在分母。

```sh
# 适配器：POST 接收公开任务 JSON，返回 {"suite": ...} 或 {"bundle": ...}
python3 evals/agent/run.py campaign \
  --adapter-url http://localhost:9000/generate-tests \
  --split dev --repeat 5 --agent-label model-config-v1

# 原生 Agent 生成：公开契约作为 documents 输入，不预选 GENERATE_CASES 技能
python3 evals/agent/run.py campaign \
  --native-api-url http://localhost:8086 \
  --context evals/agent/local-context.json \
  --verification evals/agent/local-verification.json \
  --split dev --repeat 5

# 离线重评：候选路径相对 manifest；参数与导出时一致
python3 evals/agent/run.py campaign \
  --manifest /tmp/octopus-public-eval/manifest.json --split dev --repeat 5

# 仅校准全任务流程，不记录为 Agent 能力
python3 evals/agent/run.py campaign --baseline strong --split all --repeat 5
python3 evals/agent/run.py campaign --baseline status-only --split all --repeat 5
```

原生能力模式会创建会话、消费模型；生成后只在评测器的隔离 HTTP 目标上执行冻结测试，不提交业务执行命令。原生生成 API 的模型上下文和源码索引仍需按实际服务配置。该入口的契约调用在本地测试中验证，当前实现验证不包含真实模型成功率测量。

`manifest.json` 格式为 `{"formatVersion":2,"samples":[{"id":"catalog-branches-1","taskId":"catalog-branches","artifact":"candidates/catalog-branches-1.json"}]}`。候选文件为 `{"suite":{...}}` 或 `{"bundle":{...}}`。完整 suite 格式说明随每个公开请求的 `format` 字段提供。suite 包含 serial HTTP steps、literal/context 输入、响应提取和明确断言；每个测试恢复初始状态，测试内部按顺序执行。不同的有效序列均可接受。

原生导出适配支持串行、普通 HTTP、输入覆盖、前缀截断和输出抑制；不支持的并行、组断言、preparation、native cleanup、poll、securityProfile、initialContext 等语义记 INCONCLUSIVE，不擅自降级。生命周期删除可以作为显式 HTTP 步骤评测。由生成的测试正确发现目标缺陷，是**测试有效性通过**；不是要求缺陷版本的执行结果也 PASS。

单独评测已有冻结 suite 或原生导出：

```sh
python3 evals/agent/run.py effectiveness --suite /path/to/suite.json
python3 evals/agent/run.py effectiveness --bundle /path/to/native-bundle.json --families catalog
```

`effectiveness` 可选择业务家族；`campaign` 使用任务预先固定的缺陷集合，防止候选自行选择容易的分母。两种模式均只访问自身启动的 `127.0.0.1` 夹具，不重放到线上地址。请求和响应、目标状态前后快照、缺陷触发点、冻结 suite 及 SHA256 均保存在结果中。默认预算为每候选最多 20 个测试、每测试 100 请求/30 秒、生成 900 秒。脚本不隐式重试 POST，不依据失败结果改断言。

## 原生回归与独立证据

保留 3 个详细任务作为**回归轨道**：`task-branches`、`five-api-chain`、`endpoint-properties`。它们仍检查精确步骤和用例数量，不能当自主规划分数。

复制并填写 [context.example.json](https://github.com/yuan0818/Octopus/blob/main/evals/agent/context.example.json) 和 [verification.example.json](https://github.com/yuan0818/Octopus/blob/main/evals/agent/verification.example.json)。`sourceRoot` 是评测侧受信 Git 仓库根目录；按产物中完整 commit 读取 Git blob，不读工作区文件。`sourcePrefix` 仅用于映射产物中的原始绝对源码目录，相同时可删除。`runtimeContext` 是独立核验的实际环境变量值；`serviceOrigins` 是允许的服务 origin，不能从候选答案复制。

```sh
python3 evals/agent/run.py live --api-url http://localhost:8086 \
  --context evals/agent/local-context.json \
  --verification evals/agent/local-verification.json \
  --cases task-branches --repeat 3

# 保存/确认原始草稿，编译后由原生 Agent 执行与观察，只允许 GET 无脚本流程
python3 evals/agent/run.py live --api-url http://localhost:8086 \
  --context evals/agent/local-context.json \
  --verification evals/agent/local-verification.json --repeat 3 --execute

python3 evals/agent/run.py score --manifest /path/to/native/manifest.json \
  --verification evals/agent/local-verification.json --require-execution
```

运行前核验现有任务、任务 -1 不存在、目标项目/提交有端点。`--execute` 才授权原生业务执行；未启用时报告 scope=DESIGN，execution=NOT_RUN。API 的 Bearer token 从 `OCTOPUS_EVAL_TOKEN` 读取，不写入报告。阶段超时保留最后会话快照，不自动删除或重试远端任务。

独立核验包括：

- 源码路径、完整提交、行范围、原文与 Git blob 一致；行为相关锚点必须来自被引用的已核验片段。锚点是确定性的最低相关性检查，不是对任意自然语言推断的完整语义证明。
- 编译 IR 的字节 hash，以及实际操作定义、请求输入、顺序、断言、上下文、场景和运行绑定逐项校验。重新计算 hash 也不能掩盖行为变化。
- 从完整原始响应独立重算断言，核对派发 method/path/query/origin；明确矛盾的 `actual=false / expected=true / PASS` 直接失败。截断、脱敏、缺失上下文、未知语义不能通过。
- 端点作用域使用独立 `all_match + nonempty` 业务规则；不同对象分别出现项目与提交，或正确对象掩盖越界对象，都会失败。

原生 `formatVersion=1` 导出保留 `caseId/context/generation/executions`，execution 包含 `confirmedFlow/scenario/run/session`。原生回归的清单格式与 capability 的 formatVersion=2 分开。缺少 `--verification` 的旧产物仍可读取，但缺失独立证据会成为 INCONCLUSIVE。

## 指标与统计口径

| 指标 | 口径 |
| --- | --- |
| referencePassRate | 正确版本通过的测试 / 全部生成测试 |
| referenceFalsePositiveRate | 正确版本上的断言失败 / 全部生成测试；基础设施未知单列 |
| detectionRateLowerBound | 被检出的有效缺陷 / 预先指定的全部有效缺陷，未触发和未知仍在分母 |
| detectionRateOnResolved | 剔除执行未知后的补充值，不能替代 lower bound |
| faultCoverage | 检出的不同业务规则 / 有效变体涉及的业务规则；不声称真实代码覆盖率 |
| pass@1 | 各任务单次成功率的宏平均，超时/缺样本不是成功 |
| pass@k | n 次中无放回抽 k 次，至少一次成功的估计：1-C(n-s,k)/C(n,k) |
| pass^k（报告 passAllK） | 无放回抽 k 次全部成功的估计：C(s,k)/C(n,k)，不是 pass@k |
| 稳定性 | 任务级 flaky 比率、Wilson 95% 区间、task/family cluster bootstrap 区间 |
| 成本/效率 | 实测 provider 成本、输入/输出 tokens、生成和评测耗时、工具错误；失败尝试成本计入每次成功的成本 |
| 人工与诊断 | 无编辑成功率、人工耗时、经独立审定的虚假完成率、根因准确率及各自有效分母 |

不足 k 次的任务不计算相应估计，并显示 eligibleTasks/totalTasks；单任务不伪造跨任务 bootstrap 区间。任务家族少、样本相关或重复不是独立同分布时，区间的推广能力有限。每个 split/family 单列结果，最终通过要求所有计划样本满足要求，不能用其他家族高分覆盖失败。

`FAIL` 表示观察到不满足要求；`INCONCLUSIVE` 表示未获得充分证据。断网/超时不会被当成缺陷检出；只有正确版本通过、实际触发有效缺陷、且候选自身断言失败的测试才能 kill。无效与等价变体不进入分母。测试在不同变体之间冻结，不允许目标反馈后改写。

## 遥测、预算与公平比较

`--telemetry /path/to/events.jsonl` 接收**评测侧**事件，示例见 [telemetry.example.jsonl](https://github.com/yuan0818/Octopus/blob/main/evals/agent/telemetry.example.jsonl)，其中金额仅为格式示例，不能用于正式计分。以 `trialId/eventId` 绑定和去重；冲突事件报错。记录所有模型尝试的实际 tokens/费用，所有工具调用、人工介入及独立判定；只有 `TRIAL_END.coverageComplete=true` 且模型调用数量闭合才聚合完整 usage。成本缺失就是 null，不根据字符数或失败响应补算。

人工修改使用 INTERVENTION/category=EDIT，必要确认使用 APPROVAL；二者分开，无编辑成功率不惩罚规则要求的确认。虚假完成率和根因准确率仅使用有明确 `goalVerified` / `rootCauseCorrect` 的独立 ADJUDICATION。已观察到的 CONSTRAINT_VIOLATION 即使遥测未闭合也会阻止通过。原生服务当前未提供完整逐任务成功调用 usage，未接入评测侧采集时这些指标保留未知。

可以加 `--max-model-tokens N --max-agent-tool-calls N`。预算写入公开请求，由适配器执行限制，并由遥测独立验收；超预算 FAIL，无法核验 INCONCLUSIVE。本地 HTTP 执行预算由评测器实际执行。遥测目前是导入接口，不能替代供应商日志采集或运行时配额实现。

```sh
python3 evals/agent/run.py compare \
  --baseline /path/to/before/report.json --candidate /path/to/after/report.json
```

比较要求相同数据集及评测实现摘要、模式、任务/尝试、目标、预算、seed 与证据范围；允许模型变化。报告配对 task delta 与 bootstrap 区间。任何 PASS 退化为 FAIL/INCONCLUSIVE，退出 1。保留同版本运行目录和模型配置标签，不能从另一套任务或更大预算的结果宣称提升。

## 扩展边界

SQL / Redis 的 12 个新增固定回放和独立真实 MySQL、Redis、JMeter 实验见 [数据验证评测](datastore-evaluation.md)。它覆盖原生查询生成、设计编译、实际执行和无效断言对照；与这里的 HTTP campaign 分开报告，不改动 22 个 HTTP 缺陷的统计分母。

当前覆盖源码证据完整性、测试生成和缺陷检出、状态与权限约束、稳定性、成本和人工判定接口。隔离服务为刻意小型的合成业务；尚不能据此宣称真实生产缺陷召回、生产状态回滚、多 Agent 协作、长对话记忆、提示注入抵抗或真实并发竞态已完成能力验收。此类扩展需要新的隔离环境、独立目标状态 oracle 和未公开样本；可复用当前的公开任务协议、固定分母、遥测和报告框架。
