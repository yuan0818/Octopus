# 从源码到测试证据

Octopus 把一次测试任务组织成一组连续产物：仓库快照、分析结果、API 契约、测试设计、确认后的场景，以及执行报告。Agent 使用这些产物推进工作，使用者可以在专业控制台检查其中任何一个阶段。

本篇沿着 `GET /api/analysis/tasks/{taskId}` 的两项测试说明实现方式。这里介绍当前代码如何组织能力；具体环境是否完成部署、模型是否可用、测试是否已执行，需要分别验证。

## 系统如何分工

```mermaid
flowchart TB
    UI[Agent 工作台与专业控制台]
    UI --> S[scenario-runner<br/>任务协调、设计与场景]
    S --> C[code-intelligence<br/>分析、契约与影响查询]
    S --> R[review-agent<br/>模型调用、规划与诊断]
    C --> A[语言分析与固定源码<br/>JVM / Go · Git]
    C --> D[版本化事实与关系<br/>MySQL / Neo4j]
    S --> J[JMeter 与执行扩展]
    J --> T[被测服务]
```

前端提供任务入口与对象编辑；scenario-runner 协调会话、设计、确认、编译和运行；code-intelligence 提供源码分析和版本化查询；review-agent 提供模型配置及调用。Git 与源码还原服务负责指定提交的源码读取，语言分析器负责语义提取，JMeter 发出实际业务请求。

MySQL 保存任务、配置、会话和运行等记录，Neo4j 保存实现及业务关系、契约事实。完整模块目录和端口见[模块与代码入口](../modules/index.md)。

## 1. 固定源码，建立分析上下文

