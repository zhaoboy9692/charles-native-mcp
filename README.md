# Charles Native MCP

**English** | [简体中文](./README.zh-CN.md)

A **zero-invasion, in-process native Model Context Protocol (MCP) Server** for **Charles Proxy**.

Injected directly into the Charles JVM via `JAVA_TOOL_OPTIONS` without modifying a single file inside the Charles installation directory, **Charles Native MCP** exposes full-protocol live traffic capture (HTTP/HTTPS, WebSocket frames, Raw TCP/SOCKS5 byte streams), active request compose/replay, and complete runtime control of Charles Proxy (SSL Proxying, Rewrite, Map Local/Remote, Throttling, AI Breakpoint Queue, Sessions, Profiles) to any MCP-compatible AI agent (Claude Desktop, Cursor, Antigravity, Codex, etc.).

---

## Architecture

```mermaid
flowchart LR
    AI["AI Agent (Claude / Cursor / Antigravity / Codex)"]
    Bridge["scripts/mcp_stdio_bridge.py (Optional Stdio Bridge)"]
    subgraph CharlesJVM["Charles Proxy JVM Process (Zero-Invasion Injection)"]
        Agent["AgentMain + CharlesBridgeBootstrap"]
        HTTP["McpHttpServer (127.0.0.1:18888/mcp)"]
        Traffic["NativeProxyListener -> TrafficStore (Ring Buffer)"]
        Replay["ReplayTools (HTTP/HTTPS, WS/WSS, Raw TCP)"]
        Controls["ControlTools (10 Runtime Tools via Safe Reflection)"]
        Guard["Startup System Proxy Guard (macOS & Windows)"]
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

## Key Features

- **Zero-Invasion Injection**: Never modifies `/Applications/Charles.app` or `C:\Program Files\Charles`. Compatible with Charles 5.2.x bundled slim JRE 25 (requires neither `java.instrument` nor `jdk.httpserver`).
- **System Proxy Safety Guard (Never Auto-Enables OS Proxy)**:
  - Launch scripts and Agent startup **never** enable macOS or Windows system proxy.
  - On startup, a cross-platform guard automatically sets `enableAtStartup = false` and disables any auto-enabled macOS/Windows system proxy during the first 8 seconds.
  - Enabling OS system proxy via MCP `proxy_control` requires an explicit `confirm_system_proxy: true` (or legacy `confirm_macos_proxy: true`), otherwise it is rejected.
  - All proxy/SSL/SOCKS config edits mutate `ProxyConfiguration` in place and call `ProxyManager.reload()` directly, avoiding Charles's internal `PropertyChangeListener` that would otherwise silently toggle OS system proxies.
- **Full-Protocol Traffic Engine (Summary-First)**:
  - **HTTP / HTTPS**: Headers, status, HTTP/2 & TLS metadata (`protocolVersion`, `sslProtocol`, `cipherSuite`, `alpnProtocol`), timing breakdown (`dnsDurationMs`, `connectDurationMs`, `sslDurationMs`), automatic `gzip`/`deflate`/`br` (Brotli)/`zstd` decompression, truncated/paginated body retrieval, and one-click runnable **cURL export** (`include_curl: true`).
  - **WebSocket (`ws` / `wss`)**: Frame-by-frame capture with direction (`client_to_server` / `server_to_client`), opcode (`text`, `binary`, `ping`, `pong`, `close`), and payload.
  - **Raw TCP / SOCKS5 / Tunnel**: Endpoint metadata and bidirectional byte chunks rendered in UTF-8, Hex, and Base64.
- **Active Compose & Repeat Advanced**: Send new HTTP/HTTPS, WebSocket, or Raw TCP requests (routed through Charles by default), or replay captured traffic by ID with overrides, `count` up to 200, `concurrency` (1–50), `delay_ms`, and latency/status statistics (`avg`/`P50`/`P95`/`max`).
- **Complete Runtime Control (17 MCP Tools)**: Hot-reload SSL Proxying (with per-rule `toggle`), External Proxy upstream nodes (`http`/`https`/`socks` with auth), SOCKS5 custom HTTP ports, Recording Include/Exclude filters, Throttling Selected Hosts & presets, Map Local/Remote, Rewrite (per-rule CRUD + full regex fields), Block/Allow/No-Cache/Block-Cookies/DNS Spoofing, Port Forwarding/Reverse Proxies/Mirror/Auto-Save/Client Process, GUI-free AI Breakpoint Queue (real-time `method`/`path`/`headers`/`remove_headers`/`body_base64` modification), Session Open/Import (auto-populates `TrafficStore`) & Export (`.chls` / `.chlsj` / `.har`), and Profiles.

---

## Supported Platforms & Charles Versions

Powered by **zero hardcoded obfuscated names** (dynamic JPMS/JAR signature discovery + Lombok `@ToString` field resolution), a single `charles-mcp-agent.jar` works seamlessly across different Charles 5.x patch versions even when obfuscated class/method names are re-randomized between releases.

| Platform | Charles Version | Verification Status | Notes |
|---|---|---|---|
| **macOS (Apple Silicon / Intel)** | **Charles 5.2.2** (Bundled JRE 25) | **Verified on Real Machine (v1.0 39/39 + v1.1 16/16 PASS)** | HTTP/HTTPS SSL MITM, Brotli/TLS/HTTP2, WebSocket, SOCKS5 Raw TCP, AI Breakpoints, all 17 tools, macOS Proxy stays `Enabled: No` |
| **Windows 11 Pro (x64, Build 22631)** | **Charles 5.2.3** (Bundled JRE 25) | **Verified on Real Machine (v1.0 26/26 + v1.1 8/8 PASS)** | PowerShell 5.1 & CMD `.bat` launcher, External Proxy, Repeat Advanced, AI Breakpoints, Session Import, `ProxyEnable=0` throughout |
| **Linux (x64 / arm64)** | **Charles 5.x / 4.x** | **Supported** | Standard `JAVA_TOOL_OPTIONS` launch; OS system proxy guard cleanly skipped |
| **Cross-Version** | **Charles 5.0 ~ 5.2.x+** | **Supported (Zero Hardcoded Names)** | Verified across 5.2.2 & 5.2.3 obfuscation changes without recompiling |
| **Cross-Version** | **Charles 4.x** (`com.xk72.charles.*`) | **Best-Effort Compatible** | Automatic non-modular detection in launcher + `com.xk72.charles.CharlesContext` fallback |

---

## Quick Start

### 1. Download or Build

Download the pre-built `charles-mcp-agent.jar` from the [GitHub Releases](../../releases) into `dist/charles-mcp-agent.jar`, **or** build from source (requires JDK 17+ and Charles's bundled `gson-2.10.1.jar`, no Maven/Gradle needed):

```bash
./build.sh
# Output: dist/charles-mcp-agent.jar
```

### 2. Launch Charles with Native MCP

#### macOS

```bash
# Start in background and wait until /health is ready
./scripts/launch_charles_mcp.sh --bg

