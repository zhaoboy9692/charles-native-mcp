# Charles Native MCP

[English](./README.md) | **简体中文**

专为 **Charles Proxy** 打造的**零侵入、进程内原生 Model Context Protocol (MCP) Server**。

无需修改 Charles 安装目录内的任何文件，仅通过 `JAVA_TOOL_OPTIONS` 注入 Charles JVM 进程，即可将全协议实时抓包（HTTP/HTTPS、WebSocket 逐帧、Raw TCP/SOCKS5 原始字节流）、主动发包与重放、以及 Charles 全菜单运行时控制（SSL Proxying、Rewrite、Map Local/Remote、弱网限速、无弹窗 AI 断点队列、会话导出、Profiles 等）完整暴露给 Claude Desktop、Cursor、Antigravity、Codex 等 AI Agent。

---

## 架构概览

```mermaid
flowchart LR
    AI["AI Agent (Claude / Cursor / Antigravity / Codex)"]
    Bridge["scripts/mcp_stdio_bridge.py (可选 Stdio 桥接)"]
    subgraph CharlesJVM["Charles Proxy JVM 进程（零侵入注入）"]
        Agent["AgentMain + CharlesBridgeBootstrap"]
        HTTP["McpHttpServer (127.0.0.1:18888/mcp)"]
        Traffic["NativeProxyListener -> TrafficStore 环形缓冲"]
        Replay["ReplayTools (HTTP/HTTPS, WS/WSS, Raw TCP)"]
        Controls["ControlTools (10 个安全反射控制工具)"]
        Guard["启动期系统代理防误开守护 (macOS & Windows)"]
        Core["CharlesContext / ProxyManager / Tools"]
    end
    AI -- "Streamable HTTP (POST /mcp)" --> HTTP
    AI -. "MCP Stdio" .-> Bridge -. "HTTP POST" .-> HTTP
    HTTP --> Traffic
    HTTP --> Replay
    HTTP --> Controls
    Agent --> Guard
    Traffic <--> Core
    Controls <--> Core
```

---

## 核心特性

- **零侵入注入**：绝不修改 `/Applications/Charles.app` 或 `C:\Program Files\Charles` 内任何文件；原生兼容 Charles 5.2.x 内置精简 JRE 25（不依赖 `java.instrument` 和 `jdk.httpserver`）。
- **系统代理安全防误开机制**：
  - 启动脚本与 Agent 初始化**绝不自动开启** macOS / Windows 本机系统代理；
  - 启动期自动将 `enableAtStartup` 置为 `false`，并在启动前 8 秒持续兜底关闭 Charles 自身异步开启的 macOS / Windows 系统代理；
  - 通过 MCP `proxy_control` 开启系统代理必须显式传入 `confirm_system_proxy: true`（兼容旧参数 `confirm_macos_proxy: true`），否则拒绝执行；
  - 修改代理/SSL/SOCKS 配置全部采用原地更新 + 直接调用 `ProxyManager.reload()`，彻底绕开 Charles 内部会静默开启系统代理的 `PropertyChangeListener`。
- **全协议实时抓包（Summary-First 防爆上下文）**：
  - **HTTP / HTTPS**：完整请求/响应头、HTTP/2 与 TLS 握手元数据（`protocolVersion`、`sslProtocol`、`cipherSuite`、`alpnProtocol`）、分阶段耗时（`dnsDurationMs`、`connectDurationMs`、`sslDurationMs`）、自动 `gzip`/`deflate`/`br` (Brotli)/`zstd` 解压、支持 `max_body_chars` 截断与 `body_offset` 分页、以及一键导出可执行 **cURL 命令**（`include_curl: true`）。
  - **WebSocket (`ws` / `wss`)**：逐帧捕获发送方向（`client_to_server` / `server_to_client`）、帧类型（`text` / `binary` / `ping` / `pong` / `close`）与载荷。
  - **Raw TCP / SOCKS5 / Tunnel**：连接端点与双向原始字节流分片（同时提供 UTF-8、Hex、Base64 视图）。
