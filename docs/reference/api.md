# HTTP API 导航

本文索引平台自身的 HTTP 接口。平台为被测仓库生成的 OpenAPI 文档，是另一类产物，可在 Agent 使用 `@生成API文档` 获取。

## 服务与浏览器代理

| 负责服务 | 直连地址 | 前端开发代理 | 说明 |
| --- | --- | --- | --- |
| code-intelligence | `http://localhost:8080/api` | `/api` | 分析、版本、图谱及源码查询 |
| review-agent | `http://localhost:8083/api` | `/review/api` | 审查、模型与需求源 |
| scenario-runner | `http://localhost:8086/api` | `/business-testing/api`、`/scenarios/api` | 工作台、用例、场景与运行 |
| code-reconstruct | `http://localhost:8082/api` | `/reconstruct` | 固定提交的源码读取与搜索 |

浏览器代理会改写前缀；直连服务时不要照搬浏览器 URL。规则见 [Vite 配置](https://github.com/yuan0818/Octopus/blob/main/octopus-frontend/vite.config.ts) 和 [nginx 配置](https://github.com/yuan0818/Octopus/blob/main/nginx.conf)。各服务响应封装不同，集成时按对应 Controller / DTO 读取，不能假设都有统一的 `data` 层。

## 常用接口

| 方法与路径（服务直连） | 用途 | 实现依据 |
| --- | --- | --- |
| `POST /api/analysis/local` | 提交本地目录分析 | [AnalysisController](https://github.com/yuan0818/Octopus/blob/main/code-intelligence/src/main/java/io/yuan/octopus/controller/AnalysisController.java) |
| `GET /api/analysis/tasks/{taskId}` | 查询分析任务 | 同上 |
| `POST /api/analysis/tasks/{taskId}/retry` | 重试分析 | 同上 |
| `GET /api/query/projects`、`/endpoints`、`/call-chain` | 项目、入口与调用链 | [QueryController](https://github.com/yuan0818/Octopus/blob/main/code-intelligence/src/main/java/io/yuan/octopus/controller/QueryController.java) |
| `GET /api/query/endpoint-contract` | 固定版本契约 | [EndpointContractController](https://github.com/yuan0818/Octopus/blob/main/code-intelligence/src/main/java/io/yuan/octopus/controller/EndpointContractController.java) |
| `POST /api/query/repository-exploration/tree`、`/search`、`/read` | 目录、搜索和源码读取 | [RepositoryExplorationController](https://github.com/yuan0818/Octopus/blob/main/code-intelligence/src/main/java/io/yuan/octopus/controller/RepositoryExplorationController.java) |
| `GET /api/business-testing/agent/skills` | 当前可用内置任务 | [AgentWorkspaceController](https://github.com/yuan0818/Octopus/blob/main/octopus-scenario-runner/src/main/java/io/yuan/octopus/scenario/testing/AgentWorkspaceController.java) |
| `POST /api/business-testing/agent/sessions` | 创建会话 | 同上 |
| `POST /api/business-testing/agent/sessions/{id}/messages` | 提交目标及上下文 | 同上 |
| `POST /api/business-testing/documentation/generate` | 生成 API 文档 | [ApiDocumentationController](https://github.com/yuan0818/Octopus/blob/main/octopus-scenario-runner/src/main/java/io/yuan/octopus/scenario/testing/ApiDocumentationController.java) |
| `GET /api/business-testing/documentation/snapshots/{digest}` | 获取不可变文档 | 同上 |
| `GET /api/business-testing/capabilities` | 查询编译与运行能力 | [BusinessTestingController](https://github.com/yuan0818/Octopus/blob/main/octopus-scenario-runner/src/main/java/io/yuan/octopus/scenario/testing/BusinessTestingController.java) |
| `POST /api/business-testing/scenarios/{id}/runs` | 异步运行已确认场景 | 同上 |
| `GET /api/business-testing/runs/{id}` | 查询运行及最终判定 | 同上 |

## 请求与执行语义

- 先通过项目、分支、提交列表解析版本；固定版本读取使用完整提交，不把可移动的分支名当作不可变版本。
- 会话消息使用稳定请求标识；重试沿用标识和同一请求内容。更新 Flow / Session 时提供当前 revision，冲突后先读取最新状态。
- 保存草稿、确认版本和发起运行是独立操作。运行接口返回 202 表示已接收，仍需读取最终状态。
- 参数、错误分类和返回字段以链接中的实现为准。本文是导航，不声称是自动生成的完整平台 OpenAPI 规范。

业务测试详细请求见[业务测试与 IR](business-testing.md)，其他接口按[模块与代码入口](../modules/index.md)继续查阅。
