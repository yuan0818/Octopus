# 新增语言分析器

当前已接入 JVM 与 Go。新增语言从 `ProjectAnalyzer` 扩展点开始，并保留统一的版本、图谱与降级语义。

## 接口契约

| 方法 | 责任 |
| --- | --- |
| `getLanguage()` | 返回语言名称，用于日志和能力识别 |
| `supports(Path)` | 快速检查当前目录的构建标记，不递归扫描 |
| `getPriority()` | 多个 Adapter 匹配时的优先级，较高值优先 |
| `scanProjects(RepoSnapshot)` | 将固定仓库快照拆成可分析模块 |
| `scanSingleProject(Path, String)` | 无标准模块结构时的单目录处理 |
| `analyzeDeep(...)` | 解析、构图及保存，返回发生降级的模块名 |

实现通过 Spring 组件扫描注册。`AnalysisDispatcher.detectAnalyzer()` 按 `supports()` 和优先级选择；调用方如何处理没有匹配的情况，仍需检查编排逻辑，不能仅注册名称就声称支持完整分析。

## 实施顺序

1. 确定语言项目边界、符号标识、源码坐标和提交快照规则。
2. 用小型固定样例实现模块发现、方法 / 函数、入口与调用边提取。
3. 对齐共享模型及 Neo4j / MySQL 保存流程；保留分支和提交过滤。
4. 明确无法解析的依赖、动态关系和框架语义，记录降级或缺口。
5. 增加正反样例：同名符号、跨模块调用、接口候选、删除代码及版本隔离。
6. 更新启动、配置、能力范围与开发验证文档，再启用实际项目分析。

Golden 预期应由人工核对源码后确定，不能由被测分析器输出直接生成。新增语言的索引能力、契约提取和业务测试支持应分别验证。

## 代码入口

- [ProjectAnalyzer](https://github.com/yuan0818/Octopus/blob/main/code-intelligence/src/main/java/io/yuan/octopus/analyzer/ProjectAnalyzer.java)
- [AnalysisDispatcher](https://github.com/yuan0818/Octopus/blob/main/code-intelligence/src/main/java/io/yuan/octopus/analyzer/AnalysisDispatcher.java)
- [已有 Adapter](https://github.com/yuan0818/Octopus/tree/main/code-intelligence/src/main/java/io/yuan/octopus/analyzer)
- [分析编排](https://github.com/yuan0818/Octopus/blob/main/code-intelligence/src/main/java/io/yuan/octopus/service/AnalysisOrchestrationService.java)
- [PSI Golden 验证](psi-golden.md)