# Or start in foreground on a custom port
CHARLES_MCP_PORT=18888 ./scripts/launch_charles_mcp.sh
```

#### Windows (PowerShell / CMD)

```powershell
# PowerShell (compatible with Windows PowerShell 5.1 and PowerShell 7+)
.\scripts\launch_charles_mcp.ps1 -Background

# Custom install directory or port
.\scripts\launch_charles_mcp.ps1 -CharlesDir "C:\Program Files\Charles" -McpPort 18888 -Background
```

```bat
REM CMD wrapper
scripts\launch_charles_mcp.bat -Background
```

#### Linux

```bash
AGENT_JAR="/path/to/charles-native-mcp/dist/charles-mcp-agent.jar"
export JAVA_TOOL_OPTIONS="-Djava.class.path=${AGENT_JAR} -Djava.util.logging.config.class=io.charlesmcp.agent.AgentMain -Dcharles.mcp.host=127.0.0.1 -Dcharles.mcp.port=18888"
charles
```
*(For modular Charles 5.x on Linux, add `--add-modules=com.google.gson` and `--add-opens=com.charlesproxy/<pkg>=ALL-UNNAMED` as in `scripts/launch_charles_mcp.sh`.)*

### 3. Verify Health Endpoint

```bash
curl --noproxy '*' http://127.0.0.1:18888/health
# {"status":"ok","server":"charles-native-mcp","version":"1.1.0","port":18888,"tools":17,"charlesAttached":true}
```

---

## Connecting MCP Clients

### Option A: Streamable HTTP (Recommended)

Point your MCP client directly to:

```text
http://127.0.0.1:18888/mcp
```

Supports standard MCP JSON-RPC 2.0 Streamable HTTP (`initialize`, `notifications/initialized`, `ping`, `tools/list`, `tools/call`).

### Option B: Stdio Bridge (Claude Desktop / Cursor / Antigravity / Codex)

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

> On Windows, set `"command": "python"` and use `C:\\path\\to\\charles-native-mcp\\scripts\\mcp_stdio_bridge.py`.

---

## MCP Tools Reference (17 Tools)

### Traffic Capture & Search (5)
| Tool | Description |
|---|---|
| `traffic_list` | Summary-first paginated listing of captured HTTP/HTTPS, WebSocket, and TCP/SOCKS traffic (`host`, `protocol`, `method`, `status_code`, `path_contains`, `offset`, `limit`). |
| `traffic_detail` | Full inspection by record `id`: headers, decoded request/response bodies (with `max_body_chars` & `body_offset`), paginated WebSocket frames, and Raw TCP byte chunks (UTF-8 / Hex / Base64). |
| `traffic_search` | Substring or regex search across URLs, headers, bodies, WebSocket frames, and TCP chunks (`scope`: `all`, `url`, `headers`, `body`, `ws`, `tcp`). |
| `traffic_stats` | Capture ring-buffer statistics: total count, breakdown by protocol, top hosts, total WS frames, total TCP chunks. |
| `traffic_clear` | Clear all records in the in-memory MCP traffic ring buffer. |

### Active Compose & Replay (2)
| Tool | Description |
|---|---|
| `request_compose` | Compose and send HTTP/HTTPS, WebSocket (`ws`/`wss`), or Raw TCP requests (optionally routed through Charles HTTP/SOCKS5 proxy). |
| `request_repeat` | Replay a captured traffic record by `id` with optional URL/method/header/body overrides and repeat `count` (up to 20). |

### Proxy, SSL & Rules Control (10)
| Tool | Description |
|---|---|
| `proxy_control` | Query runtime status (`os`, `charlesRootPackage`, `recording`, `sslProxying`, `throttling`, `breakpoints`, `systemProxyEnabled`, `systemProxyEnableAtStartup`); toggle Recording, SSL Proxying, Throttling, Breakpoints, `set_system_proxy` (requires `confirm_system_proxy: true`), and `save_config`. |
| `ssl_proxying` | List/add/remove/clear SSL Proxying Include & Exclude locations (supports `*:*` wildcard), toggle global SSL Proxying, inspect/export Charles Root CA PEM. |
| `proxy_settings` | Read/write HTTP port, SOCKS5 enable & port, Recording, Throttling (with 3G/4G/Edge/DSL presets), DNS, Access Control, External Proxies, External DNS, and Web Interface settings with hot reload. |
| `rule_map` | CRUD & hot toggle for **Map Local** and **Map Remote** rules. |
| `rule_rewrite` | CRUD & hot toggle for **Rewrite** rule sets and individual rules. |
| `rule_filter` | CRUD & hot toggle for **Block List**, **Allow List**, **No Caching**, **Block Cookies**, and **DNS Spoofing**. |
| `rule_forward` | Read/write & hot toggle for **Port Forwarding**, **Reverse Proxies**, **Mirror**, **Auto Save**, and **Client Process**. |
| `breakpoint_manage` | CRUD & hot toggle for **Breakpoints** rules plus a GUI-free AI breakpoint queue (`list_paused`, `resume`, `modify`, `abort`). |
| `session_manage` | Session info, new, clear, save, and export (`.chls`, `.chlsj`, `.har`). |
| `profile_manage` | List, create, switch/restore, delete, and rename Charles Profiles. |

---

## License

[MIT](./LICENSE)
