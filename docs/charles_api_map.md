# Charles 5.2.2 内部 API 精确映射文档

> **分析目标**：`/Applications/Charles.app/Contents/Java/charles.jar`（Charles 5.2.2，运行于内置 JDK 25，classfile 兼容 Java 17+）  
> **分析方式**：`javap -p / -c / -v` 静态字节码反汇编（零运行、未触碰 macOS 系统代理）  
> **用途**：供 Agent 核心（`@core`）与工具控制模块（`@controls`）直接编码及跨小版本反射定位使用。

---

## ⚠️ 红线警告：macOS 系统代理（防误开机制）

在修改代理配置或重载代理时，**绝对不要意外触发 macOS 系统代理开关**！静态分析发现了一个极易踩坑的自动触发链：

1. `com.charlesproxy.FjuT` 是系统代理辅助工具类（Windows / macOS / Firefox）：
   - **macOS 开启代理（禁止调用！）**：`com.charlesproxy.FjuT.Oezn()` -> 直接调用 `com.charlesproxy.macos.Innl.Oezn().yPDK(httpPort, socksPort, bypassDomains)` -> 底层 JNI `com.charlesproxy.macos.MacOSNative.enableProxies(int, int, String)`。**注意：`FjuT.Oezn()` 不会检查当前是否已开启 macOS Proxy，只要配置中的 `useHTTP`/`useSOCKS` 为 true（默认 true）就会直接改写系统代理！**
   - **macOS 关闭代理（恢复原设置）**：`com.charlesproxy.macos.Innl.Oezn().h_()` -> 底层调用 `MacOSNative.restoreProxies(String)`。
   - **查询 macOS Proxy 当前是否开启**：`com.charlesproxy.macos.Innl.Oezn().xGrV()`（返回 `boolean`）。
   - **OS 集成配置类**：`com.charlesproxy.config.rZRx.pvNm()` 返回 `com.charlesproxy.config.NaZf`（`macOSXConfiguration`）：
     - `yPDK()` / `yPDK(boolean)` -> `useHTTP`
     - `Oezn()` / `Oezn(boolean)` -> `useSOCKS`
     - `xGrV()` / `xGrV(boolean)` -> `enableAtStartup`（启动时自动开启 macOS 代理的开关！）
2. **⚠️ 致命暗坑：`configuration.yPDK(rZRx)` 属性事件监听链**：
   - `ProxyManager` (`HYrm`) 构造函数在 `configuration` 上注册了 `"proxyConfiguration"` 属性监听器 `com.charlesproxy.iNAU`。
   - `iNAU.propertyChange(...)` 执行逻辑：`proxyManager.XAGz()`（重载代理端口与 SSL）之后，**立即无条件调用 `FjuT.yPDK()`、`FjuT.Oezn()`、`FjuT.xGrV()`**！
   - **安全编码规范**：修改 HTTP/SOCKS 端口或 SSL Proxying 配置时，**直接原地修改 `configuration.yPDK()` 返回的 `rZRx` 实例，然后直接调用 `proxyManager.XAGz()` 使其生效，绝不要调用 `configuration.yPDK(rZRx)` 触发 `"proxyConfiguration"` 属性变更事件！**

---

## 1. CharlesContext (`com.charlesproxy.CharlesContext`)

`CharlesContext` 为公开未混淆核心入口类，所有管理器与工具均从此单例获取。

### 1.1 精确方法签名（Charles 5.2.2）

| 功能 | 精确签名 | 返回类型 / 说明 |
|---|---|---|
| 获取单例 | `public static CharlesContext getInstance()` | 全局唯一上下文 |
| 获取代理管理器 | `public com.charlesproxy.HYrm getProxyManager()` | `ProxyManager` 实例 |
| 获取全局配置 | `public com.charlesproxy.config.fgXo getConfiguration()` | `Configuration` 实例 |
| 获取 SSL 管理器 | `public com.charlesproxy.ssl.gCbV getSslManager()` | Root CA / 证书库管理 |
| 获取文件管理器 | `public com.charlesproxy.BtIx getFileManager()` | 实际实现类为 `com.charlesproxy.DqeP` |
| 获取单个工具 | `public <L extends CharlesTool> L getTool(Class<L>)` | 按工具 Class 获取实例（如 `MapLocalTool.class`） |
| 获取全部工具 | `public List<CharlesTool> getAllTools()` | 返回所有注册工具 |
| 获取用户/代理工具 | `getUserTools()` / `getProxyTools()` | `List<CharlesTool>` |
| 持久化配置到磁盘 | `public void saveConfig()` | 将当前 `Configuration` 写入配置文件 |
| 版本号 | `public String getVersionName()` | 如 `"5.2.2"` |
| Profiles 管理 | `public List<String> getProfiles()` | 获取所有 Profile 名称 |
| 当前 Profile | `public String getCurrentProfile()` | 获取当前激活 Profile 名 |
| 切换/恢复 Profile | `public void restoreProfile(String name)` | 切换并加载指定 Profile |
| 创建 Profile | `public void createProfile(String name)` | 新建 Profile |
| 删除 Profile | `public void deleteProfile(String name)` | 删除 Profile |
| 重命名 Profile | `public void renameProfile(String oldName, String newName)` | 重命名 Profile |
| 生命周期 | `init()` / `start()` / `stop()` / `exit(int, boolean)` | 上下文启停 |

### 1.2 SslManager (`com.charlesproxy.ssl.gCbV`) 常用方法

- `ZJTz()` -> `X509Certificate`（获取当前 Charles Root CA 证书）
- `xGrV()` -> `File`（Root CA 证书文件路径）
- `ScVR()` -> `File`（导出/PEM 文件路径）
- `Yctd()` -> `com.charlesproxy.ssl.CertificateStore`
- `yPDK(char[] password, File dest)` -> `boolean`（导出 PKCS12 证书）

### 1.3 跨版本反射定位策略
`CharlesContext` 及其上述全部方法名均**未混淆**，直接调用即可；返回的混淆对象（`HYrm`、`fgXo`、`BtIx`、`gCbV`）通过 `getProxyManager().getClass()` 等动态获取类型，完全不硬编码混淆类名。

---

## 2. ProxyManager (`com.charlesproxy.HYrm`)

实现接口：`com.xk72.proxy.yAtU`；Logger 名为 `"com.charlesproxy.ProxyManager"`。

### 2.1 精确字段与方法签名（Charles 5.2.2）

| 功能 | 精确签名 | 字节码确认语义 |
|---|---|---|
| **注册 ProxyListener** | `public final void yPDK(com.xk72.proxy.ProxyListener)` | 委托给 `NZmG` (`com.xk72.proxy.fgXo` 继承 `LuPG`) 添加监听器 |
| **注销 ProxyListener** | `public final void Oezn(com.xk72.proxy.ProxyListener)` | 从 `NZmG` 移除监听器 |
| 获取底层 Proxy 转发器 | `public final com.xk72.proxy.fgXo iIEW()` | 返回 `NZmG`（`ProxyListener` 广播中心） |
| **设置/启停录制 Session** | `public final void yPDK(com.charlesproxy.model.vuof)` | 传入非 null `vuof` 开始录制到该 Session；传入 `null` 停止录制！触发 `"recordingSession"` 属性变更 |
| **获取当前录制 Session** | `public final com.charlesproxy.model.vuof NXNv()` | 返回 `jwHf`；`!= null` 即处于录制中，`== null` 即停止录制 |
| **重载 Proxy/SSL/SOCKS 配置** | `public final boolean XAGz()` | 重新绑定 HTTP 端口(`Lczu()`)、SOCKS 端口(`bYhh()`)，并将 `rZRx` 中的 `decryptSSL`、`sslLocations`、`sslExcludeLocations`、`supportsH2`、`transparentProxy` 同步到所有 `AzxD` 服务器实例！**安全、不触碰 macOS Proxy** |
| 获取当前 HTTP 代理端口 | `public final int ScVR()` | `iIEW.isBound() ? iIEW.getPort() : -1` |
| 获取当前 SOCKS 代理端口 | `public final int jwHf()` | `nFvY.isBound() ? nFvY.getPort() : -1` |
| 代理是否正在运行 | `public final boolean ript()` | 返回 `xGrV` (`running`) |
| 启动/停止所有代理监听 | `public final void yPDK()` / `public final void Oezn()` | `yPDK()` 创建并绑定 HTTP + SOCKS 服务器；`Oezn()` 全部 `unbind()` |
| **Throttling 总开关** | `public final void yPDK(boolean enable)` | 启停全局限速，触发 `"throttling"` 属性变更 |
| **Throttling 状态查询** | `public final boolean syfP()` | 返回 `ScVR` (`throttling` 是否开启) |
| 重载 Throttling 配置 | `public final void Yctd()` | 当 `ScVR == true` 时重新下发 `cHqO` 参数到所有代理实例 |
| 重载 External Proxy 配置 | `public final void ZJTz()` | 下发 `TYQi` 到所有代理实例 |
| 重载 Access Control 配置 | `public final void xGrV()` | 重新加载允许的 IP 列表 (`wIUw`) |
| 重载 DNS / External DNS | `public final void wIUw()` / `public final void rtIE()` | `wIUw()` 更新 IPv6 偏好；`rtIE()` 重建 DNS 解析器并下发 |
| 中断匹配位置的连接 | `public final void yPDK(Collection<? extends com.xk72.common.net.eJVD>)` | 调用 `AzxD.interruptLocations(...)`（修改 SSL Locations 后可强制断开旧连接） |
| 添加属性监听器 | `yPDK(PropertyChangeListener)` / `yPDK(String, PropertyChangeListener)` | 支持监听 `"recordingSession"`、`"throttling"` |

