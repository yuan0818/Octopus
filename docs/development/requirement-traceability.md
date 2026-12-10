# 需求条款到执行结果

需求是独立的业务预期来源。源码决定可调用的接口、参数、实现依赖和数据映射；需求与实现冲突时，生成器保留需求预期并记录冲突。没有关联需求仍可生成、确认和执行测试，报告明确显示“需求覆盖未知”。

## 使用

在 API 目录打开固定代码版本的接口详情，进入“关联需求”：

1. 新增手动需求，或从已配置的需求源导入；保留原文、来源链接和独立验收条款。
2. 选择需要关联的条款。一个需求可关联多个 API，一个 API 可关联多个需求。Agent 可推荐 API 与条款的匹配，采用建议后才生效。
3. 在 Agent 工作台生成用例。服务端自动读取确认的关联，模型将条款绑定到具体调用与断言。草稿中可以检查需求预期、实现差异和未覆盖条款。
4. 采用、确认并执行。报告按实际断言证据汇总每条需求，可定位调用、预期值、实际值和原始需求版本。
5. 修订需求生成新版本；关联用例会标记待复核。既有用例和报告保留当时的需求、API 和断言，不自动改写成新的业务预期。

## 版本与证据

- 需求原文与条款按不可变版本保存，加密存储。更新使用 `expectedRevision` 防止覆盖他人的修订。
- 关联固定仓库、分支、提交和 API 契约版本，不自动扩散到其他版本。换版本后需要重新建立或采用关联。
- 用例保存服务端固定的条款快照，模型不能伪造条款或引用未加载的需求；保存确认时再次校验历史来源与 API 关联。
- `requirementChecks` 绑定 `clauseRef -> callId -> checkIds`，HTTP 状态断言使用保留编号 `status`。生成的断言 `expectationSources` 记录 `REQUIREMENT`。
- 结果由相同调用、相同检查编号的实际证据决定。缺断言为 `NOT_COVERED`，未运行为 `NOT_RUN`，证据不充分为 `INCONCLUSIVE`，不能用整个用例 PASS 代替需求验证。
- `reportJson.requirements` 与 `requirements.json` 保存需求追溯结果；场景固定的 flowId/revision/hash 锁定完整用例意图。旧用例兼容，未关联时为 `NOT_LINKED`。

这些关联证明“哪些断言验证了哪些条款”，不能自动证明自然语言需求已经被完整、正确理解。含多个条件的条款应合理拆分，并审阅生成的断言与覆盖边界。

## 接口与升级

前缀为 `/api/business-testing/requirements`：

| 接口 | 用途 |
| --- | --- |
| `GET ?repositoryKey=...` | 项目需求列表 |
| `GET /{id}?revision=...` | 当前或历史版本 |
| `POST /` | 创建或修订需求及 API 关联 |
| `POST /{id}/recommend` | 真实模型推荐条款关联，不自动保存 |
| `GET /{id}/impact` | 引用该需求的用例及待复核状态 |

新部署使用 `business-testing.sql`；已有数据库执行 `octopus-scenario-runner/src/main/resources/db/migrations/20261209_requirement_trace.sql`。需要已有的上下文加密配置。

## 平台评测

`python3 evals/requirements/run_platform.py --out out/requirements-evaluation`

完成后可用 `python3 evals/requirements/audit_platform.py out/requirements-evaluation` 独立核对冻结的生成与执行证据。若前三次运行已完成、后续模型工作中断，`--resume-after-baseline` 从已有会话和源码检查点继续，不改写断言。

脚本要求本地 Octopus、真实模型和隔离的 `datastore-validation` 环境可用，固定源码仓库也必须可读。每轮新建 Agent 会话，自动关联条款、生成用例、采用草稿、确认并执行 JMeter；不修改模型生成的查询或断言。覆盖正常返回、接口与缓存同时出错、需求版本变更、明确的实现冲突及无需求关联。缺陷仅注入评测代理，业务数据库保持不变；结束恢复代理并停用本轮需求，结果文件只写入忽略的 `out/`。