分析从仓库快照和模块发现开始。系统识别可分析单元，再通过语言 Adapter 执行解析、关系构建和存储。共同接口是 [ProjectAnalyzer](https://github.com/yuan0818/Octopus/blob/main/code-intelligence/src/main/java/io/yuan/octopus/analyzer/ProjectAnalyzer.java)，语言实现通过 `supports()` 与优先级参与分发。

JVM 使用 JavaParser 与 IntelliJ PSI，Go 使用类型分析服务。分析结果让后续任务能够按版本查询 API 入口、类、方法和调用关系；进一步理解某段逻辑时，仍可读取同一提交的原始文件和行范围。

本例首先需要在 Octopus 仓库的 `code-intelligence` 模块找到任务查询入口。若入口没有解析出来、相关模块未纳入分析或分析器发生降级，应先检查任务步骤和缺口。静态图谱里的候选调用关系不能直接解释为已经执行过的路径。

## 2. 从入口和相关实现建立契约

HTTP 方法、路径和参数从入口声明开始；响应语义还需要关联返回类型、服务实现和异常处理。对于本例，三个位置共同解释了两个响应分支：

| 位置 | 可核对的行为 |
| --- | --- |
| [AnalysisController](https://github.com/yuan0818/Octopus/blob/main/code-intelligence/src/main/java/io/yuan/octopus/controller/AnalysisController.java) | `GET /api/analysis/tasks/{taskId}` 接受 `Long taskId`，成功时封装任务详情 |
| [AnalysisTaskService](https://github.com/yuan0818/Octopus/blob/main/code-intelligence/src/main/java/io/yuan/octopus/service/AnalysisTaskService.java) | 按 ID 查询，记录不存在时抛出 `ResourceNotFoundException` |
| [GlobalExceptionHandler](https://github.com/yuan0818/Octopus/blob/main/code-intelligence/src/main/java/io/yuan/octopus/exception/GlobalExceptionHandler.java) | 将该异常映射为 HTTP 404 和 `Result.error(404, ...)` |

[Result](https://github.com/yuan0818/Octopus/blob/main/octopus-infra/infra-common/src/main/java/io/yuan/octopus/infra/common/Result.java) 进一步定义成功与失败包装：成功响应的 `success` 为 `true`；错误响应的 `success` 为 `false`、`data` 为 `null`。

[ApiDocumentationService](https://github.com/yuan0818/Octopus/blob/main/octopus-scenario-runner/src/main/java/io/yuan/octopus/scenario/testing/ApiDocumentationService.java) 将契约、源码来源和缺口组织成文档，快照由内容摘要标识。文档生成和用例生成使用同一套固定契约；跨模块探索补充有来源和适用条件的规则，不覆盖字面契约。

全局异常处理器可能声明多种状态码。只有与当前入口可达行为有关的分支，才可以作为本接口预期的依据；不能机械地给每个 API 加上所有异常响应。

## 3. 把目标转成独立测试设计

使用者在工作台选择仓库、版本、环境和模型，再提出目标。工作台的 [AgentWorkspaceService](https://github.com/yuan0818/Octopus/blob/main/octopus-scenario-runner/src/main/java/io/yuan/octopus/scenario/testing/AgentWorkspaceService.java) 管理会话和任务推进，专业任务使用对应的工具与状态机完成工作。

生成用例时先检查 API 文档和契约，缺失或过期时补齐，再读取相关实现、设计输入和预期。对于本例，正常任务与不存在任务形成两项独立用例，每项只发出一次 GET 请求，避免把互相独立的条件混入一个流程。

[DesignedCaseCompiler](https://github.com/yuan0818/Octopus/blob/main/octopus-scenario-runner/src/main/java/io/yuan/octopus/scenario/testing/DesignedCaseCompiler.java) 将结构化设计转成流程候选：检查接口引用、输入端口、变量类型、响应分支和断言，再保存对应的设计与来源。正常用例的 `taskId` 可以绑定环境变量 `analysisTaskId`，响应中的 `data.id` 与同一个变量比较；异常用例使用经核实不存在的 ID。

这一阶段形成草稿和静态检查结果。环境缺失、契约无法解析、预期没有依据等问题会影响候选是否可执行，应在进入确认前处理。

## 4. 确认产物并编译为执行计划

三个常见对象的作用不同：

| 对象 | 保存的内容 | 何时使用 |
| --- | --- | --- |
| Flow（业务流程）与 Test Point（测试点） | 调用顺序、输入输出关系、断言及来源 | 审阅和编辑测试设计 |
| Test IR（测试中间表示） | 固定场景的操作、绑定、检查和执行约束 | 校验并生成执行计划 |
| JMX | JMeter 可以运行的测试计划 | 发出请求并收集证据 |

使用者采用候选并保存后，还要确认流程版本。编译过程校验契约、类型、绑定及能力是否匹配，由 [JmxCompiler](https://github.com/yuan0818/Octopus/blob/main/octopus-scenario-runner/src/main/java/io/yuan/octopus/scenario/testing/JmxCompiler.java) 生成 JMeter 计划。编辑草稿不会把新内容悄悄混入已经确认的旧场景。

本例的编译产物应保留两类语义：HTTP 状态必须符合预期，以及 JSON 字段必须符合业务约定。仅保留 HTTP 检查会丢失“返回了正确任务”的验证。

## 5. 在选定环境执行并保存证据

```mermaid
sequenceDiagram
    participant U as 使用者
    participant W as 工作台与场景服务
    participant J as JMeter
    participant T as 被测 code-intelligence
    U->>W: 确认场景、环境和执行范围
    W->>W: 校验版本、变量与能力
    W->>J: 提交固定执行计划
    J->>T: GET /api/analysis/tasks/{taskId}
    T-->>J: 状态码与响应体
    J->>J: 检查状态与业务字段
    J-->>W: 实际请求、响应与断言结果
    W-->>U: 原始运行记录与观察摘要
```

[JmeterProcessExecutor](https://github.com/yuan0818/Octopus/blob/main/octopus-scenario-runner/src/main/java/io/yuan/octopus/scenario/testing/JmeterProcessExecutor.java) 管理实际执行。请求和响应、检查点预期与实际值、执行错误等进入运行记录，证据按配置脱敏和限制体积。业务用例还可使用数据检查、授权轮询及清理能力，详细支持范围见[业务测试与 IR](../reference/business-testing.md)。

任务查询的异常用例收到 404 后，仍要按已确认的断言检查 `code`、`success` 和 `data`。连接超时则缺少有效响应证据，不能用它证明“任务不存在”这个分支正确。

## 6. 从报告回到下一步行动

报告负责回答实际执行了什么、哪些断言成立、哪些失败，以及还缺什么证据。Observer 根据真实运行形成观察摘要，诊断任务进一步解释可能的原因；两者不能把没有发生的执行补写成成功，也不能通过改变预期覆盖原始失败。

例如，正常用例得到 404，可能是运行变量引用了另一个环境的任务 ID；若返回 200 但 `data.id` 不同，则需要检查请求绑定和服务返回。两种情况应保留不同的证据和调查路径。

当前工作台采用有界顺序委派，并保存检查点与稳定子任务标识。恢复时先读取原产物和运行状态，避免把一次读取失败变成新的业务执行。详细机制见[Agent、版本与执行证据](../architecture/agent-and-evidence.md)。

下一篇[用 Octopus 完成一次接口测试](walkthrough.md)把这条链路变成可以照着操作的步骤。示例设计也可以与仓库的 [task-branches 评测样例](https://github.com/yuan0818/Octopus/blob/main/evals/agent/golden/task-branches.json)对照；样例定义本身不代表你的环境已通过测试。