> **SSL Proxying 总开关**在 `ProxyConfiguration` (`rZRx`) 中：`rZRx.yPDK(boolean decryptSSL)` + `proxyManager.XAGz()` 生效。  
> **Breakpoints 总开关**在 `BreakpointsTool` 中：`context.getTool(BreakpointsTool.class).activate(boolean)`。  
> **录制过滤绕过提示**：`com.charlesproxy.NaZf`（ProxyManager 内部录制监听器）会检查 `ProxyEvent.getAttribute("com.charlesproxy.ProxyManager.DONT_RECORD")`；若设置该属性，该流量不会写入 Charles UI Session，但自定义 `ProxyListener` 仍可捕获。

### 2.2 跨版本反射定位策略（ProxyManager）
- **注册/注销 `ProxyListener`**：在 `ProxyManager` 类中查找参数列表唯一为 `(com.xk72.proxy.ProxyListener)` 且返回 `void` 的两个 public 方法；可通过检查字节码或调用特征区分（或在 `getProxyManager()` 声明的字段中找到类型为 `com.xk72.proxy.LuPG` 子类的字段，或按方法声明顺序：add 在前、remove 在后；更稳妥的做法是检测 `ProxyManager` 中 `yPDK` 与 `Oezn` 的方法名在同系列混淆器中固定按出现顺序分配，或通过动态测试注册一个空 `ProxyAdapter` 验证）。
- **Throttling 开关**：唯一参数为 `(boolean)` 返回 `void` 的 public 方法即 `setThrottling(boolean)`。
- **录制 Session getter/setter**：参数/返回类型为 `FileManager.yPDK()`（即 `Session` 类）的唯一 getter 和唯一 setter。
- **重载 Proxy/SSL/SOCKS 配置 (`XAGz`)**：无参返回 `boolean` 的 public 方法共有 3 个（`XAGz()`, `ript()`, `syfP()`），其中 `XAGz()` 不是简单字段 getter（字节码长度 > 100 字节，调用了 `setProxySSL`/`useSSLLocations`），其余两个仅 5 字节。
- **HTTP/SOCKS 端口**：仅有的两个无参返回 `int` 的 public 方法（`ScVR()` 为 HTTP 端口，`jwHf()` 为 SOCKS 端口；也可通过比对 `rZRx` 中配置的端口号区分）。

---

## 3. 流量监听与数据模型

**核心利好**：`ProxyListener`、`ProxyAdapter`、`OrderedProxyListener`、`ProxyEvent`、`Transaction`、`Fields`、`HttpFields`、`WebSocketMessage` 几乎**全部未混淆**，可零反射直接编译调用！

### 3.1 `com.xk72.proxy.ProxyListener` & `OrderedProxyListener`

- `ProxyListener` 完整回调（均按生命周期顺序触发）：
  - 连接级：`connectionEstablished(Connection)`、`connectionTerminated(Connection)`
  - 请求级：`transactionConnect(ProxyEvent)`、`receivedRequestAddress(ProxyEvent)`、`receivedRequestURL(ProxyEvent)`、`receivedRequestHeader(ProxyEvent)`、`resolvingRemote(ProxyEvent)`、`connectingToRemote(ProxyEvent)`、`connectedToRemote(ProxyEvent)`、`receivingRequestBody(ProxyEvent, byte[] buf, int len)`、`receivedRequest(ProxyEvent)`
  - 响应级：`receivedResponseHeader(ProxyEvent)`、`receivingResponseBody(ProxyEvent, byte[] buf, int len)`、`receivedResponse(ProxyEvent)`
  - WebSocket 级：`webSocketEstablished(ProxyEvent)`、`receivingRequestWebSocketMessage(ProxyEvent, WebSocketMessage)`、`receivingResponseWebSocketMessage(ProxyEvent, WebSocketMessage)`、`requestWebSocketMessageParsingAborted(ProxyEvent)`、`responseWebSocketMessageParsingAborted(ProxyEvent)`
  - 结束/异常：`transactionContinues(ProxyEvent)`、`transactionComplete(ProxyEvent)`、`transactionException(ProxyEvent)`、`transactionBlocked(ProxyEvent)`、`cancelTransaction(ProxyEvent)`
- `OrderedProxyListener`（继承 `ProxyListener`）：增加 `int getOrder()`，值越小越先执行（Breakpoints 为 `Integer.MAX_VALUE - 1 = 2147483646`）。

### 3.2 `com.xk72.proxy.ProxyEvent`（实时抓包核心对象）

| 分类 | 未混淆方法签名 | 说明 |
|---|---|---|
| 基本 URL 信息 | `getMethod()`, `getProtocol()`, `getProtocolVersion()`, `getHost()`, `getOriginalHost()`, `getPort()`, `getPortOrDefault()`, `getPath()`, `getFile()`, `getQuery()`, `toURL()`, `toLocation()` | `protocol` 为 `"http"`/`"https"`/`"socks"`/`"tcp"` 等 |
| 请求/响应头 | `getRequestHeader()`, `getResponseHeader()` | 返回 `com.xk72.proxy.Fields`（HTTP 流量实际类型为子类 `com.xk72.proxy.http.HttpFields`） |
| 大小统计 | `getRequestSize()`, `getRequestHeaderSize()`, `getRequestHandshakeSize()`, `getResponseSize()`, `getResponseHeaderSize()`, `getResponseHandshakeSize()` | Body 大小、Header 大小、TLS 握手大小 |
| 时间与耗时 | `getStartTime()`, `getEndTime()`, `getRequestBeginTime()`, `getRequestCompleteTime()`, `getResponseBeginTime()`, `getDnsDuration()`, `getConnectDuration()`, `getSslDuration()`, `getClientSslDuration()` | `Date` 与毫秒级 `Long` |
| 状态与异常 | `getStatus()` (`ProxyEventStatus`), `getException()`, `isMapped()`, `isTunnel()`, `isWebSocket()`, `isKeptAlive()`, `isClientKeptAlive()` | 区分普通 HTTP、CONNECT 隧道、WebSocket |
| 网络端点 | `getClientAddress()`, `getClientPort()`, `getClientLocalAddress()`, `getClientLocalPort()`, `getRemoteAddress()`, `getRemotePort()`, `getRemoteLocalPort()`, `getProxyAddress()`, `getProxyPort()` | 客户端 / 远端 / 外部代理 IP 与端口 |
| TLS/SSL 信息 | `getSslProtocol()`, `getCipherSuite()`, `getAlpnProtocol()`, `getClientSslProtocol()`, `getClientCipherSuite()`, `getServerCertificates()`, `getClientCertificates()`, `getClientProposedCipherSuites()`, `getClientProposedAlpnProtocols()`, `getClientProposedExtensions()` | 完整的 TLS 握手与证书链 |
| 连接与标签 | `getConnection()`, `getConnectionAttributes()`, `getTags()`, `addTag(String)`, `getAttribute(Object)`, `setAttribute(Object, Object)` | 可在回调间挂载自定义上下文对象 |
| **Body 缓冲与解码控制** | `setBufferRequestBody()`, `setBufferResponseBody()`, `setWantResponseBodyDecoded()`, `getReceivingBuffer()`, `getReceivingBufferLength()`, `isRequestBodyDecoded()`, `isResponseBodyDecoded()` | 详见下方说明 |

