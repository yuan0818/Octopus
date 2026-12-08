# 模块与代码入口

| 模块 | 职责 | 端口 |
| --- | --- | --- |
| [code-intelligence](https://github.com/yuan0818/Octopus/tree/main/code-intelligence) | 分析编排、语言分发、版本化图谱、契约/源码查询与影响分析 | 8080 |
| [jvm-project-analyzer](https://github.com/yuan0818/Octopus/tree/main/jvm-project-analyzer) | IntelliJ PSI 插件，Java/Kotlin 语义与 Spring 框架关系提取 | 8377 |
| [go-project-analyzer](https://github.com/yuan0818/Octopus/tree/main/go-project-analyzer) | `go/packages` + `go/types`，调用关系、接口实现与路由识别 | 8378 |
| [octopus-git](https://github.com/yuan0818/Octopus/tree/main/octopus-git) | Git 仓库操作 | 8081 |
| [octopus-code-reconstruct](https://github.com/yuan0818/Octopus/tree/main/octopus-code-reconstruct) | 按提交读取 Git tree/blob、源码切片与检索 | 8082 |
| [octopus-review-agent](https://github.com/yuan0818/Octopus/tree/main/octopus-review-agent) | 模型管理与调用、代码审查、变更总结、业务规划及需求源集成 | 8083 |
| [octopus-code-base](https://github.com/yuan0818/Octopus/tree/main/octopus-code-base) | 仓库配置与同步 | 8084 |
| [octopus-analysis-scheduler](https://github.com/yuan0818/Octopus/tree/main/octopus-analysis-scheduler) | 定时/批量分析调度 | 8085 |
| [octopus-scenario-runner](https://github.com/yuan0818/Octopus/tree/main/octopus-scenario-runner) | Agent 协调、背景编排、API 文档、用例库、Test IR/JMX、报告与回归 | 8086 |
| [octopus-jmeter-ext](https://github.com/yuan0818/Octopus/tree/main/octopus-jmeter-ext) / [octopus-jmeter-sdk](https://github.com/yuan0818/Octopus/tree/main/octopus-jmeter-sdk) | JMeter 执行扩展与自定义函数 SDK | — |
| [octopus-infra](https://github.com/yuan0818/Octopus/tree/main/octopus-infra) | 共享模型、配置、MySQL、Neo4j、JGit 与记忆支持 | — |
| [octopus-frontend](https://github.com/yuan0818/Octopus/tree/main/octopus-frontend) | React SPA 与开发代理 | 3000 |

基础设施端口：MySQL `3306`、Neo4j Bolt `7687` / 浏览器 `7474`、RabbitMQ `5672` / 管理台 `15672`。

## 从哪里开始修改

- 分析发现、Adapter 分发、图谱和查询：从核心后端的 `analyzer`、`service`、`controller` 进入。
- 工作台、契约文档、用例、IR 与执行：从 scenario-runner 的 `testing`、`generation`、`dsl` 进入。
- 模型配置、调用和专业审查：从 review-agent 的 Controller 与服务进入。
- 前端路由和 API 代理：先看 [App.tsx](https://github.com/yuan0818/Octopus/blob/main/octopus-frontend/src/App.tsx) 与 [vite.config.ts](https://github.com/yuan0818/Octopus/blob/main/octopus-frontend/vite.config.ts)。
- 新任务的正文与示例：维护 [agent-skills 运行时资源](https://github.com/yuan0818/Octopus/tree/main/octopus-infra/infra-common/src/main/resources/agent-skills)，不把文档站页面当作运行时 Skill。

Gradle 模块由 [settings.gradle](https://github.com/yuan0818/Octopus/blob/main/settings.gradle) 声明；Go 与前端分别使用自己的构建工具。验证命令见[开发与测试](../development/index.md)。
