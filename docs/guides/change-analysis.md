# 变更分析与精准测试

变更分析需要两个明确的代码版本。先在 `/repos` 同步仓库，再在 `/analysis` 完成基线和目标提交的分析；参与传播的模块应属于同一仓库分支，并纳入本次范围。

## 查看变更及调用关系

1. 在 `/query/callgraph` 选择项目、分支和提交，查看入口及上下游关系。
2. 在 `/change-summary` 选择入口和两个版本，阅读修改要点、测试要点及源码依据。
3. 需要需求语义审查时，从 Agent 发起 `@代码审查`，在 `/review` 检查结果、证据和覆盖缺口。

接口分派的静态候选不等于真实运行路径。删除的方法可能需要从基线图回溯；仅查看目标版本会遗漏这类影响。分析降级、缺图或未映射文件时，应保留范围不完整的提示。

## 发起精准测试

在 Agent 选择 `@精准测试`，提供仓库、模块、基线提交、目标提交和测试环境。当前工作流依次分析影响、生成 API 文档、评估已有测试覆盖、补齐缺口、执行回归并观察结果。

| 阶段 | 需要检查的内容 |
| --- | --- |
| 影响分析 | 两版本是否完成索引，模块是否完整，哪些变更无法映射 |
| 覆盖评估 | 是否检查了具体响应属性和行为，而不仅是关联到同一个 API |
| 补齐缺口 | 新候选的输入、依赖、预期及源码依据；待审阅草稿需要确认 |
| 执行确认 | 固定的 Flow 修订、内容哈希、场景清单、环境以及实际部署版本 |
| 结果检查 | 单项运行证据、范围缺口、未执行项和总体结论 |

执行阶段复用已确认清单，不重新分析并替换用例。静态覆盖不代表运行触达；没有采集代码覆盖率时不能将结果解释为行覆盖率。目标提交是否已部署仍需在执行前核对。

## 从 CI / Gerrit 发起

平台保留 `POST /api/change-review/{taskId}/regression` 入口，适合在测试环境部署完成后由 CI 调用。code-intelligence 与 scenario-runner 使用同一个 `OCTOPUS_REGRESSION_CALLBACK_TOKEN` 校验回调；具体请求、范围及回写语义见[业务测试参考](../reference/business-testing.md)。

不要把请求成功提交当作回归通过。查询批次最终状态，并保留 FAIL 与 INCONCLUSIVE 的原始原因。

## 实现入口

- [变更审查与回归接口](https://github.com/yuan0818/Octopus/tree/main/code-intelligence/src/main/java/io/yuan/octopus/changereview/controller)
- [业务影响查询](https://github.com/yuan0818/Octopus/blob/main/code-intelligence/src/main/java/io/yuan/octopus/controller/BusinessTestImpactController.java)
- [批量回归接口](https://github.com/yuan0818/Octopus/blob/main/octopus-scenario-runner/src/main/java/io/yuan/octopus/scenario/testing/RegressionBatchController.java)
