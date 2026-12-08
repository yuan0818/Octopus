# 配置与端口

| 变量 | 默认值 / 用途 |
| --- | --- |
| `OCTOPUS_ENCRYPTION_KEY` | 必填，16/24/32 字节；相关服务保持一致且稳定，用于凭据、会话与检查点加密 |
| `OCTOPUS_REPO_ROOT` | `/data/repos`；读写仓库的服务须共享一致路径，本地可用 `$PWD/data/repos` |
| `GIT_PASSWORD` | 核心配置无默认值；本地脚本用 `dummy`，远程 Git 按实际认证配置 |
| `MYSQL_PASSWORD` / `NEO4J_PASSWORD` | 本地基础设施使用 `root` / `octpus123`；单服务手动启动时按各模块配置提供 |
| `BUSINESS_REVIEWER` | 本地无登录模式的业务流程审阅者；确认流程需要身份 |
| `JMETER_HOME` | JMeter 5.6.3 安装目录；本地脚本默认 `data/tools/apache-jmeter-5.6.3` |
| `QUERY_SERVICE_URL` / `REVIEW_AGENT_URL` | 场景服务访问 code-intelligence / review-agent，默认 `http://localhost:8080` / `http://localhost:8083` |
| `PSI_SERVICE_URL` / `GO_SERVICE_URL` | 默认 `http://localhost:8377` / `http://localhost:8378` |
| `OCTOPUS_LOCAL_ALLOWED_ROOTS` | 本地分析允许的目录，逗号分隔；默认空 |
| `OCTOPUS_ANALYSIS_MAX_CONCURRENT` | 默认 `2`，分析管线并发上限 |
| `OCTOPUS_REGRESSION_CALLBACK_TOKEN` | code-intelligence 与 scenario-runner 共用的 Gerrit 回归回调 token |
| `OCTOPUS_DDL_AUTO` | code-intelligence 默认 `update`；scenario-runner 单独固定 `none` |

前端开发代理可用 `QUERY_API_TARGET`、`REVIEW_API_TARGET`、`SCENARIO_API_TARGET`、`RECONSTRUCT_API_TARGET` 覆盖。容器 nginx 使用 `API_HOST`、`REVIEW_HOST`、`SCENARIO_HOST`、`RECONSTRUCT_HOST`，详见 [Vite 配置](https://github.com/yuan0818/Octopus/blob/main/octopus-frontend/vite.config.ts) 与 [nginx.conf](https://github.com/yuan0818/Octopus/blob/main/nginx.conf)。

Gerrit 回归可由 CI 在测试环境部署完成后调用 `POST /api/change-review/{taskId}/regression` 发起，结束后校验共享 token 并回写摘要；详见业务测试文档。当前平台采用共享工作区模式，尚无完整用户登录、租户隔离与对象级授权。
