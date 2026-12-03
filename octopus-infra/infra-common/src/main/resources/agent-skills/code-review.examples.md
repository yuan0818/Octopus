# 入口链路审查示例
以下均为虚构示例，只示范判断方法，不能作为本次仓库证据。

## 可报告：确认存在越权读取路径
输入：需求要求用户仅能查看自己的订单。所选版本的入口 `getOrder(id)` 获得用户身份后，服务仍仅调用 `findById(id)`，返回订单；给定调用链中没有归属校验，统一鉴权仅验证登录。
判断：请求 id 可控、他人订单可被定位、对象授权缺失、结果返回给调用者，证据链完整。示例结构：
```json
[{"id":"AUTH-001","title":"订单查询缺少归属校验","category":"SECURITY","severity":"HIGH","confidence":"HIGH","summary":"已登录用户可通过他人的订单 ID 读取订单。","requirementEvidence":"需求：用户仅能查看自己的订单","codeEvidence":[{"symbol":"OrderService.getOrder","snippet":"repository.findById(id)"}],"dataEvidence":"查询条件未包含当前用户标识","diffEvidence":"","assumption":"已检查当前给定链路及统一登录校验，无其他对象授权控制","impact":"跨用户订单数据泄露","suggestion":"在读取或返回前校验订单归属，并增加跨用户访问用例","needsHumanConfirmation":false,"tags":["对象授权"]}]
```

## 不应误报：只看到 Controller 没有鉴权注解
如果服务前存在统一拦截器，且能证明该路由受保护，应把它作为反证。若拦截器源码未提供，只能说明缺少该层证据，不能直接宣告“未鉴权”。

## 避免重复：一个事务根因造成多个症状
扣款提交后订单写入失败、重试又重复扣款，若都源于同一事务/幂等边界，应围绕根因组织问题和验证条件；不要按每个异常日志拆成同级缺陷。
