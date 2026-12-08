# 第一次代码分析

先完成[环境与首次启动](installation.md)，并启动目标语言的分析器。选择一个已提交到 Git 的小型仓库作为第一次分析对象，便于核对入口与调用关系。

在 `/analysis` 提交本地目录，或调用：

```bash
curl -X POST http://localhost:8080/api/analysis/local \
  -H 'Content-Type: application/json' \
  -d '{"projectPath":"/absolute/path/to/repository"}'
```

请求返回任务信息后，在分析页确认最终状态及步骤结果，再在 Agent 的任务上下文中选择仓库和版本。本地 Git 分析使用锁定提交的源码快照；非 Git 目录可做基础分析，但不能提供固定提交的契约事实。容器部署时路径必须在分析服务可见的挂载目录内。

## 检查分析结果

1. 在 `/analysis` 打开任务详情，检查模块列表、各步骤状态及降级原因。
2. 在 `/query/endpoints` 选择同一项目、分支和提交，找到一个已知 API。
3. 在 `/query/callgraph` 查看它的调用关系，对照源码确认入口和关键调用。
4. 在 `/agent` 选择同一仓库版本，使用 `@生成API文档`，检查参数、响应、源码依据与解析缺口。

请求返回成功仅说明分析已提交。没有入口、发生降级或契约不完整时，先按[故障排查](../operations/troubleshooting.md)定位，再进入[用例与执行流程](../guides/workflows.md)。