**如何获取 HTTP/HTTPS 解码后的 Body**：
1. **流式采集（推荐用于抓包存储，零侵入）**：
   - 在 `receivingRequestBody(ProxyEvent e, byte[] buf, int len)` 中将 `buf[0..len]` 追加到请求 `ByteArrayOutputStream`；
   - 在 `receivingResponseBody(ProxyEvent e, byte[] buf, int len)` 中将 `buf[0..len]` 追加到响应 `ByteArrayOutputStream`；
   - 在 `transactionComplete(ProxyEvent e)` 时，若 `!e.isResponseBodyDecoded()`，检查 `Content-Encoding` 头（`gzip` / `deflate` / `br`）进行解压（`br` 可用 Charles 自带依赖或 Java 解压）；
   - **或**：从录制 Session 里的 `com.xk72.charles.model.Transaction` 直接调用 `getDecodedRequestBody()` / `getDecodedResponseBody()` / `getDecodedRequestBodyAsString()` / `getDecodedResponseBodyAsString()`（Charles 内置已支持 gzip/deflate/brotli 解码）。
2. **整包缓冲与修改（用于断点/重写）**：
   - 在 `receivedRequestHeader(e)` 调 `e.setBufferRequestBody()` -> 在 `receivedRequest(e)` 读 `e.getReceivingBuffer()`（长度 `e.getReceivingBufferLength()`）；修改后调 `e.setReceivingBuffer(newBytes)` + `e.setReceivingBufferLength(newBytes.length)`；
   - 在 `receivedResponseHeader(e)` 调 `e.setBufferResponseBody()` + `e.setWantResponseBodyDecoded()` -> 在 `receivedResponse(e)` 读取已解码的完整响应体并可修改写回。

### 3.3 `com.xk72.proxy.Fields` & `com.xk72.proxy.http.HttpFields`

- `Fields`（所有请求/响应头的基类）：
  - `getFieldCount()`、`getFieldName(int i)`、`getFieldValue(int i)`
  - `getField(String name)` / `get(String name)`、`getFieldValues(String name)`、`getFieldNames()`、`getFieldValues()`
  - `addField(String name, String value)`、`setField(String name, String value)`、`removeField(String name)`、`removeField(int i)`
  - `getHost()`、`getCookies()`、`toByteArray()`、`toString()`、`clone()`
- `HttpFields`（继承 `Fields`，HTTP 专有）：
  - `getFirstLine()` / `setFirstLine(String)`
  - `getRequestMethod()`、`getRequestString()`、`getRequestProtocolVersion()`
  - `getResponseStatus()`（返回 `int`，如 `200`）、`getResponseStatusDescription()`（如 `"OK"`）、`getResponseProtocolVersion()`
  - `setResponseStatus(int code, String desc)`、`setRequestFields(String method, String protocol, String host, int port, String file, String version, boolean fullUrl)`

### 3.4 `com.xk72.proxy.websocket.WebSocketMessage`

- 字段与未混淆 getter：
  - `getSource()` -> `WebSocketMessage$Source`：枚举 `yPDK` (`name() == "CLIENT"`, 客户端发往服务端) / `Oezn` (`name() == "SERVER"`, 服务端发往客户端)。**跨版本兼容直接调用 `getSource().name()` 判断 `"CLIENT"` / `"SERVER"`**。
  - `getType()` -> `WebSocketMessage$Type`：枚举含 9 种（`TEXT`, `BINARY`, `ENCODED_TEXT`, `ENCODED_BINARY`, `PING`, `PONG`, `CLOSE`, `UNKNOWN_CONTROL`, `UNKNOWN`），提供未混淆方法 `getDisplayName()`、`isControl()` 及 `name()`。
  - `getContent()` -> `byte[]`（原始二进制载荷）
  - `getStringContent()` -> `String`（UTF-8 解码文本内容；二进制帧会转为 hex 摘要）
  - `getStart()` / `getEnd()` -> `java.util.Date`
- 回调触发：
  - `webSocketEstablished(ProxyEvent)`：HTTP 101 升级为 WebSocket 时触发，`event.isWebSocket() == true`。
  - `receivingRequestWebSocketMessage(ProxyEvent, WebSocketMessage)`：客户端 -> 服务端逐帧到达。
  - `receivingResponseWebSocketMessage(ProxyEvent, WebSocketMessage)`：服务端 -> 客户端逐帧到达。

### 3.5 `com.xk72.proxy.Connection` & TCP/SOCKS 原始字节流

- `Connection` 常用方法（部分混淆）：
  - `rtIE()` -> `Connection$Type`（提供未混淆 `getDisplayName(Connection)`）
  - `XAGz()` -> `Connection$Route`（枚举名：`DIRECT`、`EXTERNAL`、`FORWARD`、`FORWARD_HTTP`、`REVERSE`、`HTTP`，提供 `getDisplayName(Connection)`）
  - `wIUw()` -> `boolean`（是否活跃/已建立）
  - `NZmG()` -> `String` / `ript()` -> `String` / `syfP()` -> `String`
  - `Yctd()` -> 父 `Connection`（如隧道外层连接）
- **TCP / SOCKS 连接地址与原始字节流采集**：
  - 当流量经 SOCKS5 代理或非 HTTP 透明 TCP 隧道（`event.isTunnel() == true` 或 `event.getProtocol()` 为 `"socks"` / `"tcp"` / `"ssl"`）时：
  - 地址通过 `event.getHost()`, `event.getPort()`, `event.getRemoteAddress()`, `event.getClientAddress()`, `event.getClientPort()` 获取；
  - 原始上行字节流通过 `receivingRequestBody(ProxyEvent, byte[] buf, int len)` 逐块到达；
  - 原始下行字节流通过 `receivingResponseBody(ProxyEvent, byte[] buf, int len)` 逐块到达；
  - 可在 `ProxyListener` 中按 `ProxyEvent` 对象身份（`IdentityHashMap`）分别累计上行/下行原始字节切片与时间戳。

### 3.6 `com.xk72.charles.model.Transaction`（已录制 Session 中的事务模型）

全部核心 getter 未混淆：
- URL/基础：`getMethod()`, `getProtocol()`, `getProtocolVersion()`, `getHost()`, `getPort()`, `getActualPort()`, `getPath()`, `getFile()`, `getQuery()`, `toUrlString()`, `isHttp()`, `getResponseStatus()`
- Header/Body：`getRequestHeader()`, `getResponseHeader()`, `getRequestBody()`, `getResponseBody()`, `getDecodedRequestBody()`, `getDecodedResponseBody()`, `getDecodedRequestBodyAsString()`, `getDecodedResponseBodyAsString()`, `getRequestContentEncoding()`, `getResponseContentEncoding()`
- WebSocket：`getWebSocket()`, `getWebSocketMessages()`, `getMessagesSent()`, `getMessagesReceived()`, `getControlFramesSent()`, `getControlFramesReceived()`
- 备注/标签：`getNotes()`, `setNotes(String)`, `getTags()`, `setTags(Set<String>)`

---

## 4. Configuration (`com.charlesproxy.config.fgXo`) 及全部子配置类

基类 `com.charlesproxy.config.rkLW` 提供 `addPropertyChangeListener` / `firePropertyChange`。

