# GSL5 — Godzilla Super Loader 5

##BUG反馈群



加微信好友要这个人拉你进群
<img width="888" height="1131" alt="2e6ac2fc81fbe39d96b94d547f08e5c9" src="https://github.com/user-attachments/assets/dfbf9b57-0f83-4fef-8614-92fc1e88c1ca" />


## 目录

- [Web UI 截图](#web-ui-截图)
- [总体说明](#总体说明)
- [源码说明](#源码说明)
- [更新日志](#更新日志)
- [核心特性](#核心特性)
- [快速开始](#快速开始)
- [AI 作战面板（AI Harness）](#ai-作战面板ai-harness)
- [使用指南](#使用指南)
- [MCP 服务（AI 操控）](#mcp-服务ai-操控)
- [配置文件](#配置文件)
- [编译与构建](#编译与构建)
- [常见问题](#常见问题)
- [免责声明](#免责声明)

---

## Web UI 截图

> 以下为 `java -jar gsl5.jar web` 启动后的 Web UI 实际界面（演示数据）。

| 主界面（Shell 管理） | 生成 WebShell |
|---|---|
| ![主界面](docs/screenshots/webui-main.png) | ![生成 WebShell](docs/screenshots/webui-generate.png) |

| MCP 服务与工具管理 | 插件管理 |
|---|---|
| ![MCP 服务与工具管理](docs/screenshots/webui-mcp.png) | ![插件管理](docs/screenshots/webui-plugins.png) |

| 应用设置与用户 | 界面效果 |
|---|---|
| ![应用设置与用户](docs/screenshots/webui-settings.png) | ![界面效果](docs/screenshots/webui-effects.png) |

| Shell 工作台 | 新增 Shell 配置 |
|---|---|
| ![Shell 工作台](docs/screenshots/webui-workspace.png) | ![新增 Shell 配置](docs/screenshots/webui-shell-form.png) |

| AI 作战面板（AI Harness） |
|---|
| ![AI 作战面板（AI Harness）](docs/screenshots/webui-ai.png) |

---

## 总体说明

基于 Godzilla 深度二次开发的 **WebShell 管理与红队后渗透平台**。在保留 Godzilla 全部能力的基础上，扩展了 **MCP 服务（AI 驱动）**、**MCP 插件工具（全内存加载）**、**Shell 一键分享（`gsl5://` 链接）**、**团队协作（多数据源）**、**NetCore 动态载荷** 等能力，并提供完整的操作审计。

> ⚠️ 本工具仅供**授权的安全测试与研究**使用，严禁用于任何非法用途。使用本工具产生的任何后果由使用者自行承担。详见文末[免责声明](#免责声明)。

### 主要功能

| 功能 | 说明 |
|------|------|
| Web UI（3.1.9.1 新） | `java -jar gsl5.jar web` 启动内嵌 Undertow HTTP + WebSocket 服务，Vue3 前端浏览器操作全部功能：Shell 管理 / 终端 / 文件 / 数据库 / 插件 / 隧道 / WebShell 生成 / MCP 管理 / 审计；JWT 鉴权（改密吊销旧 token / 账号+IP 限速 / PBKDF2 60 万次） |
| 多登录页切换 / 自定义登录页 | 内置 8 种登录页：RuoYi（默认）/ JeecgBoot / 天融信 VPN / 奇安信 网神运维 / 明御 APT 预警 / 绿盟 NF 防火墙 / 帆软 数据决策 / HoYoverse；顶部菜单「页面切换」可切换，管理员可上传 ZIP 自定义登录页（iframe sandbox 隔离 + 父页面代登录） |
| 右侧 AI 作战面板（AI Harness） | 顶部「AI作战」按钮 / `Alt+I` 打开右侧抽屉：内置 LLM 智能体（OpenAI / Anthropic 兼容），**18 个原生工具**（Shell 增删改查/连通测试、命令执行、文件读写/删除/上传下载/大文件分块、数据库、插件、隧道）+ 外接 MCP 客户端 + Skills + 会话持久化；工具按需加载，全部自动执行无需确认；API Key 仅存本地 `profile/`，不入库 |
| 多平台 WebShell 管理 | JSP / ASPX / PHP / ASP / ASP.NET Core：文件管理、命令执行、数据库操作、批量测试、导入导出 |
| Shell 一键分享（CV 分享） | 选中 Shell 按 `Ctrl+C` 即复制 `gsl5://` 分享链接（URL / 密码 / 密钥 / 分组等 24 项配置全打包）；对方 `Ctrl+V` 或「目标 → 导入链接」一键导入，自动挂原分组 |
| MCP 服务（AI 操控） | 内置 SSE + Streamable HTTP（`/mcp`）双端点，Claude Desktop / Claude Code / Codex 一键接入；Shell 管理、命令执行、文件操作、内网横向等 70+ 工具，Bearer Token 鉴权 |
| MCP 插件工具 | `@McpTool` 注解机制，插件方法自动注册为 MCP 工具：提权（TH_TOOLS）、凭据抓取（Mimikatz）、杀软识别、OA 信息等 10 个工具，全部内存加载不落盘 |
| MCP 通用插件驱动 / 异步任务 | `plugin_invoke` 反射驱动任意插件，无需逐个封装；`mcp_task_start` → `poll` / `cancel` 把扫描与长耗时操作转为后台任务 |
| MCP 内网横向 | 以已控 shell 为跳板：情报采集 → 目标侧扫描 → 口令喷洒 → 多协议（SMB / WinRM / SSH / MSSQL / Redis）横向执行 → 工具投递，流量不出网 |
| 土豆提权（potato_tool） | 11 种土豆合并入口：EfsPotato / DeadPotato / GodPotato / SigmaPotato / SharpEfsPotato / PrintSpoofer / JuicyPotatoNG / CoercedPotato / PetitPotam / BadPotato / SweetPotato；原生三种源码编译并内存注入，自动尝试 |
| 进程内凭据（mimikatz） | 零 CreateProcess：GodPotato → SharpEfsPotato(EFSRPC) → Spooler(MS-RPRN 复刻) → PrintNotify → SweetPotato 令牌通道链；自动检测 RunAsPPL/Credential Guard，sekurlsa 被拒时自动回退 lsadump::sam/cache/secrets |
| BOF / 反射 DLL | `BofLoader` 支持 x64/x86 COFF（IAT 槽、重定位、Beacon API 垫片，按需 include）；「反射 DLL」页支持原生 PE 手动映射（DllMain/导出）与 .NET Assembly.Load |
| Java 内存凭据扫描 | `MemCredScan`：dumpHeap 后扫描 JDBC/Redis/Mongo URI、password/token/secret、AKIA、私钥等；分块+缩进字段输出、默认脱敏、临时 hprof 用完即删 |
| MCP 大文件下载 | `file_download_local` 超过阈值自动分块（默认 1MB）× 并行下载，带重试、进度上报与完整性校验，支持 `async=true` 后台任务 |
| 自定义界面配色 | 「界面效果」顶级菜单：表格 / 选中 / 状态栏 / 日志 12 个色项取色器即改，恢复默认一键回退 |
| 存活扫描 | 菜单「攻击 → 存活扫描」批量检测分组内 Shell 存活状态；另有批量连接测试 |
| 客户端证书认证 | Shell 支持双向 TLS：客户端证书路径 + 证书密码，适配要求客户端证书的目标 |
| 团队协作与审计 | 单机 SQLite / UNC 远程 SQLite / PostgreSQL 三数据源，全量操作审计 |
| NetCore 动态载荷 | ASP.NET Core Middleware 载荷 + AES Base64 加密，文件 / 命令 / SQL / 插件加载 |
| 检查更新 | 菜单「更新 → 检查更新」手动比对 GitHub 最新 Release，不是最新版提示跳转下载 |

### 主要修改（相对原版 Godzilla）

**新增**：
- 全局 MCP 服务与 AI 操控（3.1.0）+ MCP 插件工具（3.1.5）
- Shell 一键分享 / 导入（`gsl5://` 链接，Ctrl+C / Ctrl+V）
- NetCore 动态载荷（3.1.0）
- 团队多数据源协作（单机 / UNC / PostgreSQL）
- MCP Bearer Token 鉴权 + CLI 自动写配置 + Linux headless 支持（3.1.3）
- 检查更新（3.1.4）
- C2 流量伪装容器链：PNG / PDF / GIF（3.1.7）
- 达梦 DM8 / 人大金仓 KingbaseES 数据库支持，内置驱动按需上传（3.1.8）
- PHP 无 exec 环境命令执行（FastCGI 连本机 php-fpm，不依赖被禁函数）（3.1.8）
- JDK 6–17 目标端全兼容（下发字节码统一 v50）（3.1.8）
- 内存马 `tomcat.jar`（与 `spring.jar` 同款 agent 流程，自注入）（3.1.8.1）
- MCP Streamable HTTP 端点 `/mcp` + `plugin_invoke` 通用插件驱动 + 异步任务（dev）
- MCP 内网横向工具包：`net_recon` / `net_scan` / `cred_spray` / `pivot_exec` / `pivot_tool`，以已控 shell 为跳板（dev）
- 界面自定义配色（12 个色项，取色器即改）+「界面效果」顶部一级菜单（dev）
- PolicyProbe 插件：目标进程内探测 AppLocker / SRP / WDAC 策略（dev）
- Web UI 无头模式：内嵌 Undertow Web 服务 + Vue3 前端（3.1.9.1）
- 右侧 AI 作战面板（AI Harness）：通用右侧抽屉 + 18 个原生工具（含 Shell 添加/编辑/连通测试、文件删除、大文件分块上传/下载）+ 外接 MCP 客户端 + Skills + 会话持久化；命令/文件/自动化操作统一自动执行（3.1.9.2）

**修复**：
- PHP 混淆乱码、DisplayName 中文乱码（PHP/JSP/C# 连带修复，3.1.5）
- 杀软识别名称乱码（3.1.5）
- PHP 免杀模板 0KB（3.1.1）
- 命令回显、Shell 加载遮罩竞态（3.1.2）
- MCP 响应非法 JSON 打断 SSE 连接、`file_search` 丢失整个目录结果（3.1.8）
- 数据库 UPDATE / DDL 报假失败（`Query OK` 被当错误抛出）（3.1.8）
- C# 载荷在装有 SecurityManager 的目标上命令执行被拒（反射 `ProcessImpl.start` 绕过 `checkExec`）（dev）
- MCP 新工具对空 `shellId` 抛 NPE 而非明确报错（dev）

完整明细见 [更新日志](#更新日志)。

## 源码说明

仓库只维护 **src 源码**：`src` 是全部功能的唯一源码来源，修改后重新打包即得到可运行的 `gsl5.jar`。

```
gsl/
├── src/                     # 全部源码
│   ├── core/                # 核心框架
│   │   ├── ApplicationContext.java     # 全局上下文（RELEASE_TAG、godMode 等）
│   │   ├── Db.java                     # SQLite 持久化层
│   │   ├── MigrateDb.java              # SQLite → PostgreSQL 迁移
│   │   ├── OperationAuditLog.java      # 操作审计
│   │   ├── annotation/                 # MCP 工具注解（McpTool / McpParam）
│   │   ├── shell/                      # ShellEntity 等
│   │   ├── shellprocessor/             # ASP/PHP/JSP/C# 编码与变形处理器
│   │   ├── c2profile/                  # C2 配置模板
│   │   ├── web/                        # Web 无头模式：Undertow HTTP/WS API、JWT 鉴权、会话/隧道/异步任务、Web 插件驱动
│   │   └── ui/                         # MainActivity、StartupModeDialog、ShellFileManager 等
│   ├── shells/
│   │   ├── channel/          # 请求通道（HTTP 直连 / C2 Profile）
│   │   ├── payloads/         # 各平台动态载荷源码（java / csharp / netcore）
│   │   ├── cryptions/        # 流量加密器（JavaAes / csharpAes / phpXor / aspXor / netcore）
│   │   └── plugins/          # 插件（java / csharp / netcore / asp / php / generic + assets 目标端模块）
│   ├── util/                 # HTTP 客户端、IP 库、工具函数
│   ├── data/                 # 内置资源（av.json、qqwry.ipdb、data/web 前端构建产物）
│   └── META-INF/             # 打包清单（Main-Class: core.Gsl5Main）
├── web-ui/                  # Vue3 + TypeScript + Vite 前端源码（构建输出到 src/data/web）
└── build.ps1                # 一键构建脚本（前端 npm build + Java 编译 + 覆盖式打包 jar）
```

| 目录 | 作用 |
|------|------|
| `src/core/` | 应用核心：全局上下文（版本号）、SQLite 持久化（Db / MigrateDb）、操作审计、`@McpTool`/`@McpParam` 注解机制（MCP 插件工具）、Shell 实体、编码与变形处理器、C2 模板、全部界面 |
| `src/shells/payloads/` | 各语言动态载荷源码（Java / C# / NetCore），生成 WebShell 时编译打包进载荷 |
| `src/shells/cryptions/` | 流量加密器源码（JAVA_AES_BASE64 / CSHARP_AES_BASE64 / PHP_XOR / ASP_XOR / NETCORE_AES_BASE64 等） |
| `src/shells/plugins/` | 插件工具（TH_TOOLS / Mimikatz / OaTools / Useradd / ShellAvscan / McpService 等）；按目标语言分子目录，`generic/` 为应用级（MCP 服务），`assets/` 为目标端模块源码 |
| `src/core/web/` | Web 无头模式后端：`WebServerBootstrap`（Undertow 路由）、`WebConfig`、JWT 认证（`auth/`）、REST API（`api/`）、Shell 会话（`session/`）、隧道（`tunnel/`）、Web 插件驱动（`plugin/`）；`harness/` 为 AI Harness（ReAct 引擎、18 个原生工具、LLM 流式客户端、外接 MCP、Skills、会话存储） |
| `web-ui/` | Web UI 前端（Vue3 + Vite + xterm + Monaco），`npm run build` 输出到 `src/data/web` 并打进 jar；`src/drawer/` 为右侧通用抽屉与 AI Harness / 外接 MCP / 模型设置 / Skill 管理面板 |
| `src/shells/channel/` | 请求通道实现（HTTP 直连 / C2 Profile 通道） |
| `src/util/` | 通用工具（HTTP 客户端、纯真 IP 库、工具函数） |
| `src/data/` | 内置资源（`av.json` 杀软指纹、`qqwry.ipdb` IP 地理位置库） |

> 预编译 `gsl5.jar` 不纳入仓库（见 [Release 下载](#快速开始)）；`native/` JNI 源码与相关编译脚本仅本地开发环境持有，不随仓库分发。
> 运行/构建还需外部依赖（`lib/`：ASM、PostgreSQL 驱动等；`bin/`：okhttp、kotlin-stdlib 等），未纳入本仓库。
> 修改源码后重新打包见 [编译与构建](#编译与构建)。

---

## 更新日志

### 3.1.9.2（2026-12-16）

- **通用右侧抽屉**：`useRightDrawer` + `RightDrawerHost` 统一管理多个面板（AI Harness / 外接 MCP / 模型设置 / Skill 管理），支持拖拽调整宽度、工作区联动（`workspaceActionBus`）；顶部菜单新增 **AI作战** 按钮，快捷键 `Alt+I` / `Ctrl+Shift+A`
- **工作区发送到 AI**：终端选区/最近 30 行、命令窗口选中输出或最近 3 条命令、文件内容/选中片段/文件路径均可一键作为上下文发送到右侧 AI 面板
- **AI Harness**：ReAct 工具调用循环 + SSE 流式输出（`llm.delta` / `tool.start` / `tool.end` / `tool.output` / `llm.stats`）；OpenAI / Anthropic 兼容供应商配置（内置 OpenAI、DeepSeek、OpenRouter、硅基流动、通义千问、智谱 GLM、Kimi、Gemini、Ollama 预设），支持测试连接与拉取模型列表；会话持久化到 `profile/harness-sessions/`，支持多会话、重命名、删除、中止运行；API Key 仅保存在本地 `profile/harness-config.json`（`.gitignore` 已忽略），接口只返回掩码
- **18 个内置原生工具（进程内直接调用，无 MCP HTTP 往返）**：`shell_list` / `shell_add` / `shell_edit` / `shell_test` / `shell_basics` / `shell_exec` / `file_list` / `file_read` / `file_write` / `file_delete` / `file_download` / `file_upload` / `netstat_list` / `db_configs` / `db_query` / `plugin_list` / `plugin_exec` / `tunnel_list`
  - `shell_add` / `shell_edit` 支持新增/修改 Shell 配置（分组、代理、超时、备注、C2 Profile 等），直连 JDBC 仅管理员可用并校验 JDBC URL；`shell_test` 做连通测试并返回目标基础信息
  - `file_download` / `file_upload` 支持大文件自动分块（`bigFileDownload` / `bigFileUpload`，块大小沿用 Shell 设置或参数覆盖）；本机路径仅允许 `tmp` / `output` / `GodzillaCache` 目录；`file_delete` 删除远程文件/目录并拒绝根目录
  - `db_query` 支持直连 JDBC（管理员）与 Payload 数据库
- **全部自动执行（去掉人工确认）**：`evaluatePolicy` 对所有工具统一返回 `auto`，默认 Profile 允许读写与命令执行；外部 MCP 默认策略同样为 `auto`，面板仅保留兼容选项
- **外接 MCP 客户端**：支持添加 SSE / Streamable HTTP MCP 服务器（自定义 Headers / Bearer Token），自动拉取工具、测试连通、刷新工具列表、按列表分组；工具以 `ext.<serverId>.<tool>` 统一暴露，可与原生工具混合调用
- **工具按需加载（省 Token）**：`search_tools`（支持 `query` / `serverId` / `listName`，带 query 时默认 `autoLoadTop=1` 自动加载首推工具 Schema）→ `load_tools`（精确加载，单次最多 4 个，活跃 Schema 上限 6 个）；系统提示词只注入紧凑工具目录，避免一次性塞入全部工具 Schema
- **Skill 技能库**：Markdown + YAML frontmatter（兼容 SKILL.md），存于 `profile/harness-skills/`，支持 always / manual 模式、启用/禁用、导入 Markdown；内置 4 个示例技能（环境巡检 / 端口排查 / Web 日志排查 / 数据库只读核查）
- **后端接口**：`/api/harness/meta`、`/api/harness/llm-config`（测试 / 拉取模型）、`/api/harness/runs`（SSE + abort）、`/api/harness/mcp-clients/*`、`/api/harness/mcp-lists`、`/api/harness/tools`、`/api/harness/skills/*`、`/api/harness/sessions/*`

### 3.1.9.1（2026-12-15）

- **Web UI 无头模式（新）**：`java -jar gsl5.jar web [port] [bindHost]` 启动内嵌 Undertow HTTP + WebSocket 服务（默认 `127.0.0.1:8088`），浏览器操作全部功能；Vue3 + TypeScript + Vite 前端源码在 `web-ui/`，构建产物打包进 `src/data/web`
  - **鉴权**：账号密码登录（`config.yaml` 的 `web.users` / `auth.users`，或环境变量 `GSL5_WEB_ADMIN_USER` / `GSL5_WEB_ADMIN_PASS`），JWT 会话（`session_ttl_minutes` 默认 720 分钟）；登录失败锁定（默认 300 秒窗口 20 次失败锁 60 秒）；支持改密 / 解锁 / 登出
  - **前端功能页**：主桌面、Shell 管理（增删改查/分组/测试/分享导入 `gsl5://`）、WebShell 生成、交互终端（xterm + WebSocket）、文件管理（流式上传/下载、Monaco 编辑器在线编辑、远程下载、执行）、数据库（连接配置/测试/SQL 模板/结果表）、插件管理、C2 Profile 管理、隧道管理、MCP 管理、操作审计 / 异步任务、存活扫描、Netstat、设置与界面效果
  - **后端 API**：`/api/health`、`/api/auth/*`（login/logout/me/policy/unlock/password）、`/api/shells/*`（列表、增删改、测试、批量测试、命令执行、文件读写/上传/下载/执行、数据库、WebShell 生成、分享链接）、`/api/groups`、`/ws`（终端与事件推送）、隧道与审计接口
  - **插件驱动**：`WebPluginRegistry` 反射驱动桌面插件（ClassLoader / EvalCode / ExecuteAssembly / MemoryShell / PortScan / PostExploit / ShellcodeLoader / Zip 等）
  - **配置项**：`web.bind` / `port` / `jwt_secret` / `session_ttl_minutes` / `shell_idle_ttl_minutes` / `max_upload_mb` / `login_max_failures` / `login_window_seconds` / `login_lock_seconds` / `cors_origin` / `cookie_secure` / `trust_proxy` / `static_dir` / `users`，环境变量 `GSL5_WEB_*`
- **登录页风格切换 + 自定义登录页**：默认登录页改为 RuoYi 风格（`LoginView` → `login/RuoYiLogin.vue`），另内置 JeecgBoot 风格与原版天融信 VPN 风格（`login/JeecgLogin.vue` / `login/TopSecLogin.vue`）；登录后顶部菜单新增 **页面切换**（`PageSwitchDialog`），可随时切换内置风格并立即查看当前生效项（下次退出登录 / 刷新登录页生效）
  - **自定义登录页 ZIP**：上传 ZIP（`index.html` 可位于根目录或唯一子目录，可带 css/js/图片）→ 解压到运行目录 `web-pages/<名称>/` → 自动切换，通过 `/custom-page/<名称>/...` 以 iframe 方式嵌入登录页；HTML 响应自动注入 `/custom-login-bridge.js`，捕获表单提交 / `fetch` / XHR 的 login 请求并由父页面代调 `/api/auth/login`，登录成功由父页面 `/api/auth/me` 复核后进入主界面；页面也可调用 `window.GSL5.login(username, password)`；登录页切换 / 上传 / 删除仅管理员可操作
  - **内置 5 个站点风格登录页（新）**：奇安信 网神运维安全管理系统 / 明御 APT 攻击预警平台 / 绿盟 NF 防火墙 / 帆软 数据决策系统 / HoYoverse 账号登录（共 8 种内置风格），均带各自 favicon；修复登录后标签页标题被重置、主站 favicon 缺失问题
  - **登录页安全**：自定义/内置 iframe 启用 `sandbox="allow-scripts allow-forms"` + 自定义页响应 `Content-Security-Policy: sandbox`，登录凭据仅在父页面提交，`custom-login-bridge.js` 不再接触真实 JWT（只回传用户名/角色）；bridge 仅拦截同源 login 端点；内置登录页表单强制 `method=post onsubmit=return false`；`X-Frame-Options` 仅对 `/custom-page/` 与 `/builtin-login/` 为 `SAMEORIGIN`，其余 `DENY`
  - 新增后端 `PageThemeService` + `PageThemeApi`（`GET /api/pages`、`POST /api/pages/login-style`、`/api/pages/custom/upload|switch|delete`），`/api/auth/policy` 返回 `loginStyle` / `customPage`；`X-Frame-Options` 按路径区分：仅 `/custom-page/` 与 `/builtin-login/` 为 `SAMEORIGIN`，其余 `DENY`
- **安全加固（Web / 认证）**：JWT 增加密码版本 `pv`（修改密码立即吊销旧 token）、PBKDF2 12000→600000 次并在登录时自动升级旧 hash、密码最小 8 位、登录失败按账号+IP 双维度限速、未知用户登录时间对齐防枚举；shellId 前后空白绕过 DirectJDBC 管理员校验已修复（规范 shellId 校验）；DirectJDBC SQLite 禁止 `ATTACH/DETACH/PRAGMA/VACUUM/load_extension` 与多语句执行；异步任务与 WebSocket 事件按 owner/admin 隔离且不再广播任务结果；隧道非回环监听需管理员权限且按属主管理；`ShellSession` 类注入缓存改用 SHA-256 版本 key；`ClassLoader` 禁止保留类名；审计日志仅管理员可读且参数脱敏增强；`/api/settings` 不再返回 TLS 私钥/证书；`MemoryShell`/`ZipCompress`/`ShellcodeLoader` 参数与超时校验
- **MCP**：新增 SSE/Streamable HTTP 传输选择（写 Claude / Codex 配置时可指定 `sse` 或 `http`）与禁用工具列表 `mcp.disabled.tools`；移除 Host 头白名单校验（公网 EIP / 域名直连不再报 403 `HOST_NOT_ALLOWED`）
- **构建**：新增 `build.ps1` 一键构建（先 `npm run build` 生成前端到 `src/data/web`，再编译 Java 源码并覆盖打包到 `out/artifacts/gsl5_jar/gsl5.jar`；支持 `-SkipFrontend` / `-CompileOnly`）
- **仓库迁移**：仓库与检查更新地址迁移至 `https://github.com/kali789123/GodzillaSuper`
- 其余能力与 3.1.8.2 一致（potato_tool 11 种土豆 / 进程内 mimikatz + LSA 保护回退 / BOF / 反射 DLL / MemCredScan / MCP 分块下载）

### 3.1.8.2（2026-12-03）

- **体积**：87MB → 74MB（仅去掉 jar 根目录重复的 `qqwry.ipdb`；`org/sqlite/native` 各平台原生库全部保留）
- **potato_tool 提权插件（新）**：11 种土豆合并为一个入口，自动尝试顺序 EfsPotato → DeadPotato → GodPotato → SigmaPotato → SharpEfsPotato → PrintSpoofer → JuicyPotatoNG → CoercedPotato → PetitPotam → BadPotato → SweetPotato → 柠檬；PrintSpoofer / JuicyPotatoNG / CoercedPotato 由源码编译并支持内存注入（不落 exe）
- **进程内 mimikatz（新）**：`MimikatzInProc` 反射映射 powerkatz，令牌来源按 GodPotato → SharpEfsPotato(EFSRPC) → Spooler(MS-RPRN 复刻) → PrintNotify → SweetPotato 降级；MS-RPRN 以 PrintSpoofer 同源 MIDL 桩编成可内存映射的 `GslnRprn.dll`；powerkatz 升级到 2024-05 构建并兼容 `entrypoint` 导出
- **LSA 保护处理**：运行前检测 RunAsPPL / RunAsPPLBoot / LsaCfgFlags / Credential Guard / HVCI 并实测 lsass 句柄；受保护且命令含 `sekurlsa::` 时自动追加 `lsadump::sam / cache / secrets`，运行后出现 `kuhl_m_sekurlsa_acquireLSA` 同样自动回退
- **BOF 加载器 `BofLoader.dll`（新）**：x64 / x86 COFF 解析（IAT 槽、addend 重定位、DLL$函数符号、`_go`/`__chkstk`），Beacon API 垫片（Output/Printf/Data*/Format*/IsAdmin/VirtualAlloc 等）；「BOF」页按需 include，参数支持 `类型:值`（s/w/i/h/b）
- **反射 DLL 页（新）**：potato_tool 第三个页签，原生 DLL 手工映射 + DllMain + 可选导出（含 `ReflectiveLoader` 三参）或 .NET `Assembly.Load` + 入口点/`类型.方法`，控制台输出回显
- **MCP 大文件下载**：`file_download_local` 超过 `onceBigFileDownloadByteNum` 自动分块、按 `bigFileDownloadThreadNum` 并行（上限 16），每块重试、进度事件、末尾完整性校验；支持 `async=true`
- **Java 内存凭据扫描 `MemCredScan`（新）**：Java 载荷插件，`HotSpotDiagnosticMXBean.dumpHeap` 后用 ISO-8859-1 与 UTF-16LE 双通道流式扫描，覆盖 JDBC/Redis/Mongo/MySQL/Postgres URI、password/token/secret/api key、AKIA、私钥头；输出按来源分块展示（`[n] 来源 / name / value`），默认脱敏、去重、上限 200 条，临时 hprof 用完即删；支持宽松模式与自定义正则
- **修**：`include` 同名类缓存导致目标端跑旧版本的问题——插件改用带版本号的 include key

- **MCP：Streamable HTTP 端点 `/mcp`**：单端点 JSON-RPC，兼容新老所有 MCP 客户端；`initialize` 回显客户端 `protocolVersion`（新版客户端不再因固定旧版本号中断握手）、返回 `Mcp-Session-Id`、notification 返回 202、GET 开 SSE 流、DELETE 结束会话。原 `/sse` + `/message` 原样保留
- **MCP：`plugin_invoke` 通用插件驱动**：反射实例化任意插件、设置输入字段、点击按钮、收集结果——所有未做 MCP 封装的插件（EvalCode / ExecuteAssembly / PortScan / EnumDatabaseConn / MemoryShell / BypassDisableFunctions 等）无需改插件即可被 AI 调用；另提供六个带干净 schema 的精选封装
- **MCP：异步任务**：`mcp_task_start` → `mcp_task_poll` / `mcp_task_list` / `mcp_task_cancel`，扫描、长耗时插件不再阻塞对话
- **MCP：内网横向工具包（以已控 shell 为跳板，流量不出网）**：`net_recon`（20 余项情报：网段/ARP/域控/Domain Admins/本机管理员/`cmdkey` 已存凭据/RDP 最近连接/WinRM/防火墙/杀软）→ `net_scan`（目标侧 TCP 扫描 + 服务指纹）→ `cred_spray`（SMB 口令喷洒，锁定感知）→ `pivot_exec`（smb / winrm / atexec / mssql / redis / ssh 多协议横向执行）→ `pivot_tool`（把 fscan 等工具投递到下一跳）。输出全部为结构化 YAML 并附 `_next` 建议
- **界面：自定义配色**：「界面效果」面板新增「自定义配色」区——表格 / 选中行 / 状态栏 / 运行日志 共 12 个色项，点色块即开取色器，「恢复默认配色」一键回退；**默认外观与仓库原版完全一致**
- **界面：「界面效果」独立为顶部一级菜单**，点击直达应用设置对应标签页
- **C# 载荷：SecurityManager `checkExec` 绕过**：部分加固目标（如强智 OA 的 `InitServlet`）安装 SM 拒绝 `ProcessBuilder.start()`，而该检查不在底层 `ProcessImpl.start()` 里；现反射调用后者，失败时回退普通 `start()`（`payload.dll` 同步更新）
- **新增 PolicyProbe 插件（C# 载荷）**：目标进程内读取 AppLocker / SRP / WDAC 策略并实测 cmd / powershell / cscript 等候选程序可执行性——命令执行报「管理员用策略规则限制了对…的访问」时用它定位哪些路径可用

### 3.1.8.1（2026-11-03）
- **内存马模板**：移除必挂的 `agent.jar`（`agent.javax` 的 `{code}` 占位符无任何实现，生成必报「内存马模板 Java 编译失败」）；新增 `tomcat.jar`（与 `spring.jar` 同款 agent 流程——编译产物替换进预置 agent 资源、整包随机化，`premain` / `agentmain` 双挂载，Valve 自注入）
- **PHP 超级终端**：修复「超级终端响应超时后命令执行卡死」——服务端 `start` 循环靠 `ignore_user_abort` 永生，看门狗既不落盘又自喂（`lastReadTime` 由循环自己刷新），客户端放弃后僵尸循环占满 FPM worker 与 session 文件锁，导致同 shell 的所有命令执行卡死；改为客户端轮询喂狗、停喂超 10 秒自动清理
- **PHP 数据库编码**：`dbCharset=Auto` 原样传给 `set_charset("Auto")` 导致连库失败，现单点归一为 `utf8`；顺带修复 `mysqliEx` 路径 `mysqli_set_charset` 缺连接参数（charset 从未生效）
- **生成对话框后缀 `.null`**：修复 4 个加密器（`TCP_RAW` / `MYSQL_GZIP` / `CSHARP_MSSQL_AES_RAW` / `JAVA_ORACLE_XOR_RAW`）因反编译重建把 `null` 关键字渲染成字符串 `"null"`，导致后缀下拉出现 `.null`
- **界面调优**：表格网格线、状态栏与 Aurora 渐变配色、Shell 状态栏显示备注标签
- **移除 NodeJS 载荷**：本次不随发布提供

### 3.1.8（2026-09-14）
- **JDK 6–17 全兼容**：下发到目标端的字节码全部降至 v50（`payload.classs`、全部 `modules/*.class`、全部插件 `.classs`），JDK 6 / 11 / 17 真机矩阵（真 Tomcat + 真 JSP + HTTP 联调）全部通过；目标端字符集按 `file.encoding` 自动对齐，不再依赖代码页猜测
- **达梦 / 人大金仓（新）**：内置达梦 DM8 与 KingbaseES V8 的 JDBC 驱动（均编译为 v50，JDK 6 起可用）、数据库类型、连接串与库表 SQL 模板；连接前自动探测目标端 classpath，缺驱动才按需上传。`db_list_types` 与 GUI 数据库下拉同步支持
  - 达梦：驱动 `dm.jdbc.driver.DmDriver`，连接串 `jdbc:dm://主机:端口[/库名]`，**默认端口 5236**
  - 金仓：驱动 `com.kingbase8.Driver`（旧版 `com.kingbase.Driver` 作为候选），连接串 `jdbc:kingbase8://主机:端口/库名`，**默认端口 54321**
  - 连接串格式与默认端口已对照达梦/金仓官方文档核实
- **PHP 载荷：禁用 exec 环境下的命令执行（新）**：目标 `disable_functions` 禁掉 `exec / passthru / system / shell_exec / popen / proc_open / putenv` 时，载荷转为 FastCGI 客户端连本机 php-fpm（自动发现 socket），通过 `PHP_ADMIN_VALUE` 注入 `sendmail_path` 触发 C 层 `popen` 执行命令，不依赖任何被禁函数、不落地
- **C# 载荷升级**：`payload.dll` 改写结构特征（原二进制会被按 GodZ 家族特征查杀）；新增 `payloadsrc/`（`NxJob.cs` / `NxTop.cs` / `LY.cs` + `build_payload.bat`）便于自行构建
- **界面**：新增后渗透插件中心（`PostExPluginHub`，按插件注解自动归类、卡片式切换）、全局色调遮罩（亮度 / 灰度，`UiToneOverlay`）、SVG 图标体系（38 个页签图标）；Shell 分组由 JTree 重构为 JList；文件选择 / 另存为 / 效果设置面板重构；启动模式对话框重写（去掉写死的默认路径与账号）
- **MCP 工具修复**：
  - `oplog_query` 等以 `[` 开头的输出此前被当作原始 JSON 直出，产生**非法响应并打断 SSE 连接**（客户端报 `MCP error -3`）
  - `file_search` 遇到目录列表中文件名为 null 的条目会抛 NPE 并被吞掉，导致**整个目录的搜索结果丢失**；同时改为真正的通配符（`*` / `?`）匹配
  - `functions.substring` 在空串 / 越界时执行 `substring(0,-1)` 崩溃，把真实错误盖成 `String index out of range: -1`
  - 无头模式下插件工具（NewCmd / Mimikatz / TH_TOOLS 等）因构造期创建 Swing 组件而全部报 `HeadlessException`，现已可在无头模式使用
- **MCP**：CLI 启动恢复自动写入 Claude Code / Codex 客户端配置；恢复 Mimikatz 免 frame 执行路径（共享内存加载 + PE→shellcode + 分片上传 + `evalFunc`），不再依赖 GUI
- **数据库**：目标端 UPDATE / DDL 的成功提示（`Query OK, N rows affected`）不再被当错误抛出，修复 update 型 SQL 全部报假失败；驱动加载改走 TCCL，兼容 JDK 16+ 模块强封装
- **JarLoader**：无头环境下大 jar 上传 NPE 修复；`jarmembuff://` 在 JDK 16+ 报 unknown protocol 修复
- **WebSocket 加密器**：模板中硬编码的 AES key 改为 `{secretKey}` 占位符
- 新增终端适配器 `ShellTerminalAdapter`；修复 `JavaAShell.include` 的 NPE；修复 `shell_create` 走 C2 分支时未替换模板占位符
- **C2 流量伪装容器链修复（png / gif / pdf，Java 与 C# 载荷均已实测通过）**：此前这几条链只有 Java 内存马能用，C# 载荷连接失败，且失败原因不止一个：
  - `c2.aspx` / `c2.ashx` 模板的**首次请求只加载载荷、不写响应**，客户端拿到空 body 直接报 `not a png/gif/pdf container`；现改为两个分支共用同一条响应出口，首次连接也返回合法容器
  - 三条链的客户端解压 / 解码循环**没有终止条件**，遇到截断或畸形的流会死循环占满一个 CPU 核；又因为解码方法是 `synchronized` 的，该线程会一直占住通道锁，导致后续请求全部阻塞（现象：只发出一个数据包、界面一直停在等待）。现加入无进展检测并抛出明确异常
  - C# 侧的容器编码器与 Java 不一致：`pdfEncode` 产出的是**裸 deflate**，缺 zlib 头与 Adler32，客户端与 PDF 阅读器都无法解析；`pngIdatChunk` 在输入为空时**不写 deflate 块**，产生的 zlib 流永远结束不了。两者均已补齐
  - `pdfEncode` 把 `out` 用作变量名（C# 保留字），生成的壳根本无法编译
- **C# 载荷对抗升级**：`payloadsrc/` 新增 `Native.cs` / `Etw.cs` / `Hwbp.cs` 并重写 `Amsi.cs` —— ETW 静默**先于** AMSI（先断遥测，再做有痕迹的动作）；AMSI 优先用 VEH + 硬件断点（Dr0）拦截，**不修改系统模块的任何字节**（避开"内存页与磁盘镜像不一致"这类取证），被拒时才降级为字节补丁；同时修复 x86 下 stdcall 补丁桩少弹栈的问题

- **Shell 多选一键分享**：「目标 → 分享链接（支持多选）」/ 右键「复制分享链接」把选中的多条 Shell 打包成一条 `gsl5://` 链接；导入端逐条还原并显示「共 N 条」。（此前多选导入本身可用，但「导入链接」菜单项的处理方法缺失、点了没反应，且右键「复制选中」复制的是单元格文本而非链接）
- **导入链接对话框**：「目标 → 导入链接」改为弹出输入框 —— 空白框粘贴链接、可一键从剪贴板填入、剪贴板已是链接时自动预填
- **界面响应性**：
  - 列表刷新改为「立即出列表 + 后台补算归属地」，刷新后**保持选中行与滚动位置**（原来整表重建会丢选中、跳回顶部）
  - 启动后台预热 IP 库；没有壁纸时表格不再走每格 alpha 合成的半透明包装
  - 长操作有等待光标反馈（新增 `BusyCursor`），避免用户以为没点上而重复点击
  - **主窗口开合动效（默认关闭）**：打开时展开、关闭时收起，两种样式 —— 绕竖轴 3D 旋转（近侧放大、远侧缩小变暗）/ 沿中缝对折；时长 60–900ms、延迟 0–2000ms 可调，在「配置 → 应用设置 → 界面效果 → 动效」开启并可点「预览」重播
  - 导入链接失败不再静默吞异常：剪贴板确实是 `gsl5://` 链接却解析/入库失败时会弹窗给出原因
- **快捷键**（主窗口聚焦时；弹出对话框时快捷键让路，`Enter` 归对话框的默认按钮）：
  - `Enter` **打开选中的 Shell —— 仅当恰好选中一条时生效**；多选状态下按 `Enter` 不会打开（会提示"一次只能开一条"），避免误开错的那条。双击某一行同样可以打开
  - `Delete` / `Backspace`（Enter 上方带 ← 的键）/ 小键盘 `Del`：**删除选中的 Shell，支持多选**，仍会弹确认框
  - `Ctrl+A` 全选 · `Ctrl+C` 复制分享链接（支持多选）· `Ctrl+V` 导入链接 · `Ctrl+F` 关键字过滤 · `Esc` 关闭右键菜单
  - 焦点在输入框里时全部快捷键不拦截（Backspace 正常删字符）
- **数据库**：连接编码不再把 `Auto`（shell 的默认值）原样传给目标端 —— 会解析成该 Shell 的实际编码，修复达梦/金仓/MySQL 等连库时因 `characterEncoding=Auto` 报错

### 3.1.7.1（2026-09-07）
- **生成窗口**：运行时 / 算法 / 后缀 / 混淆 / C2 模板集中在一个「生成」表单，不再连环弹窗
- **综合插件乱码修复**：界面中文恢复；RDP 改为本机 `reg` / `netsh` 命令，不再投放 `StartRdp.exe`
- 文件管理执行改为 `cmd.exe /c start`；按钮防连点
- aspx/ashx 生成只替换 stub 内密码密钥；asmx/soap 才替换包装层占位符
- ASPX 混淆不再插入会破坏编译的不可见字符
- MCP 补齐数据库工具（连接 / 库表 / 预览 / 执行 / 已存配置）
- `execCommand` 不再无脑重试；Mimikatz 仍走原来的 `runPe2`

### 3.1.7（2026-08-21）
- **C2 流量伪装容器链（新）**：新增 `pngidat` / `pdfstream` / `gifdata` 三个加密链，请求保持裸密文，响应伪装为结构合法的 PNG（密文藏 IDAT 图像数据区）/ PDF（FlateDecode 流 + 正确 xref 偏移）/ GIF（LZW 光栅）文件
- 随机图像尺寸、随机分块、随机陪衬 chunk（gAMA/tEXt），每个数据包形态不同
- 新增 `pngC2` / `pdfC2` / `gifC2` 三个 profile 模板（jar 内嵌，profile 目录缺失时启动自动生成）
- **MCP 免弹窗**：MCP 模式下所有 UI 弹窗转日志输出，异常堆栈直接返回给 AI 判断
- 修复 `shell_create` 指定 c2Profile 失败、`shell_add` 的 c2Profile 未持久化
- MCP CLI 桌面环境不再强制 headless（shell 操作可用），无显示环境仍自动 headless
- 修复 GUI 报错弹窗布局（还原 699x333 固定尺寸与父窗口居中）

- 修复发包后长连接不关闭：OkHttp 连接池 keep-alive 挂起（客户端最长 5 分钟）→ 每次请求完成立即断开 TCP

### 3.1.6（2026-08-19）
- **主界面中文口字修复**：内嵌 CJK 字体兜底，无中文字体环境（Linux/精简 JRE）自动回退，不再显示方框
- **JSP/JSPX 超级混淆解析错误修复**：十进制转义生成非法 XML 字符引用导致 JSP 无法解析，改为按码点输出
- 十六进制转义按 Unicode 码点输出（原按 UTF-8 字节 hex，CJK 字符错码点）
- **MCP 生成免弹窗**：`shell_create` 程序化选择处理器，不再弹出选择对话框；`obfuscation` 参数支持 6 变体（superObfuscation / superUnicode / superHex / superXml / superRandom / superDouble）
- 移除 RASP 绕过模块（不保证绕过，不再内置）
- 编码 Auto 自动探测（BOM/UTF-16/重音启发 + 方向回推）+ 文件查看乱码修复
- spring 内存马空 body 阻断正常请求空白页修复

### 3.1.5（2026-08-10）
- 修复 PHP 混淆乱码：模板生成/输出统一 UTF-8 编码（PhpConstInclude / PhpConstEval / PhpNone / Generate）
- 修复 DisplayName 中文乱码：PHP 全版本常量文件包含（include_once）、PHP 全版本常量解密绕过（eval）
- 连带修复 JSP/C# 处理器乱码：JSP/JSPX 超级混淆、无
- **MCP 插件工具**：`@McpTool` 注解机制，插件方法声明即被 MCP 扫描导入为工具（tools/list 自动列出、按 Shell 载荷类型分发）
  - `plugin_NewCmd_exec` 命令执行 · `plugin_NewCmd_info1` 获取信息1（Pillager 凭据收集：Chrome/IE/Wifi/WinSCP/Navicat/QQ）· `plugin_NewCmd_info2` 获取信息2（hunter/SharpHunter 内网信息：系统/进程/网络/AD）
  - `plugin_OaTools_proxy` OA 信息提取（8 目标）· `plugin_Useradd_adduser` 添加 Windows 用户 · `plugin_ClassLoader_run` 自定义 class 加载执行
  - `plugin_Mimikatz_run` 凭据提取 · `plugin_TH_TOOLS_exec` 提权框架（6 个 Potato）· `plugin_EfsPotato_run` EfsPotato 提权 · `plugin_ShellAvscanPlugin_scan` 杀软识别
- **全部内存加载**：info1/info2/Mimikatz 均 PE→shellcode 内存执行，无文件落盘（免杀软查杀）
- **TH_TOOLS 无 GUI 化**：大文件分片上传替代 GUI 组件，MCP 下完整支持提权链
- **shell_info 补全**：URL/主机名/用户/IP/OS/Webshell 路径/Shell 类型/AES Key + 系统关键信息
- 修复杀软识别名称乱码（isMessyCode 误判导致 GBK 破坏性转换）

### 3.1.4（2026-07-24）
- 菜单「赞助」改为「更新」，新增「检查更新」
- 点击检查 GitHub 最新 Release，不是最新版提示跳转下载
- 启动时自动静默检查，有新版才弹窗

### 3.1.3（2026-07-24）
- **MCP Bearer Token 鉴权**：`/sse` `/message` `/health` `/config` 全路由鉴权，非本机绑定无 Token 拒绝启动
- **CLI 自动写配置**：`java -jar gsl5.jar mcp` 启动后自动写入 Claude Code + Codex 配置（含 Authorization header）
- **CLI 显式 Token**：命令行直接打印完整 Bearer Token，无需去文件里找
- **Linux headless 修复**：无 GUI 环境不再报 Font NPE

### 3.1.2（2026-07-17）
- 命令回显修复、Shell 加载遮罩竞态修复
- JNI 自动加载、Win x64 DLL 内置

### 3.1.1（2026-07-17）
- PHP 免杀模板 0KB 修复

### 3.1.0（2026-07-15）
- NetCore 动态载荷 + 全局 MCP Claude/Codex 配置

---




## 核心特性

### 1. 运行模式
- **Web 无头模式（推荐 / 新）**：`java -jar gsl5.jar web [port] [bindHost]`，内嵌 Undertow HTTP + WebSocket 服务，浏览器打开 Vue3 Web UI 操作全部功能。默认 `127.0.0.1:8088`；无显示环境可加 `-Dgsl5.headless.mode=web` 让默认入口自动进入 Web 模式。内置 8 种登录页（RuoYi 默认 / JeecgBoot / 天融信 VPN / 奇安信 网神运维 / 明御 APT / 绿盟 NF / 帆软数据决策 / HoYoverse），顶部菜单「页面切换」可切换，管理员支持上传 ZIP 自定义登录页。
- **GUI 模式（默认桌面）**：图形化操作界面，启动时可选择数据源（见下表）。
- **MCP 无头模式**：`java -jar gsl5.jar mcp [port] [bindHost]`，内置 HTTP/SSE 服务，供 **Claude Desktop / Claude Code / Codex** 等 AI 助手远程调用全部功能。默认 **绑定 `0.0.0.0:9123`（全网卡）**，可指定网卡 IP / `127.0.0.1`。
- **右侧 AI 作战面板（AI Harness）**：Web UI 顶部「AI作战」按钮或 `Alt+I` 打开右侧抽屉，配置任意 OpenAI / Anthropic 兼容模型即可在浏览器内通过 ReAct 工具循环直接操作 18 个原生工具或外接 MCP 工具；全部工具与自动化操作自动执行，无需人工确认。模型配置与 API Key 仅存本地 `profile/harness-config.json`（已 gitignore）

### 2. 数据源与团队协作
启动时由 `StartupModeDialog` 选择数据源：

| 模式 | 说明 | 适用场景 |
|------|------|----------|
| **单机模式** | 本地 SQLite `data.db` | 个人使用 |
| **团队-远程 SQLite** | UNC 共享路径（如 `\\host\share\data.db`） | 小团队、内网共享 |
| **团队-PostgreSQL** | 远程 PG，多人共享 Shell 列表 + 操作审计 | 多人协作 |

- `core/Db.java`：SQLite 持久化层（`shell` / `shellEnv` / `plugin` / `seting` / `shellGroup` 五张表）
- `core/MigrateDb.java`：SQLite → PostgreSQL 一键迁移工具（`java -cp gsl5.jar;lib/postgresql-*.jar core.MigrateDb [host] [port] [db] [user] [pass]`）

### 3. Shell 全功能管理
集中管理 **JSP / ASPX / PHP / ASP / ASP.NET Core** 多类 WebShell：

- **文件管理**（`ShellFileManager`）：浏览目录、上传/下载、删除/复制/移动、改属性、大文件分片续传、从 URL 远程下载到目标
- **命令执行**（`NewCmd`）：Windows 走 `cmd /c`、Linux 走 `bash`，支持交互终端
- **数据库工具**：MySQL / Oracle / SQL Server / PostgreSQL / SQLite，执行 SQL、保存常用连接
- **批量连接测试、搜索、克隆、导入导出**（`gsl5://import?data=...` 链接共享配置）
- **NetCore 载荷**（`NetCoreDynamicPayload` + `NETCORE_AES_BASE64`）：面向 ASP.NET Core Middleware 的完整动态载荷（文件 / 命令 / SQL / 插件加载）

### 4. Shell 一键分享与批量检测
- **CV 分享（`gsl5://` 链接）**：主界面选中 Shell 按 `Ctrl+C`，URL / 密码 / 密钥 / 载荷 / 加密器 / 编码 / 请求头 / 代理 / 超时 / 备注 / C2Profile / 大文件参数 / 客户端证书 / 所属分组共 24 项配置打包（gzip + Base64URL）后自动复制到剪贴板
- **CV 导入**：收到链接后按 `Ctrl+V` 自动检测剪贴板并提示导入；也可菜单「目标 → 导入链接」手动粘贴。导入自动生成新 ID 避免与原库冲突、自动挂回原分组，支持一次导入多条
- **存活扫描**：菜单「攻击 → 存活扫描」批量检测当前分组内 Shell 存活状态；另有批量连接测试、搜索、克隆
- **客户端证书认证**：Shell 支持双向 TLS（客户端证书路径 + 证书密码），适配要求客户端证书的目标
- MCP 模式同样支持：`shell_export` / `shell_import` / `shell_batch_test`

### 5. 插件集

| 插件 | 平台 | 功能 |
|------|------|------|
| `TH_TOOLS` | Java / C# | Potato 系列提权（EfsPotato / BadPotato / GodPotato / SweetPotato）、Shellcode 注入、自定义 Payload |
| `Mimikatz` | 通用 | 凭据抓取 |
| `Useradd` | Java / C# / 通用 | 添加账号 |
| `OaTools` | Java / C# | 金蝶 / 致远 / 泛微 / 用友 / Weblogic / vCenter 等专项代理 |
| `ShellAvscan` | 通用 | 目标安全软件探测 |
| `McpService` | 通用（应用级） | 内置 MCP SSE + Streamable HTTP 服务；全局菜单入口，支持 Claude / Codex 一键写配置；含 `plugin_invoke` 通用驱动与内网横向工具包 |
| `PolicyProbe` | C# | 目标进程内读取 AppLocker / SRP / WDAC 策略并实测候选程序可执行性（命令被策略拦截时定位用） |
| NetCore 插件组 | .NET Core | RealCmd / PortScan / Zip / HttpProxy / EasySocks / EvalCode / ExecuteAssembly / ShellcodeLoader |

### 6. 现代化 UI 与审计
- FlatLaf 主题、壁纸管理器、透明度调节
- `OperationAuditLog` 全量操作审计：记录**谁、何时、做了什么**，团队模式下可经 `oplog_query` 查询

---

## 快速开始

### 0. 环境要求
- **Java**：JDK / JRE 8 或以上（开发机已验证 `1.8.0_431`）

### 1. 启动 Web 无头模式（浏览器操作）
```bash
java -jar gsl5.jar web                    # 默认 127.0.0.1:8088
java -jar gsl5.jar web 9090               # 自定义端口
java -jar gsl5.jar web 0.0.0.0:8088       # 绑定全网卡（建议置于 HTTPS 反代之后）
java -jar gsl5.jar web 0.0.0.0:8088 127.0.0.1  # 端口 + 绑定地址（顺序不限）
```
浏览器访问 `http://127.0.0.1:8088`，使用 `config.yaml` 中 `web.users`（或 `auth.users`）账号，或环境变量 `GSL5_WEB_ADMIN_USER` / `GSL5_WEB_ADMIN_PASS` 指定的账号登录。默认登录页为 RuoYi 风格，登录后顶部菜单「页面切换」可切换 8 种内置风格（含奇安信 / 明御 APT / 绿盟 NF / 帆软 / HoYoverse），管理员还可上传 ZIP 自定义登录页。登录后点击右上角 **AI作战**（`Alt+I`）打开右侧 AI 抽屉，在设置中填入模型 Base URL 与 API Key 即可使用 AI 自动化操控（配置仅保存在本地 `profile/`）。

### 2. 启动 GUI
```bash
java -jar bin/gsl5.jar
```
启动后选择数据源（单机 SQLite / 远程 SQLite / PostgreSQL），进入主界面。

### 3. 启动 MCP 无头模式（AI 操控）
```bash
java -jar bin/gsl5.jar mcp                 # 默认 0.0.0.0:9123
java -jar bin/gsl5.jar mcp 9999            # 自定义端口（仍绑 0.0.0.0）
java -jar bin/gsl5.jar mcp 9999 127.0.0.1  # 端口 + 绑定地址
java -jar bin/gsl5.jar mcp 0.0.0.0:9123    # host:port 写法
java -jar bin/gsl5.jar mcp 192.168.1.10:9123
```
然后在 Claude / Codex 的 MCP 配置中添加（详见 [MCP 服务](#mcp-服务ai-操控)）。

### 4. 下载预编译 Release
- **3.1.9.2（最新）**：右侧 AI 作战面板（AI Harness）+ 18 个原生工具（Shell 增删改/连通测试、文件删除、大文件分块上传/下载）+ 全部自动执行 + 外接 MCP / Skills / 会话持久化 — [Release](https://github.com/kali789123/GodzillaSuper/releases/tag/3.1.9.2) · [jar](https://github.com/kali789123/GodzillaSuper/releases/download/3.1.9.2/gsl5.jar)
- **3.1.9.1**：Web UI 无头模式（内嵌 Undertow Web 服务 + Vue3 前端，浏览器操作全部功能）+ MCP 移除 Host 白名单 + `build.ps1` 一键构建；包含 3.1.8.2 全部提权/凭据/BOF 能力 — [Release](https://github.com/kali789123/GodzillaSuper/releases/tag/3.1.9.1) · [jar](https://github.com/kali789123/GodzillaSuper/releases/download/3.1.9.1/gsl5.jar)
- **3.1.8.2**：potato_tool 全量土豆 + 进程内 mimikatz（通道链/LSA 保护回退）+ BOF 加载器（x64/x86）+ 反射 DLL 页 + MCP 大文件分块下载 + Java 内存凭据扫描；体积 87MB → 74MB（仅去掉重复 qqwry.ipdb，sqlite 平台原生库全部保留） — [Release](https://github.com/kali789123/GodzillaSuper/releases/tag/3.1.8.2) · [jar](https://github.com/kali789123/GodzillaSuper/releases/download/3.1.8.2/gsl5.jar)
- **3.1.8.1**：内存马 `tomcat.jar` + PHP 超级终端/数据库编码修复 + 生成后缀 `.null` 修复 + 界面调优（移除 NodeJS 载荷） — [Release](https://github.com/kali789123/GodzillaSuper/releases/tag/3.1.8.1) · [jar](https://github.com/kali789123/GodzillaSuper/releases/download/3.1.8.1/gsl5.jar)
- **3.1.8**：JDK 6–17 全兼容 + 达梦/人大金仓内置 + PHP 无 exec 命令执行 + C2 容器链（PNG/GIF/PDF）修复 + C# 载荷对抗升级 + 界面与快捷键改版 — [Release](https://github.com/kali789123/GodzillaSuper/releases/tag/3.1.8) · [jar](https://github.com/kali789123/GodzillaSuper/releases/download/3.1.8/gsl5.jar)
- **3.1.7.1**：生成窗口免弹窗 + 综合插件乱码修复 + 文件管理执行/防连点 + MCP 数据库工具 — [Release](https://github.com/kali789123/GodzillaSuper/releases/tag/3.1.7.1) · [jar](https://github.com/kali789123/GodzillaSuper/releases/download/3.1.7.1/gsl5.jar)
- **3.1.7**：C2 流量伪装容器链（PNG/PDF/GIF）+ MCP 免弹窗修复 + 报错弹窗布局修复 — [Release](https://github.com/kali789123/GodzillaSuper/releases/tag/3.1.7) · [jar](https://github.com/kali789123/GodzillaSuper/releases/download/3.1.7/gsl5.jar)
- **3.1.6**：口字修复 + 超级混淆解析错误修复 + MCP 生成免弹窗（obfuscation 6 变体）+ 移除 RASP — [Release](https://github.com/kali789123/GodzillaSuper/releases/tag/3.1.6) · [jar](https://github.com/kali789123/GodzillaSuper/releases/download/3.1.6/gsl5.jar)
- **3.1.5**：PHP 混淆乱码修复 + MCP 插件工具（`@McpTool` 10 个工具，全部内存加载）+ shell_info 补全— [Release](https://github.com/kali789123/GodzillaSuper/releases/tag/3.1.5) · [jar](https://github.com/kali789123/GodzillaSuper/releases/download/3.1.5/gsl5.jar)
- **3.1.4**：检查更新 + 菜单优化 — [Release](https://github.com/kali789123/GodzillaSuper/releases/tag/3.1.4) · [jar](https://github.com/kali789123/GodzillaSuper/releases/download/3.1.4/gsl5.jar)
- **3.1.3**：MCP Token 鉴权 + CLI 自动写配置 + Linux headless 修复 — [Release](https://github.com/kali789123/GodzillaSuper/releases/tag/3.1.3) · [jar](https://github.com/kali789123/GodzillaSuper/releases/download/3.1.3/gsl5.jar)
- **3.1.2**：命令回显修复 + JNI 自动加载 — [Release](https://github.com/kali789123/GodzillaSuper/releases/tag/3.1.2) · [jar](https://github.com/kali789123/GodzillaSuper/releases/download/3.1.2/gsl5.jar)
- **3.1.1**：PHP 免杀 0KB 修复 — [Release](https://github.com/kali789123/GodzillaSuper/releases/tag/3.1.1) · [jar](https://github.com/kali789123/GodzillaSuper/releases/download/3.1.1/gsl5.jar)
- **3.1.0**：NetCore + 全局 MCP — [Release](https://github.com/kali789123/GodzillaSuper/releases/tag/3.1.0) · [jar](https://github.com/kali789123/GodzillaSuper/releases/download/3.1.0/gsl5.jar)

---

## AI 作战面板（AI Harness）

Web UI 右侧通用抽屉里集成的本地 AI 智能体：在浏览器内直接让 LLM 通过工具调用操作 GSL5（不依赖外部 Claude / Codex 客户端），也可统一管理外接 MCP 服务器。

### 打开方式
- 顶部菜单栏右侧 **AI作战** 按钮，或快捷键 `Alt+I` / `Ctrl+Shift+A`
- 工作区一键发送到 AI：终端选中内容 / 最近 30 行输出、命令窗口选中输出 / 最近 3 条命令、文件内容 / 选中片段 / 文件路径

### 模型配置
- 支持 **OpenAI 协议** 与 **Anthropic 协议** 的兼容服务；面板内置预设：OpenAI、DeepSeek、OpenRouter、硅基流动、通义千问、智谱 GLM、Kimi、Gemini、Ollama 本地
- 支持测试连接、拉取远程模型列表、设置 `maxTokens`
- 配置与 API Key 保存在运行目录 `profile/harness-config.json`（`.gitignore` 已忽略，**不会提交到仓库**）；接口只返回掩码后的 Key

### 内置原生工具（18 个，进程内直接调用）
| 分类 | 工具 | 说明 |
|------|------|------|
| Shell | `shell_list` / `shell_add` / `shell_edit` / `shell_test` / `shell_basics` / `shell_exec` | 列表、新增/编辑配置（URL、密码/密钥、Payload、加密器、编码、Headers、代理、超时、分组、C2 Profile 等）、连通测试、基础信息、命令执行；直连 JDBC 仅管理员可用 |
| 文件 | `file_list` / `file_read` / `file_write` / `file_delete` / `file_download` / `file_upload` | 列目录、在线读取（≤2MB）、写入/覆盖、删除文件或目录（拒绝根目录）、下载到本机 `tmp/output/GodzillaCache`、从本机或 Base64/文本上传；大文件自动分块（`bigFileDownload` / `bigFileUpload`）；本机路径仅允许 `tmp` / `output` / `GodzillaCache` |
| 网络 | `netstat_list` | 解析 `/proc/net`，兼容 Windows `netstat -an` |
| 数据库 | `db_configs` / `db_query` | 列出已保存数据库配置、执行查询/更新（支持直连 JDBC，管理员） |
| 插件/隧道 | `plugin_list` / `plugin_exec` / `tunnel_list` | 列出并执行 Web 插件工具、查看隧道列表 |

> 提交与执行策略：全部工具与自动化操作统一 **自动执行**（移除人工确认门禁），默认 Profile 允许读写与命令执行。

### 工具按需加载（省 Token）
为避免一次性把所有工具 Schema 注入上下文，采用两阶段发现：
1. `search_tools(query, serverId, listName, limit, offset, autoLoadTop)`：按名称/描述检索；带 `query` 时默认 `autoLoadTop=1` 自动加载最匹配工具 Schema，下一轮可直接调用
2. `load_tools(tools=[...])`：按精确工具名加载 Schema，单次最多 4 个，活跃上限 6 个

### 外接 MCP 客户端
- 支持 **SSE** 与 **Streamable HTTP** 两种传输，可配置自定义 Headers / Bearer Token
- 自动拉取工具列表，支持测试连通、刷新、启用/禁用、按「列表」分组
- 工具以 `ext.<serverId>.<tool>` 命名与原生工具一起参与检索和调用
- 外接 MCP 凭据仅保存在本地 `profile/harness-config.json`

### Skills 与会话
- Skills：Markdown + YAML frontmatter（兼容 SKILL.md），存于 `profile/harness-skills/`；支持 `always`（每次自动注入）与 `manual` 模式、启用/禁用、导入 Markdown；内置 4 个示例技能
- 会话：自动保存到 `profile/harness-sessions/<id>.json`，支持多会话切换、重命名/删除、中止运行；SSE 实时推送思考过程、工具调用与 Token 统计

### 后端接口
- `GET /api/harness/meta`、`PUT /api/harness/llm-config`、`POST /api/harness/llm-config/test`、`POST /api/harness/llm-config/models`
- `POST /api/harness/runs`（SSE 输出）、`POST /api/harness/runs/{runId}/abort`
- `/api/harness/mcp-clients*`、`/api/harness/mcp-lists`、`/api/harness/tools`、`/api/harness/skills*`、`/api/harness/sessions*`

---

## 使用指南

> 以下为 **GUI 模式**的日常操作流程。AI / MCP 操控见下一节 [MCP 服务](#mcp-服务ai-操控)。

### 添加与连接 Shell

主界面左侧为 **Shell 分组树**，右侧为操作区。菜单 / 右键分组 → **添加 Shell**，填写配置（字段对应 `data.db` 的 `shell` 表）：

| 字段 | 说明 |
|------|------|
| URL | WebShell 地址 |
| 密码 / 密钥（secretKey） | 通信密钥 |
| Payload | `JavaDynamicPayload` / `CSharpPayload` / `PhpPayload` / `NetCoreDynamicPayload` 等，需与目标服务端匹配 |
| 加密（cryption） | `JAVA_AES_BASE64` / `JAVA_C2` / `PHP_XOR` / `CSHARP_AES_BASE64` / `NETCORE_AES_BASE64` 等 |
| 编码（encoding） | 目标控制台编码。MCP 连接时自动从 DB 带入；为空/`auto` 时用 `chcp`/`locale` 自动检测并写回（Windows 多为 GBK，Linux 多为 UTF-8）；也可 `shell_detect_encoding` |
| 请求头 / 左右标志（reqLeft / reqRight） | 自定义请求体包裹方式 |
| 代理 / 超时 | `proxyType/Host/Port`、`connTimeout`、`readTimeout` |
| 备注 / 笔记 | `remark`、`note` |

保存后双击或右键 **连接**；支持 **测试连接**、**批量测试**、**搜索**、**克隆**、**导入 / 导出**（`gsl5://import?data=...` 链接共享配置）。

### 主要操作标签

选中已连接的 Shell 后，右侧切换标签：

- **NewCmd** —— 命令执行。Windows 走 `cmd /c`、Linux 走 `bash`。
- **ShellFileManager** —— 文件管理：浏览、上传 / 下载、删除、复制、移动、改属性、大文件分片续传、从 URL 远程下载到目标。
- **数据库** —— 配置目标库（MySQL / Oracle / SQL Server / PostgreSQL / SQLite）→ 执行 SQL、管理连接配置。
- **插件** —— 右键 Shell → 插件 → 选择功能模块。

### Shell 分享（gsl5:// 链接）

1. **导出**：主界面选中 Shell（可多选）→ 按 `Ctrl+C` → 分享链接自动复制到剪贴板，提示「链接已复制，可发送给他人通过 Ctrl+V 导入」
2. **分享**：把链接发给同事（微信 / QQ / 聊天工具均可）
3. **导入**：对方打开 GSL5 后按 `Ctrl+V`（自动检测剪贴板并提示），或菜单「目标 → 导入链接」粘贴 → 确认即一键入库

- 链接内含 Shell 完整配置（URL、密码、密钥、载荷、加密器、编码、请求头、代理、超时、备注、C2Profile、大文件参数、客户端证书、所属分组，共 24 项），gzip + Base64URL 编码
- 导入自动生成新 ID（不与原库冲突）、自动挂回原分组，支持一次导入多条 Shell
- MCP 模式同样支持：`shell_export` / `shell_import`（自动回连测试）
- ⚠️ 链接内含密码与密钥，请仅分享给可信人员

### 提权与后渗透插件

- **TH_TOOLS** —— Potato 系列提权（EfsPotato / BadPotato / GodPotato / SweetPotato）、Shellcode 注入、自定义 Payload
- **Mimikatz** 凭据抓取 ｜ **Useradd** 添加账号 ｜ **ShellAvscan** 探测目标安全软件
- **OaTools** —— 金蝶 / 致远 / 泛微 / 用友 / Weblogic / vCenter 等专项代理

### NetCore 载荷（ASP.NET Core）

面向 **ASP.NET Core Middleware** 的完整动态载荷（不是传统 aspx）：

| 类型 | 名称 |
|------|------|
| Payload | `NetCoreDynamicPayload` |
| Cryption | `NETCORE_AES_BASE64` |
| 入口 | ASP.NET Core Middleware（`.cs`） |

**能力**（`payload_core.dll` / 类名 `LY`）：会话 `test`/`close`、基础信息、文件管理、命令执行、SQL（目标进程需已加载对应 DbProviderFactory）、插件 `include` 加载。

**插件**（`src/shells/plugins/netcore/`）：RealCmd / SuperTerminal / PortScan / Zip / HttpProxy / EasySocksProxy / InlineExecuteAssembly / EvalCode / ShellcodeLoader（Windows）。未移植强依赖 System.Web / 域提权的 MemoryShell、Potato 等。

**使用步骤**：
1. 生成：Payload=`NetCoreDynamicPayload`，加密器=`NETCORE_AES_BASE64`
2. 将生成的 Middleware 放入 ASP.NET Core 项目：`app.UseMiddleware<GslCoreShellMiddleware>();`
3. 添加 Shell，密码密钥一致后连接
4. 打开 Shell 后插件页可见 NetCore 功能

源码说明见 `src/shells/cryptions/netcore/README.md`。

### 团队协作（PostgreSQL 模式）

启动选 "团队-PostgreSQL" → 多人共享同一 Shell 列表 → 所有操作自动写入审计日志（MCP 可经 `oplog_query` 查询；GUI 经操作审计面板查看）。从单机迁到团队库可用 `MigrateDb` 一键迁移。

---

## MCP 服务（AI 操控）

### 入口与绑定
- **GUI**：菜单 **配置 → MCP 服务**（若无配置菜单则 fallback 到插件菜单）。面板约 780×520，支持绑定地址 / 端口 / 启动 / 停止。
- **CLI**：`java -jar gsl5.jar mcp [port] [bindHost]`，也支持 `host:port` 写法。
- **默认绑定**：`0.0.0.0:9123`（全网卡）；可改为 `127.0.0.1` 或指定网卡 IP。
- 启动后日志类似：`[MCP] 服务已启动 bind=0.0.0.0:9123`，并提供可访问 URL 列表。

### 一键写入 Claude / Codex 配置
GUI 面板第二行：
| 按钮 | 写入目标 |
|------|----------|
| **写入全部配置** | Claude Code + Claude Desktop + Codex |
| **写入 Claude** | `~/.claude/mcp.json`、项目 `mcp.json` / `.mcp.json`、Claude Desktop `claude_desktop_config.json` |
| **写入 Codex** | `~/.codex/config.toml` → `[mcp_servers.gsl5]` |

也可经 MCP 工具 `mcp_config`：`client=claude|codex|all`，`write=true`，可选 `host` / `outputPath`。

### Claude 配置示例
```json
{
  "mcpServers": {
    "gsl5": {
      "type": "sse",
      "url": "http://127.0.0.1:9123/sse"
    }
  }
}
```

### Codex 配置示例
```toml
[mcp_servers.gsl5]
type = "sse"
url = "http://127.0.0.1:9123/sse"
```

### Streamable HTTP（推荐，新版客户端）
单端点 `http://<host>:9123/mcp`，同时接受 `application/json` 与 `text/event-stream` 响应；Claude Code 等支持 `http` 类型的客户端可直接填：
```json
{
  "mcpServers": {
    "gsl5": {
      "type": "http",
      "url": "http://127.0.0.1:9123/mcp"
    }
  }
}
```
鉴权与 `/sse` 相同（`Authorization: Bearer <token>`）。`/sse` 端点继续保留，老客户端无需改动。

### Encoding 自检
连接 / 执行时自动处理远程控制台编码：
1. 显式 `encoding` 参数 → 强制使用
2. `auto` 或 DB 为空 → 探测（`chcp` / `locale`）并写回 DB
3. DB 已有值 → 使用 DB 值，并做冷连接校验
4. 缓存命中不重复探测（`auto` / `shell_detect_encoding`）

可用工具 `shell_detect_encoding` 主动探测并写回。

### 可用工具（以源码 `McpService.java` 为准）

| 分类 | 工具 | 说明 |
|------|------|------|
| **Shell 管理** | `shell_list` | 列出所有 Shell（可按分组过滤） |
| | `shell_get` | 获取单个 Shell 完整配置 |
| | `shell_add` / `shell_edit` / `shell_delete` | 增 / 改 / 删 Shell |
| | `shell_clone` | 克隆 Shell |
| | `shell_backup` | 备份 Shell 列表 |
| **查询 / 批量** | `shell_count` | 按分组统计 |
| | `shell_search` | 关键词搜索 |
| | `shell_batch_test` | 批量测试连接 |
| **远程探测** | `shell_info` | 远程系统信息（OS / 用户 / 目录） |
| | `shell_test` | 测试单条连接 |
| | `shell_detect_encoding` | 探测远程控制台编码并写回 DB |
| | `process_list` | 列出进程 |
| | `net_info` | 网络连接信息 |
| **命令执行** | `shell_exec` | 执行系统命令（`encoding` 支持 GBK/UTF-8/`auto`） |
| **文件操作** | `file_list` | 列目录 |
| | `file_read` | 读文件（自动判断文本 / 二进制） |
| | `file_search` / `file_roots` | 按名搜索 / 列文件系统根目录 |
| | `file_upload_local` / `file_download_local` | 本机路径直传 / 直存（不经 AI 中转） |
| | `file_delete` / `file_copy` / `file_move` | 删 / 复制 / 移动 |
| | `file_mkdir` / `file_attr` | 建目录 / 设属性（权限 / 时间戳） |
| | `file_remote_down` | 从 URL 远程下载到目标 |
| **数据库** | `db_exec` | 执行 SQL |
| | `db_list_types` / `db_configs` | 列支持的库类型 / 管理连接配置 |
| **Payload / 生成** | `payload_list` | 列出所有载荷与加密器（含 NetCore） |
| | `shell_create` | 生成 Shell 文件（可指定 `cryption`、`genFile`、`c2Profile`、`obfuscation`） |
| | `c2profile_list` / `c2profile_get` | 列出 / 获取 C2 配置 |
| **环境** | `shell_env` | 读取 / 设置 Shell 环境变量 |
| **导入导出** | `shell_export` / `shell_import` | 导出 / 导入（`gsl5://` 链接） |
| **设置** | `settings_get` / `settings_set` | 读 / 改应用设置 |
| **配置** | `config_read` / `config_write` | 读 / 写 `config.yaml` |
| **MCP 管理** | `mcp_status` | 服务状态（绑定地址 / 可访问 URL） |
| | `mcp_config` | 生成 / 写入 Claude 或 Codex 配置（`client`/`write`/`host`） |
| **插件驱动** | `plugin_invoke` | 通用插件驱动：反射实例化任意插件、设字段、点按钮、收结果（覆盖所有无 MCP 封装的插件） |
| | `plugin_evalcode` | 目标端执行 Java / PHP 代码 |
| | `plugin_execassembly` | C# / NetCore 内存加载执行本地 .NET 程序集 |
| | `plugin_portscan` / `plugin_enumdbconn` | 目标侧端口扫描 / 枚举应用数据库连接 |
| | `plugin_memshell_inject` | 注入 Godzilla 内存马（会污染容器，谨慎） |
| | `plugin_bypass_df` | PHP `disable_functions` 绕过（mem / env / fpm / amc） |
| **内网横向** | `net_recon` | 经 shell 采集情报（网段 / ARP / 域 / 管理员 / 已存凭据 / RDP / 防火墙 / 杀软） |
| | `net_scan` | 从 shell 主机发起扫描（TCP / 存活 + 服务指纹） |
| | `cred_spray` | SMB 口令喷洒（锁定感知，返回有效凭据对） |
| | `pivot_exec` | 横向执行：`smb` / `winrm` / `atexec` / `mssql` / `redis` / `ssh` |
| | `pivot_tool` | 把本机工具（fscan 等）投递到目标并返回运行模板 |
| **异步任务** | `mcp_task_start` / `mcp_task_poll` / `mcp_task_list` / `mcp_task_cancel` | 后台运行任意工具，立即返回 `taskId`；适合扫描与长耗时操作 |
| **审计** | `oplog_query` | 查询团队操作日志 |

> `shell_create` 的 `obfuscation` 参数默认 `default`（不启用增强）；传其它值会写入 `godMode` 设置，启用增强传输模式。C2 模板可通过 `c2profile_list` 查询，指定 `c2Profile` 参数可避免弹 UI 选择框。

### 典型工作流
```
1. 启动 GSL5 MCP 服务（GUI 面板或 mcp 无头）
2. 写入 Claude / Codex 配置并连接 SSE
3. shell_list / shell_detect_encoding → 查看 Shell 并校正编码
4. shell_exec          → 在目标执行命令
5. file_list/file_read → 浏览、读取文件
6. db_exec             → 查询数据库
7. oplog_query         → 回溯操作审计
```

---

## 配置文件

运行时读取/写入的文件（位于运行目录，非源码仓库内容）：

| 文件 | 说明 |
|------|------|
| `data.db` | SQLite 数据库，存储 Shell 配置 / 插件 / 环境变量 / 设置 / 分组 |
| `config.yaml` | 运行配置（MCP 端口、认证、团队 PG 连接等） |

`config.yaml` 结构示例（**请替换为你的真实连接信息**）：
```yaml
web:                      # Web UI（java -jar gsl5.jar web）
  bind: 127.0.0.1
  port: 8088
  users:
    admin: <your-password>
  max_upload_mb: 100
  session_ttl_minutes: 720
server:
  port: 9123              # MCP HTTP 服务端口
  auth:
    enable: false         # 是否启用 MCP 认证
    password: ""
mcp:
  enable: true            # 是否启动 MCP 服务
database:                 # 团队 PostgreSQL（仅团队模式使用）
  host: 127.0.0.1
  port: 5432
  database: gsl5
  username: gsl5
  password: <your-password>
```

---

## 编译与构建

### 源码与 Release 对应（tag）

每个 Release 对应一个 tag（`3.1.5` / `3.1.4` / `3.1.3` …），tag 指向该版本发布时的源码。要打包某个版本的 jar，先切到对应 tag：

```bash
git checkout 3.1.5    # 切到 3.1.5 发布源码，按下文步骤编译打包
git checkout main     # 回到最新开发源码
```

> ⚠️ 源码默认 **GBK** 编码（`McpService.java` 为 UTF-8）。编辑 GBK 文件时避免用会重编码为 UTF-8 的工具，纯 ASCII 改动建议用 `sed`。

```bash
# 1) 编译核心源码（GBK）
javac -encoding GBK -cp "lib/*;bin/*" -d out/production/gsl5 \
  src/core/**/*.java src/shells/**/*.java src/util/**/*.java

# 2) 编译 MCP 服务（UTF-8，依赖已编译的核心）
javac -encoding UTF-8 -cp "lib/*;bin/*;out/production/gsl5" \
  -d out/production/gsl5 src/shells/plugins/generic/McpService.java

# 3) 打包
cd out/production/gsl5 && jar cf gsl5.jar *
```

**更新已有 jar 中的单个 class**（免重新打包）：
```bash
jar uf out/artifacts/gsl5_jar/gsl5.jar shells/plugins/generic/McpService.class
```

构建产物输出到 `out/production/gsl5/`（class）与 `out/artifacts/gsl5_jar/gsl5.jar`（jar）。`lib/`（ASM、PostgreSQL、Undertow 等）与 `bin/`（okhttp、kotlin-stdlib 等）依赖需自行准备。

**一键构建（推荐，含 Web UI 前端）**：
```powershell
.uild.ps1                 # 先 npm run build 生成 web-ui → src/data/web，再编译并打包 jar
.uild.ps1 -SkipFrontend   # 跳过前端构建（沿用 src/data/web 现有产物）
.uild.ps1 -CompileOnly    # 只编译 Java，不打包 jar
```

---

## 常见问题

**Q：MCP 连接失败？**
A：检查绑定地址与端口（默认 `0.0.0.0:9123`）是否被占用、防火墙是否放行；确认 Claude / Codex 配置的 URL 与实际可访问地址一致。本机客户端可用 `127.0.0.1`，跨机需写网卡 IP 并用 `mcp_config`/`写入配置` 生成对应 URL。

**Q：Shell 连接超时？**
A：检查目标 URL 是否可达，Payload / 加密方式是否与目标服务端匹配。

**Q：中文乱码？**
A：目标输出默认 GBK（Windows）/ UTF-8（Linux），可在 Shell 配置中设置 `encoding`，或用 MCP `shell_detect_encoding` / `encoding=auto` 自动探测写回。

**Q：NetCore 载荷怎么用？**
A：生成时选 `NetCoreDynamicPayload` + `NETCORE_AES_BASE64`，把 Middleware `.cs` 挂进 ASP.NET Core 管道（`UseMiddleware`），不是上传 aspx。纯文件上传默认不能当 aspx 用。

**Q：团队模式连不上数据库？**
A：PostgreSQL 需允许远程连接（`pg_hba.conf`），确认用户名密码正确；先用 `StartupModeDialog` 的 Test Connection 验证。

**Q：怎么把 Shell 配置分享给同事？**
A：选中 Shell 按 `Ctrl+C`，把复制的 `gsl5://` 链接发给对方；对方按 `Ctrl+V` 或菜单「目标 → 导入链接」即可一键导入。链接含密码密钥，仅发给可信人员。

---

## 免责声明

本工具仅供**安全研究和授权测试**使用，严禁用于任何非法用途。使用本工具产生的任何后果由使用者自行承担。所有操作会被审计日志完整记录。
