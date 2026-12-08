# YAML DSL 使用

YAML DSL 用来声明业务 API 测试，通过既有契约、语义校验和确定性转换生成 Flow / Test IR，再编译为 JMX。当前实现范围见[业务测试与 IR](business-testing.md)；历史需求规格包含后续设想，不能直接当作全部已实现能力。

## 推荐使用流程

1. 在接口目录导入或生成固定版本的契约，确认 operation 与 revision。
2. 从用例库的「更多工具」进入 DSL 工作台，选择项目及可用接口。
3. 编辑声明、输入绑定、依赖和预期，先执行解析 / 校验，处理未解析字段与能力缺口。
4. 转换后检查 Flow 的步骤顺序、Context 生产者和 Oracle，保存并确认具体修订。
5. 配置环境，生成场景并编译；确认执行后在报告中检查真实请求与断言。

需要参考输入时使用仓库中的[业务测试示例](https://github.com/yuan0818/Octopus/tree/main/octopus-scenario-runner/examples/business-testing)，字段约束见[DSL Schema](https://github.com/yuan0818/Octopus/blob/main/octopus-scenario-runner/src/main/resources/testing/dsl-schema.json)。示例里的 API 引用需要替换为当前目录中的真实版本。

## 能力边界

- 输入、输出、预期和依赖必须能被当前编译器解释；不支持的能力明确拒绝。
- 普通执行按稳定拓扑顺序串行进行。任意脚本、通用条件分支或并发不是当前 DSL 的默认能力。
- 异步结果需要已授权的轮询和明确终态断言；提交接口成功不能代替后台完成。
- 函数扩展走已注册的 [SDK](jmeter-sdk.md)；请求签名使用[请求预处理](request-preparation.md)。编译转换本身不调用被测服务。

## 参考来源

- [DslController](https://github.com/yuan0818/Octopus/blob/main/octopus-scenario-runner/src/main/java/io/yuan/octopus/scenario/dsl/DslController.java)
- [DSL 需求规格（历史设计）](../decisions/dsl-requirements.md)
- [DSL 实施计划（历史记录）](../decisions/dsl-implementation.md)