### 4.1 17 个子配置类完整映射表

| 属性名（XML / PropertyChange） | Getter (`fgXo`) | Setter (`fgXo`) | 真实类（Charles 5.2.2） |
|---|---|---|---|
| `proxyConfiguration` | `yPDK()` | `yPDK(rZRx)` ⚠️慎调 | `com.charlesproxy.config.rZRx` |
| `dnsConfiguration` | `Oezn()` | `yPDK(RgHX)` | `com.charlesproxy.config.RgHX` |
| `recordingConfiguration` | `xGrV()` | `yPDK(Hist)` | `com.charlesproxy.config.Hist` |
| `accessControlConfiguration` | `ScVR()` | `yPDK(eJVD)` | `com.charlesproxy.config.eJVD` |
| `externalProxyConfiguration` | `jwHf()` | `yPDK(TYQi)` | `com.charlesproxy.config.TYQi` |
| `externalDNSResolverConfiguration` | `Yctd()` | `yPDK(UcXo)` | `com.charlesproxy.config.UcXo` |
| `throttlingConfiguration` | `ZJTz()` | `yPDK(cHqO)` | `com.charlesproxy.config.cHqO` |
| `startupConfiguration` | `XAGz()` | `yPDK(vnmJ)` | `com.charlesproxy.config.vnmJ` |
| `userInterfaceConfiguration` | `wIUw()` | `yPDK(UserInterfaceConfiguration)` | `com.charlesproxy.config.UserInterfaceConfiguration` |
| `registrationConfiguration` | `rtIE()` | `yPDK(tsRP)` | `com.charlesproxy.config.tsRP` |
| `toolConfiguration` | `NZmG()` | `yPDK(ykfu)` | `com.charlesproxy.config.ykfu` |
| `remoteControlConfiguration` | `ript()` | `yPDK(Asoi)` | `com.charlesproxy.config.Asoi` |
| `clientSSLCertificatesConfiguration` | `syfP()` | `yPDK(ajWk)` | `com.charlesproxy.config.ajWk` |
| `protobufConfiguration` | `NXNv()` | `yPDK(KeMR)` | `com.charlesproxy.config.KeMR` |
| `gistConfiguration` | `iIEW()` | `yPDK(HYrm)` | `com.charlesproxy.config.HYrm` |
| `focusConfiguration` | `nFvY()` | `yPDK(LSFp)` | `com.charlesproxy.config.LSFp` |
| `categoryConfiguration` | `Lczu()` | `yPDK(CategoryConfiguration)` | `com.charlesproxy.config.CategoryConfiguration` |

> **跨版本定位策略**：每个子配置类的 `toString()` 均由 Lombok 生成，其输出前缀即为真实未混淆类名（如 `ProxyConfiguration(...)`、`RecordingConfiguration(...)`、`ThrottlingConfiguration(...)` 等）！反射遍历 `Configuration` 的无参 getter，检查返回对象 `toString()` 前缀或返回类型，即可 100% 跨版本精准定位。

### 4.2 ProxyConfiguration (`com.charlesproxy.config.rZRx`) — HTTP/SOCKS/SSL 核心配置

> ⚠️ **注意**：`rZRx` 的 setter 命名顺序与 getter 不一致！以下全部经字节码 `putfield` 逐一核实：

| 原始字段名 | 类型 | Getter | Setter | 说明 |
|---|---|---|---|---|
| `enableSOCKSProxy` | `boolean` | `yPDK()` | `Yctd(boolean)` | **SOCKS5 代理总开关** |
| `dynamicHTTPPort` | `boolean` | `Oezn()` | `ZJTz(boolean)` | HTTP 动态端口开关 |
| `dynamicSOCKSPort` | `boolean` | `xGrV()` | `XAGz(boolean)` | SOCKS 动态端口开关 |
| `enableSOCKSTransparentHTTPProxying` | `boolean` | `ScVR()` | `Oezn(boolean)` | SOCKS 透明 HTTP 代理开关 |
| `port` | `int` | `jwHf()` | `yPDK(int)` | **HTTP 代理端口（默认 8888）** |
| `SOCKSPort` | `int` | `Yctd()` | `Oezn(int)` | **SOCKS5 代理端口（默认 8889）** |
| `decryptSSL` | `boolean` | `ZJTz()` | `yPDK(boolean)` | **SSL Proxying 总开关** |
| `transparentProxy` | `boolean` | `XAGz()` | `ScVR(boolean)` | 透明代理开关 |
| `supportsH2` | `boolean` | `wIUw()` | `jwHf(boolean)` | HTTP/2 开关 |
| `bypassDomains` | `List<String>` | `ript()` | `yPDK(List<String>)` | 绕过域名列表 |
| `sslLocations` | `WmbI` | `syfP()` | `yPDK(WmbI)` | **SSL Proxying Include 列表** |
| `sslExcludeLocations` | `WmbI` | `NXNv()` | `Oezn(WmbI)` | **SSL Proxying Exclude 列表** |
| `defaultSOCKSTransparentHTTPProxyPorts` | `boolean` | `nFvY()` | `xGrV(boolean)` | 默认 SOCKS 透明端口 |
| `socksTransparentHTTPProxyPorts` | `int[]` | `Lczu()` | `yPDK(int[])` | SOCKS 透明端口数组 |
| `socksTransparentHTTPProxyPortRanges` | `int[]` | `bYhh()` | `Oezn(int[])` | SOCKS 透明端口段 |
| `windowsConfiguration` | `NaZf` | `RZWB()` | `yPDK(NaZf)` | Windows 代理集成配置 |
| `macOSXConfiguration` | `NaZf` | `pvNm()` | `Oezn(NaZf)` | **macOS 代理集成配置（红线）** |
| `mozillaFirefoxConfiguration` | `NaZf` | `cHqo()` | `xGrV(NaZf)` | Firefox 代理集成配置 |

### 4.3 SSL Locations 操作与生效流程（`WmbI` + `Location` + `rkLW`/`IfFh`）

- `com.charlesproxy.config.WmbI`（`LocationPatternConfiguration`）：
  - `ScVR()` -> `List<com.xk72.common.net.eJVD>`（获取底层可变 `ArrayList`）
  - `yPDK(eJVD)` -> `WmbI`（添加一条规则）
  - `yPDK(List<eJVD>)` -> `void`（替换整个列表）
- `com.xk72.common.net.Location`（完全未混淆）：
  - 构造：`new Location(String protocol, String host, String port, String path, String query)` 或 `new Location(protocol, host, int port)` 或 `new Location(protocol, host)`（SSL Location 通常 `protocol = null`, `host = "*"` 或 `"*.example.com"`, `port = "443"` 或 `"*"`）
  - Getter/Setter：`getProtocol()`, `getHost()`, `getPort()`, `getPath()`, `getQuery()` 及对应 setter。
- `com.xk72.common.net.rkLW`（或 `com.charlesproxy.config.IfFh`，均实现 `com.xk72.common.net.eJVD`）：
  - 构造：`new com.xk72.common.net.rkLW(Location loc, boolean enabled)`（或 `new com.charlesproxy.config.IfFh(loc, enabled)`）
  - `xGrV()` -> `Location`
  - `yPDK()` -> `boolean`（是否启用）
  - `yPDK(boolean)` -> 设置启用状态
- **修改 SSL Locations 并立即生效（安全无副作用）**：
  1. 获取 `rZRx proxyCfg = ctx.getConfiguration().yPDK();`
  2. 操作 `proxyCfg.syfP().ScVR()`（Include）或 `proxyCfg.NXNv().ScVR()`（Exclude）增删改 `rkLW`/`IfFh` 元素；
  3. 设置总开关 `proxyCfg.yPDK(true)`（`decryptSSL`）；
  4. 调用 `ctx.getProxyManager().XAGz()` 通知所有代理服务器立即重载 SSL Locations；
  5. （可选）调用 `ctx.getProxyManager().yPDK(locations)` 中断已建立的旧透传隧道，使新连接立即走 MITM；
  6. （可选）调用 `ctx.saveConfig()` 持久化。

