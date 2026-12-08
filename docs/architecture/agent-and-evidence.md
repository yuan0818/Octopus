# Agent、版本与执行证据

平台由确定性的分析、存储、编译和执行服务提供基础能力，模型负责规划、归纳与建议。统一工作台的协调逻辑位于 scenario-runner；模型调用与模型配置复用 review-agent。

## 任务如何推进

```mermaid
sequenceDiagram
    participant U as 使用者
    participant W as Agent 工作台
    participant S as scenario-runner
    participant M as review-agent
    participant C as code-intelligence
    participant J as JMeter
    U->>W: 目标、仓库、版本和环境
    W->>S: 保存消息与任务上下文
    S->>M: 请求有界计划和设计
    S->>C: 读取契约、源码与版本证据
    S-->>W: 草稿、检查结果与缺口
    U->>W: 审阅并确认固定版本
    U->>W: 确认本次执行范围和环境
    W->>S: 提交运行
    S->>J: 固定 IR / JMX 和运行配置
    J-->>S: 实际采样、断言与证据
    S-->>W: 报告与执行结论
```

消息、任务、子任务标识及检查点持久化后可恢复查看。当前协调器使用有界顺序委派，专业任务内部有各自的状态机与预算；它不是任意并行 DAG 或无限自动重规划循环。

## 哪些对象需要固定版本

| 对象 | 版本与来源 | 修改后的处理 |
| --- | --- | --- |
| 源码与实现图 | 仓库、模块、分支、完整 commit | 新提交重新分析，不混用另一版本图谱 |
| API 契约 | 源码位置、解析规则修订、不可变内容摘要 | 新版本形成新快照，保留未解析项 |
| Business Flow | flowId、revision、内容 hash | 修改形成草稿修订，需要重新确认 |
| Test Point / Oracle | 具体输入、断言和业务预期 | 不能通过观察运行结果自动改写预期 |
| 可执行场景 | 固定 Flow、契约、IR 与能力锁 | 编译及执行都检查匹配关系 |
| 运行记录 | 场景、执行环境快照、采样及证据 | 新执行产生新记录，不回填旧运行缺失的证据 |

文档生成和用例生成共享契约事实。模型的跨模块归纳保留来源与适用条件，不能覆盖声明契约；找到引用编号也不等于已经证明语义正确。

## 三种持久化内容

- **历史**保存发过的消息、任务及产物，用来回看发生了什么。
- **检查点**保存任务推进位置与稳定子任务 ID，用来恢复工作并避免重复提交。
- **已采用知识**保存有来源和适用范围的背景或记忆；候选不会自动成为可信事实。

会话、检查点及连接凭据使用已有加密机制。保持各相关服务的 `OCTOPUS_ENCRYPTION_KEY` 一致且稳定；更换密钥不是一次普通配置更新。当前为共享工作区，尚无完整的用户登录、租户及对象级权限系统。

## 判定与诊断

Validator 检查草稿与静态规则；Observer 检查真实运行证据；Reviewer 类任务提供审查与诊断。静态检查通过、HTTP 200 或进程退出码 0 都不能单独证明业务成功。

实际报告区分业务预期不符与证据不足。连接失败、超时或观察不完整不能作为已检出业务缺陷；AI 诊断保留原结论，并标明假设及后续验证方式。

## 代码与进一步阅读

- [AgentWorkspaceService](https://github.com/yuan0818/Octopus/blob/main/octopus-scenario-runner/src/main/java/io/yuan/octopus/scenario/testing/AgentWorkspaceService.java)：会话推进与恢复。
- [内置任务资源](https://github.com/yuan0818/Octopus/tree/main/octopus-infra/infra-common/src/main/resources/agent-skills)：随代码发布的任务正文和示例。
- [业务测试与 IR](../reference/business-testing.md)：数据图、上下文和执行判定。
- [模型上下文窗口](../reference/model-context.md)：输入预算与输出预留。
- [Agent 架构演进](../decisions/agent-evolution.md)：历史方案和阶段记录。
