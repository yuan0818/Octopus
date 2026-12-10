# Octopus — 代码智能与业务 API 测试平台

[English](README.en.md) | **[项目文档](docs/index.md)** | [快速开始](docs/getting-started/installation.md) | [系统架构](docs/architecture/overview.md)

Octopus 把固定代码版本的源码、API 契约、调用链、测试用例和运行证据连接起来。通过 Agent 工作台委派 API 文档生成、用例生成、代码审查和精准测试，再在专业控制台审阅、编辑和执行，追溯每一项结论的来源。

## 从目标到可检查的结果

| 你要完成的工作 | Octopus 提供的能力 | 主要产物 |
| --- | --- | --- |
| 理解仓库及接口 | Java/Kotlin 与 Go 分析、跨模块源码探索、仓库背景分析 | 版本化调用图、源码证据、待采用背景 |
| 生成 API 文档 | 提取参数、校验约束、响应结构、状态码及适用条件 | 可查看和下载的 OpenAPI 文档、解析缺口 |
| 新建或完善用例 | 基于需求、源码与契约规划步骤，补全参数与预期，生成正常/异常/边界候选 | 可审阅草稿、覆盖说明、静态检查结果 |
| 管理并执行测试 | 用例库、业务流程编辑、环境与变量、固定场景版本、JMeter 执行 | 实际请求/响应、检查点预期与实际值、执行报告 |
| 评估代码变更 | 上下游调用查询、跨版本链路对比、代码审查、影响分析与批量回归 | 修改/测试要点、审查问题、影响证据、回归结果 |
| 诊断失败 | 结合已脱敏的真实运行证据分析原因 | 原因假设、证据引用和后续验证建议 |

**草稿、静态检查和实际运行是三个不同阶段。** 模型生成的设计需要审阅；执行需要确认场景及环境；运行结论来自执行器，AI 诊断不会改写 PASS / FAIL / INCONCLUSIVE。

## 快速开始

准备 JDK 21、Node.js 和 Compose，按[环境与首次启动](docs/getting-started/installation.md)初始化新数据库、配置密钥并运行 `./dev-start.sh`。已有数据库先阅读[部署与升级](docs/operations/deployment.md)。语言分析器单独启动。

打开 [Agent 工作台](http://localhost:3000/agent)，配置模型并完成[第一次代码分析](docs/getting-started/first-analysis.md)，即可生成 API 文档、审阅用例和确认执行。

## 文档导航

| 内容 | 入口 |
| --- | --- |
| 完整项目 Wiki | [文档首页](docs/index.md) |
| 技术社区分享与项目介绍 | [Octopus：把代码理解、AI 测试设计与执行证据连接起来](docs/introduction/community.md) |
| 项目背景、理念、实现与实践 | [认识 Octopus](docs/introduction/background.md) |
| 工作台、API 文档、用例与报告 | [核心流程与界面](docs/guides/workflows.md) |
| 变更范围与回归 | [变更分析与精准测试](docs/guides/change-analysis.md) |
| 系统、Agent、模块与版本证据 | [架构总览](docs/architecture/overview.md) |
| API、配置、IR、DSL 和扩展 | [HTTP API 导航](docs/reference/api.md)、[配置参考](docs/reference/configuration.md) |
| 部署、升级与故障排查 | [部署指南](docs/operations/deployment.md)、[排障指南](docs/operations/troubleshooting.md) |
| 开发、测试与能力扩展 | [开发指南](docs/development/index.md)、[贡献约定](CONTRIBUTING.md) |
| 文档预览与 GitHub Pages 发布 | [维护文档](docs/development/documentation.md) |

文档采用仓库内 Markdown + MkDocs / Material，正文集中在 `docs/`，与代码在同一个 PR 更新。GitHub Pages 工作流在主分支构建成功后发布；首次需在仓库 Settings → Pages 选择 GitHub Actions。

本地预览：

```bash
python3 -m venv .venv-docs
.venv-docs/bin/python -m pip install -r requirements-docs.txt
.venv-docs/bin/python -m mkdocs serve
```

打开终端显示的地址（默认 `http://127.0.0.1:8000/Octopus/`）。

## License

[MIT License](LICENSE)