### 4.4 其他关键子配置类字段映射

- **RecordingConfiguration (`com.charlesproxy.config.Hist`)**：
  - `yPDK()` / `yPDK(int)` -> `limit`（内存限制 MB）
  - `Oezn()` / `Oezn(int)` -> `maxTransactions`
  - `xGrV()` / `xGrV(int)` -> `maxWebSocketMessages`
  - `ScVR()` / `yPDK(WmbI)` -> `ignoreHosts`（不录制列表）
  - `jwHf()` / `Oezn(WmbI)` -> `recordHosts`（仅录制列表）
- **ThrottlingConfiguration (`com.charlesproxy.config.cHqO`)**：
  - `yPDK()` / `yPDK(double)` -> `bandwidthDown` (kbps)
  - `Oezn()` / `Oezn(double)` -> `bandwidthUp` (kbps)
  - `xGrV()` / `yPDK(int)` -> `utilisationDown` (%)
  - `ScVR()` / `Oezn(int)` -> `utilisationUp` (%)
  - `jwHf()` / `xGrV(int)` -> `latency` (ms)
  - `Yctd()` / `ScVR(int)` -> `reliability` (%)
  - `ZJTz()` / `jwHf(int)` -> `reliabilityBlocksize`
  - `XAGz()` / `Yctd(int)` -> `mtu`
  - `wIUw()` / `ZJTz(int)` -> `lowQuality`
  - `rtIE()` / `XAGz(int)` -> `highQuality`
  - `NZmG()` / `wIUw(int)` -> `stability`
  - `syfP()` -> `iNAU<IfFh>`（`hosts` 限速目标列表），`NXNv()` / `yPDK(boolean)` -> `selectedHosts`（仅限速选中主机）
  - 生效：修改后调用 `proxyManager.Yctd()`（如已开启）或 `proxyManager.yPDK(true)` 开启。
- **DNSConfiguration (`com.charlesproxy.config.RgHX`)**：
  - `yPDK()` / `yPDK(boolean)` -> `preferIPv6addresses`；生效：`proxyManager.wIUw()`。
- **AccessControlConfiguration (`com.charlesproxy.config.eJVD`)**：
  - `Oezn()` / `yPDK(boolean)` -> `warn`（新 IP 弹窗询问开关，无头/自动化建议置 `false`）
  - `yPDK()` / `yPDK(List<IPRange>)` -> `ipRanges`（允许访问的 `com.charlesproxy.lib.IPRange` 列表，构造 `new IPRange("0.0.0.0/0")` 或 `"192.168.1.0/24"`）
  - 生效：`proxyManager.xGrV()`。
- **ExternalProxyConfiguration (`com.charlesproxy.config.TYQi`)**：
  - `xGrV()` / `yPDK(boolean)` -> `enabled`
  - `ScVR()` / `Oezn(boolean)` -> `alwaysBypassLocalhost`
  - `Oezn()` / `yPDK(List<String>)` -> `bypassDomains`
  - `yPDK()` -> `Map<String, com.xk72.proxy.eJVD>`（key 为 `"http"`, `"https"`, `"socks"` 等协议名）；`yPDK(String proto)` / `yPDK(String proto, eJVD)`
  - 生效：`proxyManager.ZJTz()`。
- **ExternalDNSResolverConfiguration (`com.charlesproxy.config.UcXo`)**：
  - `yPDK()` / `yPDK(boolean)` -> `enabled`
  - `Oezn()` / `Oezn(boolean)` -> `selectedLocations`
  - `xGrV()` / `yPDK(String)` -> `externalResolverAddress`（如 `"8.8.8.8"`）
  - `ScVR()` / `yPDK(WmbI)` -> `locations`
  - 生效：`proxyManager.rtIE()`。
- **RemoteControlConfiguration / Web Interface (`com.charlesproxy.config.Asoi`)**：
  - `yPDK()` / `yPDK(boolean)` -> `enabled`
  - `Oezn()` / `Oezn(boolean)` -> `allowAnonymous`
  - `xGrV()` / `yPDK(List<wbdV>)` -> `users`

---

## 5. 全部 Tools 类 (`com.charlesproxy.tools.*`)

### 5.1 统一操作模式（未混淆 SPI 基类）

所有工具均通过 `CharlesContext.getInstance().getTool(XxxTool.class)` 获取，并遵循统一接口：
- **查询启用状态**：`tool.isActive()`（`boolean`）
- **启停总开关**：`tool.activate(boolean enable)`（自动更新配置并注册/注销 `CharlesToolFilter`）
- **获取配置对象**：`((AbstractCharlesTool) tool).getConfiguration()` -> 返回对应的 `BtIx` 配置对象（具体类型也可通过 `tool.getConfigurationClass()` 获取）
- **规则修改后立即生效**：修改配置对象里的规则列表后，调用 **`tool.update()`**（刷新底层 `CharlesToolFilter`）+ 可选 `context.saveConfig()` 持久化。

### 5.2 全部 Tools 配置类与规则条目精确映射

#### (1) Map Local — `com.charlesproxy.tools.MapLocalTool`
- 配置类：`com.charlesproxy.tools.HoYV`（继承 `AbstractEnabledToolConfiguration`）
  - `yPDK()` -> `List<com.charlesproxy.tools.UcXo>` (`mappings`)，`yPDK(List<UcXo>)`
- 规则条目：`com.charlesproxy.tools.UcXo` (`MapLocalMapping`)
  - 构造：`new UcXo()`
  - `sourceLocation` (`Location`): getter `Oezn()` / `xGrV()`, setter `yPDK(Location)`
  - `dest` (`String`, 本地文件路径): getter `ScVR()`, setter `yPDK(String)`
  - `enabled` (`boolean`): getter `yPDK()`, setter `yPDK(boolean)`
  - `caseSensitive` (`boolean`): getter `Yctd()`, setter `Oezn(boolean)`

#### (2) Map Remote — `com.charlesproxy.tools.MapTool`
- 配置类：`com.charlesproxy.tools.txRh`（继承 `AbstractEnabledToolConfiguration`）
  - `yPDK()` -> `List<com.charlesproxy.tools.iNAU>` (`mappings`)，`yPDK(List<iNAU>)`
- 规则条目：`com.charlesproxy.tools.iNAU` (`MapMapping`)
  - 构造：`new iNAU()`
  - `sourceLocation` (`Location`): getter `Oezn()` / `xGrV()`, setter `yPDK(Location)`
  - `destLocation` (`Location`): getter `ScVR()`, setter `Oezn(Location)`
  - `preserveHostHeader` (`boolean`): getter `Yctd()`, setter `Oezn(boolean)`
  - `preserveBasePath` (`boolean`): getter `ZJTz()`, setter `xGrV(boolean)`
  - `enabled` (`boolean`): getter `yPDK()`, setter `yPDK(boolean)`

#### (3) Rewrite — `com.charlesproxy.tools.rewrite.RewriteTool`
- 配置类：`com.charlesproxy.tools.rewrite.rkLW`（继承 `AbstractEnabledToolConfiguration`）
  - `yPDK()` / `yPDK(boolean)` -> `debugging`
  - `Oezn()` / `yPDK(List<ATmO>)` -> `sets` (`List<RewriteSet>`)
- 规则集：`com.charlesproxy.tools.rewrite.ATmO` (`RewriteSet`)
  - `active` (`boolean`): getter `xGrV()`, setter `yPDK(boolean)`
  - `name` (`String`): getter `ScVR()`, setter `yPDK(String)`
  - `hosts` (`WmbI`): getter `jwHf()`, setter `yPDK(WmbI)`
  - `rules` (`List<com.charlesproxy.tools.rewrite.fgXo>`): getter `Yctd()`, setter `yPDK(List<fgXo>)`
