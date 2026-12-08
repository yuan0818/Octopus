# 系统总览

```mermaid
flowchart TB
    UI["React 前端 · Agent 工作台 / 专业控制台 :3000"]
    UI --> S["scenario-runner :8086<br/>会话 · API 文档 · 用例 · 编译与执行编排"]
    UI --> C["code-intelligence :8080<br/>分析 · 版本 · 契约与源码查询 · 影响范围"]
    UI --> R["review-agent :8083<br/>模型网关 · 代码审查 · 规划与诊断"]
    S --> C
    S --> R
    S --> J["JMeter 5.6.3 + 扩展<br/>实际请求 · 检查点 · 运行证据"]
    C --> A["语言 Adapter<br/>JVM PSI :8377 / JavaParser · Go :8378"]
    C --> G["Git :8081 / 源码还原 :8082"]
    R --> C
    R --> G
    C --> D["MySQL · Neo4j"]
    S --> D
    Q["分析调度 :8085 / RabbitMQ"] --> C
    B["仓库配置 :8084"] --> G
```

## 数据与服务边界

MySQL 保存项目元数据、任务、用例运行和会话等结构化记录；Neo4j 保存版本化实现关系、业务关系及契约事实。Git 服务管理仓库，源码还原服务按固定提交读取 tree / blob；JMeter 子进程执行已编译场景并产生实际证据。

一次代码分析先确定仓库快照和模块，再由 Adapter 解析并写入统一模型；查询必须带对应的项目、分支和提交。业务用例把接口契约及实现坐标连接到 Flow 和 Test Point，确认后再固定成执行场景。

完整服务端口见[模块与代码入口](../modules/index.md)，任务恢复、版本锁定和判定责任见[Agent、版本与执行证据](agent-and-evidence.md)。

## 分析能力与边界

- **JVM 双引擎**：JavaParser 已使用 Symbol Solver 解析源码及兄弟模块中的类型/调用；PSI 补充 Java/Kotlin 深度语义与框架关系。JavaParser 不是纯文本解析，但当前未配置依赖 JAR 的类型解析器，未解析依赖仍可能造成缺边。
- **Go 类型分析**：基于语言类型系统解析调用与接口实现，路由识别依赖框架白名单。接口扇出为保守的静态候选，不能等同运行时路径。
- **版本与证据**：图谱和契约按代码版本保存；已提交源码从 Git 读取。跨版本对比及回归范围依赖对应版本的分析结果。
- **静态分析范围**：反射、动态注册、远程调用及未解析框架关系可能留下覆盖缺口。受影响入口帮助确定回归范围，不能保证所有运行时影响均已覆盖。
- **语言扩展**：当前 Adapter 为 JVM 与 Go；TypeScript/Python 尚未接入。新增语言实现 [ProjectAnalyzer](https://github.com/yuan0818/Octopus/blob/main/code-intelligence/src/main/java/io/yuan/octopus/analyzer/ProjectAnalyzer.java)，通过 Spring 注册，由 `supports()` 与优先级分发。
