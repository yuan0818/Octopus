# 数据源验证支持范围

以下描述代码接入范围。环境中配置了连接或平台内部使用某种数据库，不代表该数据源已经提供原生验证步骤。

| 数据源 | 连接配置 | 原生查询验证 | 完整响应比较 |
| --- | --- | --- | --- |
| MySQL / PostgreSQL | 有 | 受限、参数化单表 SELECT | DATASTORE_RESPONSE，多次读取组装完整 JSON |
| Redis | 有 | GET、HGET、EXISTS、TTL | DATASTORE_RESPONSE，完整缓存 JSON 比较 |
| Kafka | 有 | 按 key 观察本步骤之后的新消息 | 当前未纳入完整响应比较 |
| Neo4j | 无专用 kind | 尚未接入 | 尚未接入 |
| MongoDB、Elasticsearch、RabbitMQ | 有 | 尚未接入 | 尚未接入 |

代码入口为 `ProjectContextService`、`VerificationController`、`DatastoreDesign`、`CapabilityRegistry`、`VerificationPlan` / `ResponseVerification` 及对应运行器。SQL 不接受任意 SQL、JOIN、写操作或脚本；生成前读取真实 DDL，查询参数化，业务值在执行阶段读取。

## Neo4j 接入设计

`check_business_neo4j.py` 是独立只读评测脚本，用于核对固定 project / branch / commit 下的节点和关系。它没有 LLM 生成 Cypher，也不提供 `verify.neo4j`、计划编辑或原生编译注册。

接入时需要贯通：

1. 专用连接类型、凭据/TLS、结构说明与版本范围。
2. 受限节点与一跳有向关系查询计划、严格 JSON、模型提示和预览；参数化 Cypher，不开放任意 CALL/APOC 或无界路径遍历。
3. CaseDesign → Flow → IR → JMX 保留原始查询、预期及版本来源。
4. 独立 `verify.neo4j`、JMeter Driver、只读权限、资源限制、脱敏及错误分类。
5. UI 编辑、固定回放、真实集成及 LLM 生成测评，冻结候选后运行对照。

最低测评矩阵包括节点/关系缺失与重复、关系方向或目标错误、跨项目/分支/提交串读、属性 null 与缺失节点、COUNT 类型、无界遍历拒绝和连接/权限/超时错误。故障注入仅作用于隔离图实例；正常不符为 FAIL，不能取得完整证据为 INCONCLUSIVE。
