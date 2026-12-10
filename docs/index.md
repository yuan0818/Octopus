# Octopus 项目文档

Octopus 把固定代码版本的源码、API 契约、调用链、测试用例和运行证据连接起来，帮助开发与测试人员理解代码变更、设计用例、执行测试并检查结果。

从 **Agent 工作台**委派任务，在**专业控制台**检查源码、编辑参数、审阅草稿和查看报告。文档以当前仓库实现为依据；设计历史单独保存在「设计记录」。

## 认识 Octopus

想快速了解或向技术社区介绍项目，可以阅读[Octopus：把代码理解、AI 测试设计与执行证据连接起来](introduction/community.md)。这篇独立文章从 AI 时代的软件工程困境出发，串起真实接口示例、关键设计取舍、评估方法和上手路线。

第一次接触项目，可以沿着一项真实接口测试了解它：从要解决的问题、设计取舍，到系统如何实现，再到实际操作。

| 篇章 | 你会了解什么 |
| --- | --- |
| [背景：为什么需要 Octopus](introduction/background.md) | 为什么要把代码、契约、测试设计和运行证据连接起来 |
| [理念：如何理解代码与测试](introduction/principles.md) | 版本、模型、业务预期、人工确认和执行判定如何分工 |
| [实现：从源码到测试证据](introduction/implementation.md) | 一次任务怎样经过分析、设计、编译、执行和诊断 |
| [用法：完成一次接口测试](introduction/walkthrough.md) | 用任务查询接口走完正常与异常分支的测试流程 |

## 从这里开始

| 你的目标 | 阅读路线 |
| --- | --- |
| 第一次运行平台 | [环境与首次启动](getting-started/installation.md) → [第一次代码分析](getting-started/first-analysis.md) |
| 生成接口文档、用例并执行 | [工作台与核心流程](guides/workflows.md) → [项目背景与步骤补全](guides/project-context.md) |
| 验证需求并追溯测试结果 | [需求条款、API、断言与执行证据](development/requirement-traceability.md) |
| 确定代码变更的测试范围 | [变更分析与精准测试](guides/change-analysis.md) |
| 理解系统或接手开发 | [系统总览](architecture/overview.md) → [模块与代码入口](modules/index.md) → [开发与测试](development/index.md) |
| 部署、升级或排查问题 | [部署与升级](operations/deployment.md) → [配置](reference/configuration.md) → [故障排查](operations/troubleshooting.md) |
| 接入自动化或扩展能力 | [HTTP API](reference/api.md)、[DSL](reference/dsl.md)、[函数 SDK](reference/jmeter-sdk.md)、[语言 Adapter](development/language-adapter.md) |

## 核心链路

```mermaid
flowchart TD
    A[仓库与固定提交] --> B[分析与源码证据]
    B --> C[API 契约与文档]
    R[需求原文与验收条款] -->|关联固定版本| C
    R -->|业务预期| D
    C --> D[用例草稿与静态检查]
    D --> E[审阅并确认版本]
    E --> F[选择环境并确认执行]
    F --> G[JMeter 实际运行]
    G --> H[报告与证据诊断]
```

草稿、静态检查和实际运行分别交付不同证据。模型产物需要审阅，运行结论由执行器产生；诊断不会改写 PASS / FAIL / INCONCLUSIVE。代码分析当前覆盖 JVM 与 Go，反射、动态注册和未解析依赖仍可能留下缺口。

## 文档约定

- 指令默认从仓库根目录执行，另有说明的除外。文档网站的 Python 环境独立于平台运行环境。
- 当前使用指南说明代码具备的行为，不代表某个部署环境已经启用或完成端到端验证。
- 带日期的实施记录和评测结果只说明其当时的范围。规划项不能当作已实现功能。
- 文档与代码在同一个 PR 中维护；[维护和发布文档](development/documentation.md)说明本地预览、校验和发布步骤。

[GitHub 仓库](https://github.com/yuan0818/Octopus) · [English introduction](https://github.com/yuan0818/Octopus/blob/main/README.en.md)
