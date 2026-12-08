# 维护和发布文档

文档源位于 `docs/`，站点结构位于根目录 `mkdocs.yml`，依赖固定在 `requirements-docs.txt`。生成的 `site/` 和本地虚拟环境不提交 Git。

## 本地预览

在仓库根目录执行。文档构建使用 Python 3.12+，不需要运行 Java、数据库或业务服务。

```bash
python3 -m venv .venv-docs
.venv-docs/bin/python -m pip install -r requirements-docs.txt
.venv-docs/bin/python -m mkdocs serve --dev-addr 127.0.0.1:8000
```

打开终端显示的地址，默认是 `http://127.0.0.1:8000/Octopus/`。保存 Markdown 后预览自动更新。Windows 使用 `.venv-docs\Scripts\python.exe` 代替 `.venv-docs/bin/python`。

提交前执行与 CI 相同的检查：

```bash
.venv-docs/bin/python scripts/check_docs_links.py
.venv-docs/bin/python -m mkdocs build --strict
```

链接检查验证文档及旧入口中的本地目标、本站仓库的源码链接。MkDocs 严格构建检查导航、文档相互链接和锚点。它们不会连接外部网站，也不能验证部署环境和功能描述。

## 内容放在哪里

| 内容 | 位置 | 写作重点 |
| --- | --- | --- |
| 项目背景、理念与贯穿示例 | `introduction/` | 先解释问题和取舍，再连接实现与完整实践；详细参数链接到参考文档 |
| 新人首次操作 | `getting-started/` | 前提、命令、预期结果、失败后去哪查 |
| 一项业务目标 | `guides/` | 从输入到产物的完整流程、需审阅的地方 |
| 系统原理 | `architecture/`、`modules/` | 职责、依赖、数据流、版本与限制 |
| 参数与接口 | `reference/` | 精确字段、默认值、语义与源码依据 |
| 部署和恢复 | `operations/` | 环境差异、升级顺序、日志与故障定位 |
| 开发和验证 | `development/` | 扩展点、检查命令、验证范围 |
| 决策和阶段记录 | `decisions/` | 日期、状态、取舍与未完成范围 |

页面间使用相对 Markdown 链接；源码使用 `https://github.com/yuan0818/Octopus/blob/main/...`，源码目录使用 `tree/main/...`。图片保存在 `docs/assets/`，不要依赖作者机器上的绝对路径。新增页面同时加入 `mkdocs.yml` 导航。

旧的本地 `docs/wiki.md`、`docs/design/`、`docs/requirements/`、`docs/task/`、`docs/report/`、`docs/sql/` 等笔记沿用忽略规则，并在 `exclude_docs` 排除，不进入站点或搜索。需要采用其中的内容时先核对当前实现，再迁入正式栏目；不要直接发布整个本地目录。

Mermaid 使用普通的 `mermaid` fenced code block。Material 负责渲染；代码复制、浅色 / 深色和站内搜索由主题提供，中文通过 jieba 分词。历史设计页默认不进入搜索，以减少过时方案干扰当前说明。

## 更新规则

1. 修改启动脚本、配置、路由、API 或执行语义时，在同一个 PR 更新对应文档。
2. 命令注明工作目录、前置依赖和预期结果；示例使用本地测试值或占位值。
3. 描述当前行为时核对 owning source；规划和日期限定的验证结果放到设计记录或评测章节。
4. 移动文档时修复站内链接，并在旧路径保留简短入口；不复制两份持续维护的正文。
5. 修改依赖后重新安装并执行严格构建，检查搜索、图表和窄屏导航。

## GitHub Pages 首次启用

工作流为 [Documentation](https://github.com/yuan0818/Octopus/blob/main/.github/workflows/docs.yml)。合并到 `main` 前可通过 PR 的 build 任务检查站点；PR 不部署。

仓库维护者首次在 **Settings → Pages → Build and deployment → Source** 选择 **GitHub Actions**。之后推送到 `main`，或在主分支手动运行 Documentation 工作流，会先校验、构建并上传 `site/`，再发布到 `github-pages` 环境。若环境配置了审批或分支限制，按该环境规则处理。

默认地址由 `mkdocs.yml` 配置为 `https://yuan0818.github.io/Octopus/`；实际是否已发布，以 Actions 部署结果为准。迁移仓库或使用自定义域名时同步修改 `site_url`、仓库地址和源码链接。

发布权限只授予 deploy 任务：`pages: write` 和 `id-token: write`；构建任务只有 `contents: read`，不需要个人访问令牌。部署失败时先检查 Pages 是否已启用、环境分支规则及构建产物；不要把 build 成功当成网站已经上线。

官方配置依据：[MkDocs 配置](https://www.mkdocs.org/user-guide/configuration/)、[Material 图表](https://squidfunk.github.io/mkdocs-material/reference/diagrams/)、[GitHub Pages 自定义工作流](https://docs.github.com/en/pages/getting-started-with-github-pages/using-custom-workflows-with-github-pages)。
