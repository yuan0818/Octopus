# 部署与升级

首次本地运行使用[安装指南](../getting-started/installation.md)。当前 Compose 文件分别覆盖基础设施、前端 / Git，以及可选 JVM 分析器组合，未提供包含所有后端的完整生产部署。

## 升级顺序与持久化

1. 记录当前代码版本、配置、服务实例与数据库迁移状态，等待或暂停未结束的生成和运行任务。
2. 备份 MySQL、Neo4j、仓库卷、运行产物及加密密钥，明确这些数据的恢复关系。
3. 根据目标版本检查迁移脚本并应用尚未执行的变更；不要假设切回旧 JAR 就能回退表结构。
4. 构建并部署同一版本的后端、前端及 JMeter distribution；保留一致的仓库路径与密钥。
5. 检查服务接口、已有会话读取、一次固定版本分析，以及隔离测试环境中的场景编译和运行。

本地 Compose 将数据库分别保存在命名卷中；`OCTOPUS_REPO_ROOT` 指定仓库根，`TEST_ARTIFACT_DIR` 指定业务测试产物目录，默认是 `data/business-tests`。日志和 PID 可重新生成，加密密钥及数据卷不能按临时缓存处理。清理旧运行目录前确认没有活动执行。

## 升级已有数据库

全量 [business-testing.sql](https://github.com/yuan0818/Octopus/blob/main/octopus-scenario-runner/src/main/resources/db/business-testing.sql) 用于初始化新库，不能替代已有表的升级。根据已部署版本和实际表结构，按日期应用尚未执行的 [db/migrations](https://github.com/yuan0818/Octopus/tree/main/octopus-scenario-runner/src/main/resources/db/migrations) 脚本；其中部分包含 `ALTER TABLE`，不要无条件重复执行。

近期新增表的迁移包括：

| 迁移 | 内容 |
| --- | --- |
| `20261026_case_generation_agents.sql` | 用例生成任务、探测记录和环境授权 |
| `20261130_agent_workspace.sql` | Agent 会话和记忆 |
| `20261201_environment_variable_groups.sql` | 环境变量组 |

review-agent 手动管理表结构的部署还需检查[模型上下文窗口迁移](https://github.com/yuan0818/Octopus/blob/main/octopus-review-agent/src/main/resources/db/manual/20261204_agent_model_context_window.sql)，详见[模型配置](../reference/model-context.md)。

执行测试还需同步更新 `octopus-jmeter-ext` distribution。普通 `dev-start.sh` 会执行安装；手动构建或使用 `--no-build` 时，按 [JMeter 扩展说明](../reference/jmeter-extensions.md) 安装匹配版本。

## 单服务开发与 Docker

使用 `./gradlew :<模块名>:bootRun` 启动单个后端；手动运行时需自行提供该模块的环境变量。核心后端示例：

```bash
GIT_PASSWORD=dummy \
OCTOPUS_ENCRYPTION_KEY=0123456789abcdef0123456789abcdef \
  ./gradlew :code-intelligence:bootRun
```

前端开发：

```bash
cd octopus-frontend
npm ci
npm run dev
```

默认 [docker-compose.yml](https://github.com/yuan0818/Octopus/blob/main/docker-compose.yml) 只启动 Git 服务和 nginx 前端，后端由宿主机提供。Dockerfile 复制已有产物，因此先构建：

```bash
./gradlew :octopus-git:bootJar
(cd octopus-frontend && npm ci && npm run build)
docker compose up -d --build git frontend
```

可选 [docker-compose.jvm-analyzer.yml](https://github.com/yuan0818/Octopus/blob/main/docker-compose.jvm-analyzer.yml) 额外容器化 JVM 分析器和 code-intelligence；它仍不是完整平台部署，其他后端与基础设施需另外运行。该模式还需预先构建 `:code-intelligence:bootJar`、`:jvm-project-analyzer:jar` 并设置 `OCTOPUS_ENCRYPTION_KEY`。不要与本地脚本同时占用相同端口。