- **主动发包与 Repeat Advanced**：支持主动构造 HTTP/HTTPS、WebSocket、Raw TCP 请求（默认走 Charles 代理），以及按抓包记录 ID 覆写参数、并发重放（`count` 最高 200、`concurrency` 1–50、`delay_ms`）并返回耗时/状态码统计汇总（`avg`/`P50`/`P95`/`max`）。
- **全功能运行时控制（17 个高内聚 MCP 工具）**：热生效且无 GUI 阻塞弹窗，完整覆盖 SSL Proxying（含单条 `toggle`）、External Proxy 上游节点 CRUD（`http`/`https`/`socks` 及鉴权）、SOCKS5 自定义 HTTP 端口、Recording Include/Exclude 过滤、Throttling Selected Hosts 与弱网预设、Map Local/Remote、Rewrite（单条规则 CRUD + 全量正则字段）、Filter、Port Forwarding/Reverse Proxies/Mirror/Auto-Save、无弹窗 AI 断点实时改包（支持 `method`/`path`/`headers`/`remove_headers`/`body_base64`）、Session 打开/导入（自动灌入 `TrafficStore`）与导出、Profiles 管理。

---

## 支持的平台与 Charles 版本矩阵

得益于**零硬编码混淆名**架构（JPMS/JAR 签名特征自发现 + Lombok `@ToString` 字段解析），同一份 `charles-mcp-agent.jar` 即可直接通吃不同小版本重随机化混淆后的 Charles 5.x，无需重新编译。

| 平台 | Charles 版本 | 实测验证状态 | 说明 |
|---|---|---|---|
| **macOS (Apple Silicon / Intel)** | **Charles 5.2.2**（内置 JRE 25） | **真机完整验证 (v1.0 39/39 + v1.1 16/16 PASS)** | HTTP/HTTPS SSL 真解密、Brotli/TLS/HTTP2、WebSocket、SOCKS5 Raw TCP、AI 断点实时改包、17 工具全通、macOS 系统代理全程 `Enabled: No` |
| **Windows 11 专业版 (x64, 22631)** | **Charles 5.2.3**（内置 JRE 25） | **真机完整验证 (v1.0 26/26 + v1.1 8/8 PASS)** | PowerShell 5.1 与 `.bat` 一次启动、External Proxy、Repeat Advanced、AI 断点、历史会话导入、注册表 `ProxyEnable=0` 全程保持关闭 |
| **Linux (x64 / arm64)** | **Charles 5.x / 4.x** | **支持** | 标准 `JAVA_TOOL_OPTIONS` 启动；系统代理守护自动跳过 |
| **跨版本兼容** | **Charles 5.0 ~ 5.2.x+** | **支持（零硬编码混淆名）** | 已实测同一 JAR 无缝跨越 5.2.2 与 5.2.3 混淆名重随机化 |
| **跨版本兼容** | **Charles 4.x**（`com.xk72.charles.*`） | **基础兼容** | 启动脚本自动识别非模块化运行环境 + `com.xk72.charles.CharlesContext` 自动回退 |

---

## 快速上手

### 1. 下载预编译包或源码构建

可直接从 [GitHub Releases](../../releases) 下载预编译的 `charles-mcp-agent.jar` 放到 `dist/charles-mcp-agent.jar`，或在本地自行编译（仅需 JDK 17+ 与 Charles 自带的 `gson-2.10.1.jar`，无需 Maven/Gradle）：

```bash
./build.sh
# 产出：dist/charles-mcp-agent.jar
```

### 2. 启动 Charles Native MCP

#### macOS

```bash
# 后台启动并等待 /health 就绪
./scripts/launch_charles_mcp.sh --bg

# 前台启动（可自定义端口）
CHARLES_MCP_PORT=18888 ./scripts/launch_charles_mcp.sh
```

#### Windows (PowerShell / CMD)

```powershell
# PowerShell（同时兼容 Windows 自带 PowerShell 5.1 与 PowerShell 7+）
.\scripts\launch_charles_mcp.ps1 -Background

# 指定自定义安装路径或端口
.\scripts\launch_charles_mcp.ps1 -CharlesDir "C:\Program Files\Charles" -McpPort 18888 -Background
```

```bat
REM CMD 直接启动
scripts\launch_charles_mcp.bat -Background
```

#### Linux

```bash
AGENT_JAR="/path/to/charles-native-mcp/dist/charles-mcp-agent.jar"
export JAVA_TOOL_OPTIONS="-Djava.class.path=${AGENT_JAR} -Djava.util.logging.config.class=io.charlesmcp.agent.AgentMain -Dcharles.mcp.host=127.0.0.1 -Dcharles.mcp.port=18888"
charles
```
*（Linux 上运行模块化 Charles 5.x 时，参照 `scripts/launch_charles_mcp.sh` 补充 `--add-modules=com.google.gson` 与 `--add-opens=com.charlesproxy/<pkg>=ALL-UNNAMED`。）*

### 3. 验证健康状态

```bash
curl --noproxy '*' http://127.0.0.1:18888/health
# {"status":"ok","server":"charles-native-mcp","version":"1.1.0","port":18888,"tools":17,"charlesAttached":true}
```