- 单条规则：`com.charlesproxy.tools.rewrite.fgXo` (`RewriteRule`)
  - `ruleType` (`int`) 常量表（`fgXo.yPDK(String)` 可由名称反查 int，或直接用以下常量）：
    - `1` = `"Add Header"`, `3` = `"Modify Header"`, `2` = `"Remove Header"`, `4` = `"Host"`, `5` = `"Path"`, `6` = `"URL"`, `8` = `"Add Query Param"`, `9` = `"Modify Query Param"`, `10` = `"Remove Query Param"`, `11` = `"Response Status"`, `7` = `"Body"`
  - 字段顺序与 getter/setter：
    - `active` (`xGrV`): `wIUw()` / `yPDK(boolean)`
    - `ruleType` (`ScVR`): `rtIE()` / `Oezn(int)`
    - `matchHeader` (`jwHf`): `NZmG()` / `Oezn(String)`
    - `matchValue` (`Yctd`): `ript()` / `xGrV(String)`
    - `matchHeaderRegex` (`ZJTz`): `syfP()` / `Oezn(boolean)`
    - `matchValueRegex` (`XAGz`): `NXNv()` / `xGrV(boolean)`
    - `matchRequest` (`wIUw`): `Yctd()` / `ScVR(boolean)`
    - `matchResponse` (`rtIE`): `ZJTz()` / `jwHf(boolean)`
    - `newHeader` (`NZmG`): `iIEW()` / `ScVR(String)`
    - `newValue` (`ript`): `nFvY()` / `jwHf(String)`
    - `newHeaderRegex` (`syfP`): `Lczu()` / `Yctd(boolean)`
    - `newValueRegex` (`NXNv`): `bYhh()` / `ZJTz(boolean)`
    - `matchWholeValue` (`iIEW`): `RZWB()` / `XAGz(boolean)`
    - `caseSensitive` (`nFvY`, `Boolean`): `XAGz()` / `yPDK(Boolean)`
    - `replaceType` (`Lczu`, `int`, 1=Replace first / 2=Replace all): `pvNm()` / `xGrV(int)`

#### (4) Breakpoints — `com.charlesproxy.tools.breakpoints.BreakpointsTool`（含无 GUI 挂起拦截机制）
- 配置类：`com.charlesproxy.tools.breakpoints.LuPG`
  - `yPDK()` -> `List<com.charlesproxy.tools.breakpoints.yAtU>` (`breakpoints`)，`yPDK(List<yAtU>)`
- 规则条目：`com.charlesproxy.tools.breakpoints.yAtU` (`Breakpoint`)
  - `location` (`Location`): `xGrV()` / `yPDK(Location)`
  - `method` (`String`, 如 `"GET"`/`"POST"`/`null` 匹配全部): `Oezn()` / `yPDK(String)`
  - `request` (`boolean`): `ScVR()` / `Oezn(boolean)`
  - `response` (`boolean`): `Yctd()` / `xGrV(boolean)`
  - `enabled` (`boolean`): `yPDK()` / `yPDK(boolean)`
- **⚡ 原生挂起拦截机制（供 MCP 无 GUI 断点直接复用）**：
  - Charles 自身的 `BreakpointsTool` 过滤器 (`com.charlesproxy.tools.breakpoints.fgXo`) 在命中时会弹 Swing 窗口 (`BreakpointsFrame`) 并调用 `Object.wait()` 阻塞代理线程。
  - **MCP 最佳实践**：注册自己的 `OrderedProxyListener`（`getOrder() = Integer.MAX_VALUE - 2`），不依赖 Swing UI，复用 Charles 完全相同的底层协议：
    1. `receivedRequestHeader(ProxyEvent e)`：命中请求断点规则 -> 调用 `e.setBufferRequestBody()`；
    2. `receivedRequest(ProxyEvent e)`：读取 `e.getRequestHeader()` 与 `e.getReceivingBuffer()[0..getReceivingBufferLength()]`，存入待决队列并通过 `CompletableFuture.get(timeout)` 阻塞当前代理线程；
       - 放行（Execute/Continue）：将修改后的 `method`、`file`、`HttpFields`（`e.setRequestHeader(...)`）、`body`（`e.setReceivingBuffer(bytes)` + `e.setReceivingBufferLength(bytes.length)`）写回 `ProxyEvent` 并正常返回；
       - 中止（Abort）：抛出 `com.xk72.proxy.ProxyException("Request aborted by breakpoint")`（或 `RuntimeException`），代理层会立即终止事务；
    3. `receivedResponseHeader(ProxyEvent e)`：命中响应断点规则 -> 调用 `e.setBufferResponseBody()` + `e.setWantResponseBodyDecoded()`；
    4. `receivedResponse(ProxyEvent e)`：读取已解码的响应体，挂起等待 -> 修改 `e.setResponseHeader(...)` / `e.setReceivingBuffer(...)` / `e.setReceivingBufferLength(...)` 放行，或抛异常 Abort。

#### (5) DNS Spoofing — `com.charlesproxy.tools.DNSSpoofingTool`
- 配置类：`com.charlesproxy.tools.gCbV`
  - `yPDK()` -> `List<com.charlesproxy.tools.JovI>` (`spoofs`)，`yPDK(List<JovI>)`
- 规则条目：`com.charlesproxy.tools.JovI` (`DNSSpoof`)
  - `name` (`String`, 域名): `Oezn()` / `yPDK(String)`
  - `address` (`String`, 目标 IP): `ScVR()` / `Oezn(String)`
  - `enabled` (`boolean`): `yPDK()` / `yPDK(boolean)`

#### (6) Blacklist & Whitelist — `BlacklistTool` / `WhitelistTool`
- 公共基类配置：`com.charlesproxy.tools.lib.AbstractSelectedHostsToolConfiguration`（**完全未混淆！**）：
  - `getLocations()` / `setLocations(WmbI)`（规则列表）
  - `isUseSelectedLocations()` / `setUseSelectedLocations(boolean)`
  - `selectLocation(Location)` / `deselectLocation(Location)`
- `BlacklistTool` 配置类：`com.charlesproxy.tools.BlacklistTool$BlacklistConfiguration`（继承上述基类）
  - 额外字段 `action` (`int`): `yPDK()` / `yPDK(int)`（`0` = Drop connection，`1` = 403 Forbidden）
- `WhitelistTool` 配置类：`com.charlesproxy.tools.kPRU`（直接继承 `BlacklistConfiguration`，同样拥有 `getLocations()` 和 `action`）

#### (7) No Caching / Block Cookies / Client Process
- 均继承自 `com.charlesproxy.tools.AbstractSimpleFilterTool`，配置类均为 `com.charlesproxy.tools.eJVD`（继承 `AbstractSelectedHostsToolConfiguration`）。
- 直接使用未混淆方法：`getLocations()` / `setLocations(WmbI)`、`isUseSelectedLocations()` / `setUseSelectedLocations(boolean)`、`selectLocation(Location)`、`deselectLocation(Location)`，再调用 `tool.activate(true)` + `tool.update()`。

#### (8) Port Forwarding — `com.charlesproxy.tools.PortForwardingTool`
- 配置类：`com.charlesproxy.tools.tsRP`
  - `active` (`boolean`): `yPDK()` / `yPDK(boolean)`
  - `portForwardings` (`List<com.charlesproxy.tools.PlyG>`): `Oezn()` / `yPDK(List<PlyG>)`
- 规则条目：`com.charlesproxy.tools.PlyG`（经 `Asoi` 序列化类核实）
  - `sourcePort` (`Integer`, `yPDK`): `Oezn()` / `yPDK(Integer)`
  - `endPort` (`Integer`, `Oezn`): `xGrV()` / `Oezn(Integer)`
  - `destPort` (`Integer`, `xGrV`): `ScVR()` / `xGrV(Integer)`
  - `destHost` (`String`, `ScVR`): `jwHf()` / `yPDK(String)`
  - `sourceAddress` (`String`, `jwHf`): `Yctd()` / `Oezn(String)`
  - `type` (`String`, `Yctd`, `"TCP"`/`"UDP"`): `ZJTz()` / `xGrV(String)`
  - `enabled` (`boolean`, `ZJTz`): `yPDK()` / `yPDK(boolean)`

