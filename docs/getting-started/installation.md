# 环境与首次启动

## 前置条件

- JDK 21；构建使用仓库自带 Gradle Wrapper。
- Docker 或 Podman 及 Compose，用于 MySQL 8、Neo4j 5、RabbitMQ。
- Node.js 22.x（22.13+）或 24+，npm、Git；需同时满足前端开发、测试与 lint 工具要求。
- IntelliJ IDEA 2025.3：运行 JVM PSI 分析服务时需要，本地脚本面向 macOS。
- Go 1.26+：运行 Go 分析服务时需要，版本以 [go.mod](https://github.com/yuan0818/Octopus/blob/main/go-project-analyzer/go.mod) 为准。
- Apache JMeter 5.6.3：实际执行测试时需要；仅编译和下载 JMX 不需要。

## 首次启动完整工作台

在仓库根目录执行。以下数据库和密钥示例仅用于本地开发：

```bash
export OCTOPUS_REPO_ROOT="$PWD/data/repos"
export OCTOPUS_ENCRYPTION_KEY=0123456789abcdef0123456789abcdef
export BUSINESS_REVIEWER=local-dev
# 已安装 JMeter 时指向其目录；这是 dev-start.sh 使用的默认位置
export JMETER_HOME="$PWD/data/tools/apache-jmeter-5.6.3"

docker compose -f docker-compose.infra.yml up -d --wait

# 仅全新数据库：scenario-runner 的 ddl-auto 为 none，需要先建表
# 已有数据库请先阅读部署与升级文档
docker exec -i octopus-mysql mysql -uroot -proot octopus \
  < octopus-scenario-runner/src/main/resources/db/business-testing.sql

./dev-start.sh --no-infra
```

打开 [Agent 工作台](http://localhost:3000/agent)。在 [Agent 配置](http://localhost:3000/admin) 注册可用模型（Base URL、API Key、API 格式等），在环境与变量中配置被测服务地址。固定版本任务还需要先完成仓库分析。

`dev-start.sh` 构建并启动 **8080–8086 的七个后端服务及 3000 前端**，构建 JMeter 扩展并在有效的 `JMETER_HOME` 下安装。它**不启动 JVM/Go 分析器、不执行数据库迁移，也不安装 JMeter**。未设置加密密钥时会使用 `logs/.dev-encryption-key`；此密钥及显式配置的密钥都需保持稳定，否则已存凭据、会话和检查点无法解密。

```bash
./dev-start.sh             # 同时启动基础设施并构建服务
./dev-start.sh --no-build  # 使用已有构建产物
./dev-stop.sh              # 停止脚本管理的服务
./dev-stop.sh --infra      # 同时停止基础设施容器
```

日志在 `logs/`，PID 在 `logs/pids/`。脚本遇到已占用端口会跳过对应服务；更新代码后需停止并重启相关服务，不能仅凭脚本返回就认为运行的是新版本。

## 启动语言分析器

按目标语言在独立终端中运行，两个脚本均为常驻进程：

```bash
# JVM / Java / Kotlin，默认端口 8377
./run-jvm-analyzer-local.sh
# IDEA 不在默认安装位置时：
# IDEA_HOME="/Applications/IntelliJ IDEA.app" ./run-jvm-analyzer-local.sh
```

```bash
# Go，默认端口 8378
./run-go-analyzer-local.sh
# 自定义路由框架包白名单：OCTOPUS_GO_ROUTER_PKGS=pkg1,pkg2
```

PSI 不可用时 JVM 分析使用 JavaParser 降级；Go 分析器不可用时会标记降级，当前没有替代 Go 解析器。降级结果不代表完整语义分析。

## 接下来

先完成[第一次代码分析](first-analysis.md)，再按[工作台与核心流程](../guides/workflows.md)使用。已有数据库升级见[部署与升级](../operations/deployment.md)。
