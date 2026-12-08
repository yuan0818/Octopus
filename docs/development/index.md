# 开发与测试

[CI](https://github.com/yuan0818/Octopus/blob/main/.github/workflows/ci.yml) 在 main 推送和 PR 时执行后端测试/编译、Go vet/test、前端 lint/单测/构建。后端部分测试需要真实 MySQL、Neo4j、RabbitMQ。

```bash
# 基础设施就绪后，在仓库根目录执行
GIT_PASSWORD=dummy \
OCTOPUS_ENCRYPTION_KEY=0123456789abcdef0123456789abcdef \
  ./gradlew :code-intelligence:test :octopus-review-agent:test :octopus-scenario-runner:test

(cd octopus-frontend && npm ci && npm run lint && npm test && npm run build)
(cd go-project-analyzer && go vet ./... && go test ./...)
```

PSI 独立使用 [golden 样例](psi-golden.md) 验证；[定时工作流](https://github.com/yuan0818/Octopus/blob/main/.github/workflows/psi-golden.yml) 需配置仓库变量 `IDEA_DOWNLOAD_URL` 才会运行。

[Agent 全流程与有效性测评集](agent-evaluation.md) 提供 64 个固定回放、3 个原生回归任务、14 个自主规划任务和 22 个有效缺陷变体。支持独立源码/执行证据核验、正确/缺陷版本配对测试、按家族保留集、重复运行统计与成本遥测。运行 `python3 evals/agent/run.py self-check` 校准评分器，`replay` 验证生产实现约束；真实 Agent 成绩与人工校准分别报告。 [SQL / Redis 验证](datastore-evaluation.md)另提供原生生成到真实 MySQL、Redis、JMeter 的隔离实验，覆盖业务关联、计数、缓存与 TTL。