#### (9) Reverse Proxies — `com.charlesproxy.tools.ReverseProxiesTool`
- 配置类：`com.charlesproxy.tools.vnmJ`
  - `active` (`boolean`): `yPDK()` / `yPDK(boolean)`
  - `reverseProxies` (`List<com.charlesproxy.tools.WSsX>`): `Oezn()` / `yPDK(List<WSsX>)`
- 规则条目：`com.charlesproxy.tools.WSsX`（经 `cHqO` 序列化类核实）
  - `sourcePort` (`Integer`, `yPDK`): `ScVR()` / `yPDK(Integer)`
  - `destPort` (`Integer`, `Oezn`): `jwHf()` / `Oezn(Integer)`
  - `destHost` (`String`, `xGrV`): `Yctd()` / `yPDK(String)`
  - `sourceAddress` (`String`, `ScVR`): `ZJTz()` / `Oezn(String)`
  - `rewriteRedirects` (`boolean`, `jwHf`): `XAGz()` / `Oezn(boolean)`
  - `preserveHostHeader` (`boolean`, `Yctd`): `wIUw()` / `xGrV(boolean)`
  - `enabled` (`boolean`, `ZJTz`): `yPDK()` / `yPDK(boolean)`

#### (10) Mirror — `com.charlesproxy.tools.MirrorTool`
- 配置类：`com.charlesproxy.tools.sNKj`（继承 `AbstractSelectedHostsToolConfiguration`）
  - `savePath` (`String`): `yPDK()` / `yPDK(String)`
  - 目标主机沿用基类未混淆 `getLocations()` / `setUseSelectedLocations(boolean)`。

#### (11) Auto Save — `com.charlesproxy.tools.AutoSaveTool`
- 配置类：`com.charlesproxy.tools.dEuo`（继承 `AbstractEnabledToolConfiguration`）
  - `enableOnStartup` (`boolean`): `yPDK()` / `yPDK(boolean)`
  - `saveLowMem` (`boolean`): `Oezn()` / `Oezn(boolean)`
  - `startOnMultiple` (`boolean`): `xGrV()` / `xGrV(boolean)`
  - `savePath` (`String`): `ScVR()` / `yPDK(String)`
  - `savePeriod` (`int`, 分钟): `jwHf()` / `yPDK(int)`
  - `exporter` (`String`, 如 `"chls"` / `"chlsj"`): `Yctd()` / `Oezn(String)`

#### (12) Compose / Repeat / Advanced Repeat
- `ComposeTool`、`RepeatTool`、`AdvancedRepeatTool` 均继承 `ActionOnlyCharlesTool`（UI 动作包装，无持久化配置）。
- 底层重发执行器：`com.charlesproxy.ujtT.kbXb`（构造接收 `com.charlesproxy.model.Wtxy` 或 `LuPG[]`，调用 `yPDK()` 触发重放）。
- **MCP 最佳实践（Compose / Repeat）**：对于 MCP 的 `compose_request` / `repeat_request`，建议直接通过 `java.net.http.HttpClient`（JDK 25 内置）将请求发往 Charles 本地监听端口 `127.0.0.1:<proxyManager.ScVR()>`，这样：
  1. 完全绕开 Swing UI / `Wtxy` 内部树节点依赖；
  2. 自动经过 Charles 全部工具链（Rewrite / Map Local / Map Remote / Throttling / Breakpoints / SSL Proxying）并自动被录制和捕获！

---

## 6. Session / FileManager 与导出 (`.chls` / `.chlsj` / `.har`)

### 6.1 FileManager (`com.charlesproxy.BtIx` -> 实现类 `com.charlesproxy.DqeP`)

通过 `CharlesContext.getInstance().getFileManager()` 获取：

| 功能 | 精确签名 (`BtIx`) | 说明 |
|---|---|---|
| 新建 Session | `com.charlesproxy.model.vuof yPDK()` | 创建新空白 Session 并通知监听器 |
| 打开 Session 文件 | `com.charlesproxy.model.vuof yPDK(java.io.File)` | 支持 `.chls`、`.chlsj`、`.chlsx`、`.har` 等格式自动识别 |
| 批量打开 | `Collection<vuof> yPDK(List<File>)` | 批量加载多个会话文件 |
| 保存 Session 为 `.chls` | `boolean yPDK(com.charlesproxy.model.vuof, java.io.File)` | 将指定 Session 保存到文件 |

### 6.2 Session (`com.charlesproxy.model.vuof`) 常用方法

- **获取当前正在录制的 Session**：`com.charlesproxy.model.vuof session = context.getProxyManager().NXNv();`
- **清空当前 Session**：`session.Lczu();`（线程安全清空所有事务节点和映射表）
- **切换录制到新建 Session**：`vuof s = context.getFileManager().yPDK(); context.getProxyManager().yPDK(s);`
- **获取根节点下所有子节点**：`session.RZWB()` -> `List<com.charlesproxy.model.LuPG>`

### 6.3 原生导出器 (`com.charlesproxy.export.*`)

所有导出器均继承 `com.charlesproxy.export.IoGp`，**一行代码即可将 `vuof`（Session）导出为任意格式**：

| 导出格式 | 扩展名 (`Oezn()`) | 精确类名 | 导出调用签名 |
|---|---|---|---|
| **Charles Session** | `"chls"` | `com.charlesproxy.export.eZEl` | `new com.charlesproxy.export.eZEl().yPDK(session, outputStream)` |
| **JSON Session** | `"chlsj"` | `com.charlesproxy.export.ATmO` | `new com.charlesproxy.export.ATmO().yPDK(session, outputStream)` |
| **HTTP Archive (HAR)** | `"har"` | `com.charlesproxy.export.ajWk` | `new com.charlesproxy.export.ajWk().yPDK(session, outputStream)` |
| **XML Session** | `"chlsx"` | `com.charlesproxy.export.vuof` | `new com.charlesproxy.export.vuof().yPDK(session, outputStream)` |

> `IoGp.yPDK(vuof session, OutputStream out)` 内部会自动构造 `com.charlesproxy.model.sNKj` 遍历器遍历整个 `session` 并写入 `out`。

---

## 7. 跨小版本反射定位总策略（兼容 5.2.x / 5.3.x）

Charles 使用 ZKM 类/方法名混淆（`yPDK`, `Oezn`, `xGrV`, `ScVR`, `jwHf`, `Yctd`, `ZJTz`, `XAGz`, `wIUw`...），但保留了：
1. **全部核心 API 入口与数据模型类名/方法名**：`CharlesContext`、`ProxyListener`、`ProxyAdapter`、`OrderedProxyListener`、`ProxyEvent`、`Fields`、`HttpFields`、`WebSocketMessage`、`Transaction`、`Location`、`CharlesTool`、`AbstractCharlesTool`、`AbstractEnabledToolConfiguration`、`AbstractSelectedHostsToolConfiguration`、`MapLocalTool`、`MapTool`、`RewriteTool`、`BreakpointsTool`、`DNSSpoofingTool`、`BlacklistTool`、`WhitelistTool`、`NoCachingTool`、`BlockCookiesTool`、`PortForwardingTool`、`ReverseProxiesTool`、`MirrorTool`、`AutoSaveTool`。
2. **Lombok `toString()` 元数据**：几乎所有混淆 Config/Rule 类的 `toString()` 均输出 `RealClassName(field1=..., field2=...)`，可用于运行时自校验！
3. **推荐封装 `CharlesApiResolver`**：
   - **快速路径**：优先按本映射表的 5.2.2 精确签名缓存 `MethodHandle` / `Method`；
   - **降级反射路径**：若某方法 `NoSuchMethodException`，按特征匹配：
     - 子配置类：遍历 `Configuration` 无参 getter，匹配返回对象 `toString()` 前缀（如 `"ProxyConfiguration("`）；
     - 规则列表：在 Tool 的 `getConfiguration()` 对象中查找唯一返回 `java.util.List` 的无参 public 方法（或 `WmbI` 中的 `List` getter）；
     - 导出器：扫描 `com.charlesproxy.export.*` 中继承 `IoGp` 且无参 `String` 方法返回 `"chls"` / `"chlsj"` / `"har"` 的类；
     - 端口/开关：按唯一参数类型 `(boolean)` / `(ProxyListener)` / `(Session)` 及字节码/行为特征定位。


