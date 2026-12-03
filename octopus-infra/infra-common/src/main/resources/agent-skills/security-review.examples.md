# 安全审查示例
以下为虚构示例，仅说明如何建立证据链，不是当前项目的漏洞报告。

## 可报告：SQL 结构由外部输入拼接
入口 query 参数经服务直接拼入查询，没有绑定参数或白名单；危险点执行原始 SQL。需要引用入口传播和危险调用，说明现有验证为何不能阻断。示例输出：
```json
{"issues":[{"severity":"CRITICAL","category":"INJECTION","description":"外部 query 参数未经参数化直接拼接进 SQL，攻击者可影响查询结构。给定入口到执行点的链路可达。","codeReferences":["SearchController.search","SearchRepository.query"],"highlightedCode":"executeQuery(\"SELECT * FROM orders WHERE name='\" + query + \"'\")","suggestion":"对查询值使用绑定参数；动态列名使用固定白名单，并验证输入只能影响值而非 SQL 结构。"}]}
```

## 不应误报：变量参与查询不必然是注入
`findByName(name)` 或绑定参数的查询本身不证明存在 SQL 注入。继续确认底层执行方式；只有缺乏证据时标出待核对点，不凭方法名字推断字符串拼接。

## 对象授权不同于登录校验
登录拦截器能确认“是谁”，不能自动证明“可以访问这个订单”。检查用户/租户身份是否进入查询约束或访问决策；同时确认管理员的合法跨范围路径，避免把明确授权行为误报为越权。

## 输出限制
日志可能含 token 时引用字段名与脱敏片段即可，不复制完整凭据；不主动发送攻击请求验证猜测。
