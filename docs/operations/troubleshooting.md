# 故障排查

先确定故障发生在哪个阶段：启动、分析、生成、确认、执行还是报告。记录任务 / 会话 / 运行 ID、仓库与提交、所选环境和时间，再查对应服务日志。

## 按症状定位

| 症状 | 优先检查 | 处理方式 |
| --- | --- | --- |
| 页面打开但 API 502 / 连接失败 | `logs/frontend.log`、对应后端端口与代理目标 | 按[API 代理表](../reference/api.md)确认请求属于 8080、8083 还是 8086；容器内 localhost 不是宿主机 |
| 启动脚本显示跳过服务 | 端口被其他进程占用或 PID 已存在 | 确认进程身份和版本，再重启对应服务；脚本返回不等于新版本已启动 |
| MySQL 表不存在 / 列不存在 | 目标数据库、已执行迁移、`ddl-auto` | 新库执行初始化，旧库按[升级流程](deployment.md)应用未执行迁移 |
| 凭据或会话无法解密 | 各服务的加密密钥、`logs/.dev-encryption-key` 是否丢失 | 恢复原密钥并保持相关服务一致；重新生成随机密钥无法解密历史 |
| JVM 分析降级 | 8377、IDEA 版本、PSI 启动日志 | 独立启动 JVM 分析器；JavaParser 降级结果可能缺少依赖或框架关系 |
| Go 分析降级 | 8378、Go 工具链、目标模块依赖 | 启动 Go 分析器并查看其终端错误；当前没有替代 Go 解析器 |
| 分析路径不存在 | 服务看到的路径与挂载、允许目录 | 保证读仓库服务共享相同路径；提交容器内真实可见的绝对路径 |
| 没有接口或契约不完整 | 选定模块和提交、分析最终状态、解析缺口 | 缩小范围检查源码，补足外部契约；空结果不能证明接口不存在 |
| 生成失败 / 模型输入超限 | 模型地址、API 格式、上下文窗口、任务预算 | 查看 review-agent 与 scenario-runner 日志，按[模型窗口配置](../reference/model-context.md)处理 |
| 流程无法确认 | 当前 revision/hash 和审阅者身份 | 刷新并审阅最新版本；本地无登录模式需要 `BUSINESS_REVIEWER` |
| 运行被拒绝，提示扩展旧版本 | `JMETER_HOME` 和扩展 manifest | 重建并安装同一代码版本的 distribution，见[JMeter 扩展](../reference/jmeter-extensions.md) |
| HTTP 成功但运行 FAIL | 业务状态码与属性断言、数据验证 | 检查预期与实际值；不能通过移除断言来把业务失败改成通过 |
| INCONCLUSIVE / 超时 | 连接、权限、环境、采样完整性与资源限制 | 先修复证据不足或环境原因，再执行；不将它统计成已检出业务缺陷 |
| 旧报告没有请求响应正文 | 当次扩展版本和证据采集预算 | 升级后重新执行；旧数据不会被补造 |

## 常用诊断命令

在仓库根目录执行；下面的读取请求不提交业务测试。

```bash
docker compose -f docker-compose.infra.yml ps
curl --fail http://localhost:8080/api/query/projects
curl --fail http://localhost:8086/api/business-testing/capabilities
tail -n 100 logs/code-intelligence.log
tail -n 100 logs/octopus-scenario-runner.log
unzip -p "$JMETER_HOME/lib/ext/octopus-jmeter-ext-1.jar" META-INF/MANIFEST.MF
```

`dev-start.sh` 管理的日志和 PID 位于 `logs/` 与 `logs/pids/`；独立启动的分析器查看其终端输出。暂停工作台任务不等于撤销已发出的业务请求，恢复时应先查看已有子任务和运行记录。
