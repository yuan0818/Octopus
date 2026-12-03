# 模式提取示例
以下为虚构资料，示范如何从证据形成有边界的候选规则。

## 有依据的候选
两个独立控制器均返回 `ApiResult<T>`，公共异常处理器把领域异常转换为同一结构，证据足以提出“HTTP 入口统一响应封装”的候选。
```json
{"patterns":[{"type":"ERROR_HANDLING","title":"HTTP 入口使用统一响应与异常封装","description":"在提供的 OrderController、UserController 和 GlobalExceptionHandler 片段中，成功和领域异常均转换为 ApiResult。适用范围为已读取的 HTTP 入口；未覆盖文件下载、流式响应及其他模块。建议后续新增入口遵循该结构，例外需明确记录。","confidence":"MEDIUM","examples":["OrderController.create 返回 ApiResult<Order>","GlobalExceptionHandler 将领域异常映射到 ApiResult"]}]}
```
证据、适用范围和例外必须写进 description，不能只放在 examples 中。

## 证据不足的反例
只看到一个名为 `BaseService` 的类，不能推出全仓库使用模板方法模式；只读取类前 100 行，不能声称该类没有事务或没有异常处理。

## 相反证据与重复资料
同一版本另一个入口使用不同响应时，说明例外或缩小范围，不能忽略它。反复读取同一片段并非新增独立证据，不因重复出现就提高判断置信度；候选是否采纳以平台实际知识状态为准。