---

## 8. Windows 系统代理映射 (`com.charlesproxy.windows.*` & `rZRx.RZWB()`)

### 8.1 Windows Proxy 管理器 (`com.charlesproxy.windows.eJVD`)

Logger 名：`"com.charlesproxy.windows.WindowsProxyManager"`。与 macOS 的实例单例 (`Innl.Oezn()`) 不同，**Windows 代理管理器全部为 `public static` 方法**，底层通过 JNI 类 `com.charlesproxy.windows.WindowsProxySettingsImpl`（加载 `charles.dll`）操作 WinINet 注册表与拨号/VPN 连接。

| 功能 | 精确签名（Charles 5.2.2） | 字节码确认语义 |
|---|---|---|
| Native 能力是否可用 | `public static boolean yPDK()` | 委托 `com.charlesproxy.windows.rkLW.yPDK()`（是否成功加载 `charles.dll`） |
| **查询 Windows Proxy 是否开启** | `public static boolean xGrV()` | 直接读取静态布尔字段 `xGrV` (`enabled`) |
| **开启 Windows Proxy（⚠️红线）** | `public static void yPDK(int httpPort, int socksPort, List<String> bypassDomains)` | 备份原 WinINet 配置到静态 `Map Oezn`，随后对默认连接与全部 `getWindowsConnections()` 设置代理并置 `xGrV = true` |
| **关闭 Windows Proxy（恢复原代理）** | `public static void Oezn()` | 当 `rkLW.yPDK() && Oezn != null && xGrV == true` 时恢复所有连接原代理设置，并置 `xGrV = false` |
| 经 `FjuT` 快捷开启（⚠️红线） | `public static boolean com.charlesproxy.FjuT.yPDK()` | 读取 `rZRx.RZWB()` 的 `useHTTP`/`useSOCKS`、当前 HTTP/SOCKS 端口和 `bypassDomains`，直接调用 `windows.eJVD.yPDK(httpPort, socksPort, bypassDomains)` |

> **JNI 底层未混淆类**：
> - `com.charlesproxy.windows.WindowsProxySettings`：`getFlags()` / `setFlags(int)`、`getProxyServer()` / `setProxyServer(String)`、`getProxyBypass()` / `setProxyBypass(String)`（`PROXY_TYPE_DIRECT = 1`, `PROXY_TYPE_PROXY = 2`, 启用时 flags 设 `3`）。
> - `com.charlesproxy.windows.WindowsProxySettingsImpl`：`getWindowsProxy(String)`、`setWindowsProxy(String, WindowsProxySettings)`、`getWindowsConnections()`。

### 8.2 `windowsConfiguration` (`rZRx.RZWB()`) 与自动开启暗坑

1. **`rZRx.RZWB()`** 返回 `com.charlesproxy.config.NaZf`（与 `macOSXConfiguration = rZRx.pvNm()` 为同一配置类 `ProxyConfiguration.IntegrationConfiguration`）：
   - `yPDK()` / `yPDK(boolean)` -> `useHTTP`
   - `Oezn()` / `Oezn(boolean)` -> `useSOCKS`
   - `xGrV()` / `xGrV(boolean)` -> **`enableAtStartup`**（默认 `true`，启动时 `FjuT.yPDK(CharlesContext)` 检查若为 `true` 会自动调用 `FjuT.yPDK()` 开启 Windows 系统代理！）
2. **⚠️ 同款自动触发暗坑 (`com.charlesproxy.iNAU`)**：
   - 监听 `configuration` 的 `"proxyConfiguration"` 属性变更，在 `proxyManager.XAGz()` 之后依次**无条件调用**：
     1. `FjuT.yPDK()`（开启 Windows Proxy）
     2. `FjuT.Oezn()`（开启 macOS Proxy）
     3. `FjuT.xGrV()`（开启 Firefox Proxy）
   - **跨平台安全规范**：
     - 任何时候绝不调用 `configuration.yPDK(rZRx)`，始终原地修改 `rZRx` 后直调 `proxyManager.XAGz()`；
     - 启动期防护需同时覆盖 Windows：将 `rZRx.RZWB().xGrV(false)`（关闭 `windowsConfiguration.enableAtStartup`），并在启动前数秒轮询检查 `com.charlesproxy.windows.eJVD.xGrV()`，若为 `true` 立即调用 `com.charlesproxy.windows.eJVD.Oezn()` 恢复系统代理。

### 8.3 Windows Proxy 跨版本反射定位策略
- 精确类：`com.charlesproxy.windows.eJVD`（Charles 4.x 回退搜索 `com.xk72.charles.windows.*` 中含 `static Map<String, WindowsProxySettings>` 字段的类）。
- 方法特征匹配（均为 `public static`）：
  - `enable`：唯一参数签名为 `(int, int, java.util.List)` 且返回 `void`；
  - `disable`：唯一无参且返回 `void`；
  - `isAvailable` vs `isEnabled`：仅有的两个无参返回 `boolean` 的静态方法；其中 `isEnabled` 对应直接读本类静态 `boolean` 字段（在 Charles 5.2.2 为 `xGrV()`），`isAvailable` 对应调用 Native 加载类（在 5.2.2 为 `yPDK()`）。
- `rZRx` 中三个 `NaZf` 字段声明顺序固定为：**第 1 个 `windowsConfiguration` (`RZWB()`)、第 2 个 `macOSXConfiguration` (`pvNm()`)、第 3 个 `mozillaFirefoxConfiguration` (`cHqo()`)**，也可通过 `rZRx.toString()` 顺序交叉校验。

---

## 9. Charles 4.x vs 5.x 核心差异与跨版本兼容指南

| 维度 | Charles 4.x（如 4.6.x） | Charles 5.x（5.0 ~ 5.2.2+） | 兼容适配策略 |
|---|---|---|---|
| **主应用根包名** | `com.xk72.charles.*`（如 `com.xk72.charles.CharlesContext`、`com.xk72.charles.config.*`、`com.xk72.charles.tools.*`、`com.xk72.charles.windows.*`、`com.xk72.charles.macos.*`） | `com.charlesproxy.*`（全面重命名） | `CharlesContext` 按顺序探测 `com.charlesproxy.CharlesContext` -> `com.xk72.charles.CharlesContext`；包前缀动态取 `contextClass.getPackage().getName()` |
| **底层代理内核包** | `com.xk72.proxy.*`、`com.xk72.common.net.Location`、`com.xk72.charles.model.Transaction` | **完全保持不变**（仍为 `com.xk72.proxy.*`、`com.xk72.common.net.Location`、`com.xk72.charles.model.Transaction`） | 抓包监听（`ProxyListener` / `ProxyEvent` / `HttpFields` / `WebSocketMessage`）可直接跨 4.x & 5.x 复用 |
| **JVM 与 JPMS 模块** | 非模块化 classpath（JDK 11/17），无 `com.charlesproxy` 命名模块 | 内置精简 JRE 21/25，主模块名 `com.charlesproxy`，移除 `jdk.httpserver` / `java.instrument` | 启动脚本检测安装目录是否含模块化 `jmods`/`lib/modules` 或 Charles 5.x 特征：5.x 传入 `--add-modules=com.google.gson` 与 `--add-opens=com.charlesproxy/<pkg>=ALL-UNNAMED`；4.x 仅传 `-Djava.class.path=...` 与 `-Djava.util.logging.config.class=...` |
| **混淆短名称** | ZKM 混淆，短名称随每个版本变化 | ZKM 混淆，5.2.2 精确映射见第 1~8 节 | 全部采用 **5.2.2 精确名快速路径 + 签名/类型/Lombok `toString()` 特征动态回退** |
| **系统代理控制** | `com.xk72.charles.macos.*` / `com.xk72.charles.windows.*` | `com.charlesproxy.macos.Innl` / `com.charlesproxy.windows.eJVD` | 按 `os.name`（Mac / Windows / Linux）分发，包前缀跟随 `CharlesContext` 动态推导，Linux 返回明确不支持提示并跳过系统代理操作 |