---

## MCP 客户端接入配置

### 方式 A：Streamable HTTP（推荐）

直接连接 Charles 进程内的标准 MCP JSON-RPC 2.0 端点：

```text
http://127.0.0.1:18888/mcp
```

完整实现 `initialize`、`notifications/initialized`、`ping`、`tools/list`、`tools/call`。

### 方式 B：Stdio 桥接（Claude Desktop / Cursor / Antigravity / Codex）

```json
{
  "mcpServers": {
    "charles-native": {
      "command": "python3",
      "args": [
        "/path/to/charles-native-mcp/scripts/mcp_stdio_bridge.py"
      ],
      "env": {
        "CHARLES_MCP_URL": "http://127.0.0.1:18888/mcp"
      }
    }
  }
}
```

> Windows 上将 `"command"` 改为 `"python"`，路径改为本地 `C:\\path\\to\\charles-native-mcp\\scripts\\mcp_stdio_bridge.py`。

---

## 全部 17 个 MCP 工具文档

### 流量采集与检索（5 个）
| 工具名 | 功能说明 |
|---|---|
| `traffic_list` | Summary-First 分页列出捕获的 HTTP/HTTPS、WebSocket、TCP/SOCKS 流量摘要（支持 `host`、`protocol`、`method`、`status_code`、`path_contains`、`offset`、`limit`）。 |
| `traffic_detail` | 按记录 `id` 查看完整请求/响应头、解码后 Body（支持 `max_body_chars` 截断与 `body_offset` 偏移）、WebSocket 帧分页、TCP 字节流分片（UTF-8 / Hex / Base64）。 |
| `traffic_search` | 在 URL、Headers、Body、WebSocket 帧、TCP 字节流中执行关键词或正则全文检索（`scope`: `all` / `url` / `headers` / `body` / `ws` / `tcp`）。 |
| `traffic_stats` | 返回环形缓冲统计（捕获总数、按协议分布、Top Hosts、WS 帧总数、TCP 分片总数）。 |
| `traffic_clear` | 清空内存中的 MCP 流量环形缓冲区。 |

### 主动发包与重放（2 个）
| 工具名 | 功能说明 |
|---|---|
| `request_compose` | 主动构造并发送 HTTP/HTTPS、WebSocket (`ws`/`wss`) 或 Raw TCP 请求（默认通过 Charles HTTP/SOCKS5 代理发出）。 |
| `request_repeat` | 按抓包记录 `id` 重放流量，支持覆写 URL / Method / Headers / Body 及连续重放 `count`（最多 20 次）。 |

### 代理、SSL 与规则全功能控制（10 个）
| 工具名 | 功能说明 |
|---|---|
| `proxy_control` | 查询运行状态（`os`、`charlesRootPackage`、`recording`、`sslProxying`、`throttling`、`breakpoints`、`systemProxyEnabled`、`systemProxyEnableAtStartup`）；开关 Recording、SSL Proxying、Throttling、Breakpoints、`set_system_proxy`（开启需显式 `confirm_system_proxy: true`）以及 `save_config`。 |
| `ssl_proxying` | 查询/添加/删除/清空 SSL Proxying Include 与 Exclude 规则（支持 `*:*` 通配解密）、开关全局 SSL Proxying、查看或导出 Charles Root CA 根证书 PEM。 |
| `proxy_settings` | 读写 HTTP 端口、SOCKS5 开关与端口、Recording、Throttling（内置 3G/4G/Edge/DSL 弱网预设）、DNS、Access Control、External Proxies、External DNS、Web Interface 配置并热生效。 |
| `rule_map` | **Map Local** 与 **Map Remote** 规则增删改查与热开关。 |
| `rule_rewrite` | **Rewrite** 规则集与单条规则增删改查与热开关。 |
| `rule_filter` | **Block List**、**Allow List**、**No Caching**、**Block Cookies**、**DNS Spoofing** 规则增删改查与热开关。 |
| `rule_forward` | **Port Forwarding**、**Reverse Proxies**、**Mirror**、**Auto Save**、**Client Process** 配置读写与热开关。 |
| `breakpoint_manage` | **Breakpoints** 规则增删改查 + 无弹窗 AI 断点挂起队列（`list_paused`、`resume`、`modify`、`abort`）。 |
| `session_manage` | 会话信息、新建、清空、保存与导出（支持 `.chls`、`.chlsj`、`.har`）。 |
| `profile_manage` | 列出、创建、切换/恢复、删除与重命名 Charles Profiles。 |

---

## 开源协议

[MIT](./LICENSE)
