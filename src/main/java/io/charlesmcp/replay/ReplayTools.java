package io.charlesmcp.replay;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import io.charlesmcp.mcp.JsonRpcModels;
import io.charlesmcp.mcp.McpTool;
import io.charlesmcp.mcp.McpToolRegistry;
import io.charlesmcp.traffic.TcpChunkRecord;
import io.charlesmcp.traffic.TrafficRecord;
import io.charlesmcp.traffic.TrafficStore;
import io.charlesmcp.traffic.WsFrameRecord;

import javax.net.ssl.HostnameVerifier;
import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;
import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.IntSupplier;

/**
 * 主动发包与重放工具：request_compose 与 request_repeat。
 * 支持 HTTP/HTTPS、WebSocket (ws/wss)、Raw TCP（含 SOCKS5 代理透传）。
 */
public final class ReplayTools {

    private ReplayTools() {}

    public static void registerAll(McpToolRegistry registry, TrafficStore store,
                                   IntSupplier httpProxyPortSupplier, IntSupplier socksProxyPortSupplier) {
        IntSupplier httpPort = httpProxyPortSupplier != null ? httpProxyPortSupplier : () -> 8888;
        IntSupplier socksPort = socksProxyPortSupplier != null ? socksProxyPortSupplier : () -> 8889;
        registry.register(new RequestComposeTool(httpPort, socksPort));
        registry.register(new RequestRepeatTool(store, httpPort, socksPort));
    }

    // =========================================================================
    // request_compose
    // =========================================================================

    private static final class RequestComposeTool implements McpTool {
        private final IntSupplier httpProxyPortSupplier;
        private final IntSupplier socksProxyPortSupplier;

        RequestComposeTool(IntSupplier httpProxyPortSupplier, IntSupplier socksProxyPortSupplier) {
            this.httpProxyPortSupplier = httpProxyPortSupplier;
            this.socksProxyPortSupplier = socksProxyPortSupplier;
        }

        @Override
        public String name() {
            return "request_compose";
        }

        @Override
        public String description() {
            return "Compose and send a new HTTP/HTTPS, WebSocket (ws/wss), or Raw TCP request, optionally routed through Charles proxy.";
        }

        @Override
        public JsonObject inputSchema() {
            return JsonRpcModels.schema()
                    .strEnum("protocol", "Protocol: http, https, ws, wss, tcp (auto-detected from url if omitted)", "http", "https", "ws", "wss", "tcp")
                    .str("url", "Target URL for HTTP/HTTPS/WS/WSS (e.g. https://example.com/api or ws://127.0.0.1:9000/ws)")
                    .str("method", "HTTP method (default GET)")
                    .str("host", "Target host for Raw TCP (or fallback if url omitted)")
                    .integer("port", "Target port for Raw TCP")
                    .obj("headers", "Key-value map of request headers")
                    .str("body", "UTF-8 request body (or single WebSocket text frame / TCP payload)")
                    .str("body_base64", "Base64-encoded binary body (takes precedence over body)")
                    .str("body_hex", "Hex-encoded binary payload (for TCP)")
                    .arr("messages", "WebSocket messages to send (array of strings)", "string")
                    .integer("expect_frames", "Max WebSocket frames to read back before closing (default 3)")
                    .bool("via_charles", "Route through Charles local proxy (default true for HTTP/HTTPS, optional for WS/TCP)")
                    .integer("proxy_port", "Override Charles proxy port (default auto-detected)")
                    .bool("follow_redirects", "Follow HTTP 3xx redirects (default false)")
                    .bool("insecure_tls", "Accept self-signed / Charles CA certificates (default true)")
                    .integer("timeout_ms", "Connect/read timeout in milliseconds (default 15000)")
                    .integer("max_response_chars", "Max response body chars returned (default 8192)")
                    .build();
        }

        @Override
        public Object execute(JsonObject args) throws Exception {
            String protocol = JsonRpcModels.optString(args, "protocol", null);
            String url = JsonRpcModels.optString(args, "url", null);

            if (protocol == null || protocol.isEmpty()) {
                if (url != null) {
                    String u = url.toLowerCase(Locale.ROOT);
                    if (u.startsWith("https://")) protocol = "https";
                    else if (u.startsWith("http://")) protocol = "http";
                    else if (u.startsWith("wss://")) protocol = "wss";
                    else if (u.startsWith("ws://")) protocol = "ws";
                    else protocol = "http";
                } else {
                    protocol = "tcp";
                }
            } else {
                protocol = protocol.toLowerCase(Locale.ROOT);
            }

            switch (protocol) {
                case "http":
                case "https":
                    return sendHttp(args, httpProxyPortSupplier.getAsInt());
                case "ws":
                case "wss":
                    return sendWebSocket(args, httpProxyPortSupplier.getAsInt());
                case "tcp":
                    return sendRawTcp(args, socksProxyPortSupplier.getAsInt());
                default:
                    throw new IllegalArgumentException("Unsupported protocol: " + protocol);
            }
        }
    }

    // =========================================================================
    // request_repeat
    // =========================================================================

    private static final class RequestRepeatTool implements McpTool {
        private final TrafficStore store;
        private final IntSupplier httpProxyPortSupplier;
        private final IntSupplier socksProxyPortSupplier;

        RequestRepeatTool(TrafficStore store, IntSupplier httpProxyPortSupplier, IntSupplier socksProxyPortSupplier) {
            this.store = store;
            this.httpProxyPortSupplier = httpProxyPortSupplier;
            this.socksProxyPortSupplier = socksProxyPortSupplier;
        }

        @Override
        public String name() {
            return "request_repeat";
        }

        @Override
        public String description() {
            return "Replay a previously captured traffic record (HTTP/HTTPS, WebSocket, or Raw TCP) by its id. Supports Repeat Advanced: overrides, count up to 200, concurrency (1..50), delay_ms, and latency/status statistics (avg/P50/P95/max).";
        }

        @Override
        public JsonObject inputSchema() {
            return JsonRpcModels.schema()
                    .integer("id", "Captured traffic record id from traffic_list")
                    .str("override_url", "Optional new URL to override original")
                    .str("override_method", "Optional HTTP method override")
                    .obj("override_headers", "Optional headers to add/override")
                    .str("override_body", "Optional UTF-8 body override")
                    .str("override_body_base64", "Optional Base64 body override")
                    .integer("count", "Number of times to repeat (default 1, max 200)")
                    .integer("concurrency", "Concurrent worker threads for Repeat Advanced (default 1, max 50)")
                    .integer("delay_ms", "Optional delay in ms between iterations per worker (default 0)")
                    .bool("via_charles", "Route replay through Charles proxy (default true)")
                    .integer("proxy_port", "Override Charles proxy port")
                    .integer("timeout_ms", "Timeout in milliseconds (default 15000)")
                    .integer("max_response_chars", "Max response body chars returned (default 8192)")
                    .required("id")
                    .build();
        }

        @Override
        public Object execute(JsonObject args) throws Exception {
            long id = JsonRpcModels.optLong(args, "id", -1);
            if (id < 0) throw new IllegalArgumentException("Missing required parameter: id");
            TrafficRecord rec = store.get(id);
            if (rec == null) throw new IllegalArgumentException("Traffic record not found: " + id);

            int count = Math.max(1, Math.min(JsonRpcModels.optInt(args, "count", 1), 200));
            int concurrency = Math.max(1, Math.min(JsonRpcModels.optInt(args, "concurrency", 1), Math.min(count, 50)));
            long delayMs = Math.max(0L, Math.min(JsonRpcModels.optLong(args, "delay_ms", 0L), 60_000L));
            JsonObject composed = buildReplayArgs(rec, args);
            int httpPort = httpProxyPortSupplier.getAsInt();
            int socksPort = socksProxyPortSupplier.getAsInt();

            if (count == 1 && concurrency == 1) {
                JsonObject result = dispatchByRecordProtocol(rec, composed, httpPort, socksPort);
                result.addProperty("replayedFromId", id);
                return result;
            }

            long batchStart = System.currentTimeMillis();
            java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newFixedThreadPool(concurrency, r -> {
                Thread t = new Thread(r, "charles-mcp-repeat-worker");
                t.setDaemon(true);
                return t;
            });
            List<java.util.concurrent.Future<JsonObject>> futures = new ArrayList<>(count);
            java.util.concurrent.atomic.AtomicInteger nextIdx = new java.util.concurrent.atomic.AtomicInteger(0);
            try {
                for (int i = 0; i < count; i++) {
                    futures.add(pool.submit(() -> {
                        int iter = nextIdx.incrementAndGet();
                        if (delayMs > 0 && iter > concurrency) {
                            try { Thread.sleep(delayMs); } catch (InterruptedException ie) { Thread.currentThread().interrupt(); }
                        }
                        long t0 = System.currentTimeMillis();
                        try {
                            JsonObject run = dispatchByRecordProtocol(rec, composed, httpPort, socksPort);
                            run.addProperty("iteration", iter);
                            run.addProperty("ok", true);
                            if (!run.has("durationMs")) {
                                run.addProperty("durationMs", System.currentTimeMillis() - t0);
                            }
                            return run;
                        } catch (Throwable t) {
                            JsonObject errRun = new JsonObject();
                            errRun.addProperty("iteration", iter);
                            errRun.addProperty("ok", false);
                            errRun.addProperty("error", t.getMessage() != null ? t.getMessage() : t.getClass().getSimpleName());
                            errRun.addProperty("durationMs", System.currentTimeMillis() - t0);
                            return errRun;
                        }
                    }));
                }

                List<Long> durations = new ArrayList<>(count);
                Map<String, Integer> statusCounts = new LinkedHashMap<>();
                int success = 0;
                int failed = 0;
                JsonArray sampleRuns = new JsonArray();
                int maxReturnedRuns = 20;

                for (java.util.concurrent.Future<JsonObject> f : futures) {
                    JsonObject run = f.get();
                    boolean ok = JsonRpcModels.optBool(run, "ok", false);
                    if (ok) success++;
                    else failed++;
                    long dur = JsonRpcModels.optLong(run, "durationMs", 0L);
                    durations.add(dur);
                    int sc = JsonRpcModels.optInt(run, "statusCode", 0);
                    String scKey = sc > 0 ? String.valueOf(sc) : (ok ? "ok" : "error");
                    statusCounts.merge(scKey, 1, Integer::sum);
                    if (sampleRuns.size() < maxReturnedRuns) {
                        sampleRuns.add(run);
                    }
                }

                java.util.Collections.sort(durations);
                long sum = 0;
                for (long d : durations) sum += d;
                double avgMs = durations.isEmpty() ? 0.0 : (sum * 1.0 / durations.size());
                long minMs = durations.isEmpty() ? 0L : durations.get(0);
                long maxMs = durations.isEmpty() ? 0L : durations.get(durations.size() - 1);
                long p50Ms = percentile(durations, 0.50);
                long p95Ms = percentile(durations, 0.95);

                JsonObject statusObj = new JsonObject();
                statusCounts.forEach(statusObj::addProperty);

                JsonObject multi = new JsonObject();
                multi.addProperty("replayedFromId", id);
                multi.addProperty("total", count);
                multi.addProperty("concurrency", concurrency);
                if (delayMs > 0) multi.addProperty("delayMs", delayMs);
                multi.addProperty("success", success);
                multi.addProperty("failed", failed);
                multi.add("statusCounts", statusObj);
                multi.addProperty("totalElapsedMs", System.currentTimeMillis() - batchStart);
                multi.addProperty("minMs", minMs);
                multi.addProperty("avgMs", Math.round(avgMs * 100.0) / 100.0);
                multi.addProperty("p50Ms", p50Ms);
                multi.addProperty("p95Ms", p95Ms);
                multi.addProperty("maxMs", maxMs);
                multi.add("runs", sampleRuns);
                if (count > maxReturnedRuns) {
                    multi.addProperty("runsTruncated", true);
                }
                return multi;
            } finally {
                pool.shutdownNow();
            }
        }

        private static long percentile(List<Long> sorted, double p) {
            if (sorted == null || sorted.isEmpty()) return 0L;
            int idx = (int) Math.ceil(p * sorted.size()) - 1;
            idx = Math.max(0, Math.min(idx, sorted.size() - 1));
            return sorted.get(idx);
        }

        private JsonObject buildReplayArgs(TrafficRecord rec, JsonObject args) {
            JsonObject c = new JsonObject();
            String url = JsonRpcModels.optString(args, "override_url", rec.computeUrl());
            if (url != null && !url.isEmpty()) c.addProperty("url", url);
            String method = JsonRpcModels.optString(args, "override_method", rec.method != null ? rec.method : "GET");
            c.addProperty("method", method);
            if (rec.host != null) c.addProperty("host", rec.host);
            if (rec.port > 0) c.addProperty("port", rec.port);

            // 合并原请求头与覆盖头
            JsonObject mergedHeaders = new JsonObject();
            synchronized (rec.requestHeaders) {
                for (Map.Entry<String, List<String>> e : rec.requestHeaders.entrySet()) {
                    if (e.getKey() == null || e.getValue() == null || e.getValue().isEmpty()) continue;
                    String k = e.getKey();
                    if (k.startsWith(":") || k.equalsIgnoreCase("content-length") || k.equalsIgnoreCase("host")) {
                        continue;
                    }
                    mergedHeaders.addProperty(k, String.join(", ", e.getValue()));
                }
            }
            JsonObject ovHeaders = JsonRpcModels.optObject(args, "override_headers");
            if (ovHeaders != null) {
                for (Map.Entry<String, JsonElement> e : ovHeaders.entrySet()) {
                    if (e.getValue() != null && !e.getValue().isJsonNull()) {
                        mergedHeaders.addProperty(e.getKey(), e.getValue().getAsString());
                    }
                }
            }
            c.add("headers", mergedHeaders);

            String ovBodyB64 = JsonRpcModels.optString(args, "override_body_base64", null);
            String ovBody = JsonRpcModels.optString(args, "override_body", null);
            if (ovBodyB64 != null) {
                c.addProperty("body_base64", ovBodyB64);
            } else if (ovBody != null) {
                c.addProperty("body", ovBody);
            } else if (rec.requestBody != null && rec.requestBody.length > 0) {
                c.addProperty("body_base64", Base64.getEncoder().encodeToString(rec.requestBody));
            } else if ("ws".equalsIgnoreCase(rec.protocol) || "wss".equalsIgnoreCase(rec.protocol)) {
                JsonArray msgs = new JsonArray();
                synchronized (rec.wsFrames) {
                    for (WsFrameRecord f : rec.wsFrames) {
                        if ("client_to_server".equals(f.direction) && f.textPayload != null) {
                            msgs.add(f.textPayload);
                        }
                    }
                }
                if (msgs.size() > 0) c.add("messages", msgs);
            } else if ("tcp".equalsIgnoreCase(rec.protocol) || "socks".equalsIgnoreCase(rec.protocol)) {
                ByteArrayOutputStream baos = new ByteArrayOutputStream();
                synchronized (rec.tcpChunks) {
                    for (TcpChunkRecord chunk : rec.tcpChunks) {
                        if ("client_to_server".equals(chunk.direction) && chunk.data != null) {
                            baos.write(chunk.data, 0, chunk.data.length);
                        }
                    }
                }
                if (baos.size() > 0) {
                    c.addProperty("body_base64", Base64.getEncoder().encodeToString(baos.toByteArray()));
                }
            }

            if (args.has("via_charles")) c.add("via_charles", args.get("via_charles"));
            if (args.has("proxy_port")) c.add("proxy_port", args.get("proxy_port"));
            if (args.has("timeout_ms")) c.add("timeout_ms", args.get("timeout_ms"));
            if (args.has("max_response_chars")) c.add("max_response_chars", args.get("max_response_chars"));
            return c;
        }

        private JsonObject dispatchByRecordProtocol(TrafficRecord rec, JsonObject composed, int httpPort, int socksPort) throws Exception {
            String proto = rec.protocol != null ? rec.protocol.toLowerCase(Locale.ROOT) : "http";
            if ("ws".equals(proto) || "wss".equals(proto)) {
                return sendWebSocket(composed, httpPort);
            } else if ("tcp".equals(proto) || "socks".equals(proto) || "tunnel".equals(proto)) {
                return sendRawTcp(composed, socksPort);
            } else {
                return sendHttp(composed, httpPort);
            }
        }
    }

    // =========================================================================
    // HTTP / HTTPS 发送实现
    // =========================================================================

    private static JsonObject sendHttp(JsonObject args, int defaultHttpProxyPort) throws Exception {
        String urlStr = JsonRpcModels.optString(args, "url", null);
        if (urlStr == null || urlStr.isEmpty()) {
            throw new IllegalArgumentException("Missing required parameter: url");
        }
        String method = JsonRpcModels.optString(args, "method", "GET").toUpperCase(Locale.ROOT);
        boolean viaCharles = JsonRpcModels.optBool(args, "via_charles", true);
        int proxyPort = JsonRpcModels.optInt(args, "proxy_port", defaultHttpProxyPort);
        boolean followRedirects = JsonRpcModels.optBool(args, "follow_redirects", false);
        boolean insecureTls = JsonRpcModels.optBool(args, "insecure_tls", true);
        int timeoutMs = JsonRpcModels.optInt(args, "timeout_ms", 15000);
        int maxRespChars = JsonRpcModels.optInt(args, "max_response_chars", 8192);

        URL url = URI.create(urlStr).toURL();
        HttpURLConnection conn;
        if (viaCharles && proxyPort > 0) {
            Proxy proxy = new Proxy(Proxy.Type.HTTP, new InetSocketAddress("127.0.0.1", proxyPort));
            conn = (HttpURLConnection) url.openConnection(proxy);
        } else {
            conn = (HttpURLConnection) url.openConnection(Proxy.NO_PROXY);
        }

        if (conn instanceof HttpsURLConnection && insecureTls) {
            HttpsURLConnection https = (HttpsURLConnection) conn;
            https.setSSLSocketFactory(createTrustAllSslSocketFactory());
            https.setHostnameVerifier((hostname, session) -> true);
        }

        conn.setRequestMethod(method);
        conn.setInstanceFollowRedirects(followRedirects);
        conn.setConnectTimeout(timeoutMs);
        conn.setReadTimeout(timeoutMs);

        JsonObject headers = JsonRpcModels.optObject(args, "headers");
        if (headers != null) {
            for (Map.Entry<String, JsonElement> e : headers.entrySet()) {
                if (e.getValue() != null && !e.getValue().isJsonNull()) {
                    conn.setRequestProperty(e.getKey(), e.getValue().getAsString());
                }
            }
        }

        byte[] bodyBytes = extractPayloadBytes(args);
        long t0 = System.currentTimeMillis();
        if (bodyBytes != null && bodyBytes.length > 0) {
            conn.setDoOutput(true);
            try (OutputStream os = conn.getOutputStream()) {
                os.write(bodyBytes);
                os.flush();
            }
        }

        int statusCode = conn.getResponseCode();
        String reason = conn.getResponseMessage();
        InputStream respStream = statusCode >= 400 ? conn.getErrorStream() : conn.getInputStream();
        byte[] respBytes = respStream != null ? readAllLimited(respStream, 2 * 1024 * 1024) : new byte[0];
        long durationMs = System.currentTimeMillis() - t0;

        JsonObject respHeaders = new JsonObject();
        for (Map.Entry<String, List<String>> e : conn.getHeaderFields().entrySet()) {
            if (e.getKey() == null) continue;
            List<String> vals = e.getValue();
            if (vals == null || vals.isEmpty()) continue;
            if (vals.size() == 1) respHeaders.addProperty(e.getKey(), vals.get(0));
            else {
                JsonArray arr = new JsonArray();
                for (String v : vals) arr.add(v);
                respHeaders.add(e.getKey(), arr);
            }
        }

        JsonObject res = new JsonObject();
        res.addProperty("protocol", url.getProtocol());
        res.addProperty("url", urlStr);
        res.addProperty("method", method);
        res.addProperty("viaCharles", viaCharles);
        if (viaCharles) res.addProperty("proxyPort", proxyPort);
        res.addProperty("statusCode", statusCode);
        if (reason != null) res.addProperty("responseReason", reason);
        res.addProperty("durationMs", durationMs);
        res.add("responseHeaders", respHeaders);
        res.addProperty("responseSize", respBytes.length);

        String ct = conn.getContentType();
        if (TrafficRecord.isTextContent(ct, respBytes)) {
            String text = new String(respBytes, StandardCharsets.UTF_8);
            if (maxRespChars > 0 && text.length() > maxRespChars) {
                res.addProperty("responseBody", text.substring(0, maxRespChars));
                res.addProperty("truncated", true);
            } else {
                res.addProperty("responseBody", text);
            }
        } else {
            int lim = maxRespChars > 0 ? Math.min(respBytes.length, maxRespChars) : respBytes.length;
            byte[] slice = lim == respBytes.length ? respBytes : java.util.Arrays.copyOf(respBytes, lim);
            res.addProperty("responseBodyBase64", Base64.getEncoder().encodeToString(slice));
            if (lim < respBytes.length) res.addProperty("truncated", true);
        }

        conn.disconnect();
        return res;
    }

    // =========================================================================
    // WebSocket (ws/wss) 发送与接收实现（RFC 6455，纯 Socket）
    // =========================================================================

    private static JsonObject sendWebSocket(JsonObject args, int defaultHttpProxyPort) throws Exception {
        String urlStr = JsonRpcModels.optString(args, "url", null);
        if (urlStr == null || urlStr.isEmpty()) {
            throw new IllegalArgumentException("Missing required parameter: url");
        }
        URI uri = URI.create(urlStr);
        String scheme = uri.getScheme() != null ? uri.getScheme().toLowerCase(Locale.ROOT) : "ws";
        boolean tls = "wss".equals(scheme) || "https".equals(scheme);
        String host = uri.getHost();
        int port = uri.getPort() > 0 ? uri.getPort() : (tls ? 443 : 80);
        String path = (uri.getRawPath() == null || uri.getRawPath().isEmpty()) ? "/" : uri.getRawPath();
        if (uri.getRawQuery() != null && !uri.getRawQuery().isEmpty()) {
            path = path + "?" + uri.getRawQuery();
        }

        boolean viaCharles = JsonRpcModels.optBool(args, "via_charles", true);
        int proxyPort = JsonRpcModels.optInt(args, "proxy_port", defaultHttpProxyPort);
        boolean insecureTls = JsonRpcModels.optBool(args, "insecure_tls", true);
        int timeoutMs = JsonRpcModels.optInt(args, "timeout_ms", 10000);
        int expectFrames = Math.max(0, Math.min(JsonRpcModels.optInt(args, "expect_frames", 3), 50));

        List<String> msgsToSend = new ArrayList<>();
        JsonArray msgArr = JsonRpcModels.optArray(args, "messages");
        if (msgArr != null) {
            for (JsonElement el : msgArr) {
                if (el != null && !el.isJsonNull()) msgsToSend.add(el.getAsString());
            }
        }
        String singleBody = JsonRpcModels.optString(args, "body", null);
        if (msgsToSend.isEmpty() && singleBody != null) {
            msgsToSend.add(singleBody);
        }

        long t0 = System.currentTimeMillis();
        Socket rawSocket = new Socket();
        Socket socket = rawSocket;
        try {
            if (viaCharles && proxyPort > 0) {
                rawSocket.connect(new InetSocketAddress("127.0.0.1", proxyPort), timeoutMs);
                rawSocket.setSoTimeout(timeoutMs);
                if (tls) {
                    // HTTP CONNECT 隧道
                    String connectReq = "CONNECT " + host + ":" + port + " HTTP/1.1\r\nHost: " + host + ":" + port + "\r\n\r\n";
                    rawSocket.getOutputStream().write(connectReq.getBytes(StandardCharsets.ISO_8859_1));
                    rawSocket.getOutputStream().flush();
                    String statusLine = readHttpLine(rawSocket.getInputStream());
                    while (true) {
                        String hl = readHttpLine(rawSocket.getInputStream());
                        if (hl == null || hl.isEmpty()) break;
                    }
                    if (statusLine == null || !statusLine.contains(" 200")) {
                        throw new IOException("CONNECT tunnel failed: " + statusLine);
                    }
                    SSLSocketFactory sf = insecureTls ? createTrustAllSslSocketFactory() : (SSLSocketFactory) SSLSocketFactory.getDefault();
                    SSLSocket sslSocket = (SSLSocket) sf.createSocket(rawSocket, host, port, true);
                    sslSocket.setSoTimeout(timeoutMs);
                    sslSocket.startHandshake();
                    socket = sslSocket;
                }
            } else {
                if (tls) {
                    SSLSocketFactory sf = insecureTls ? createTrustAllSslSocketFactory() : (SSLSocketFactory) SSLSocketFactory.getDefault();
                    SSLSocket sslSocket = (SSLSocket) sf.createSocket();
                    sslSocket.connect(new InetSocketAddress(host, port), timeoutMs);
                    sslSocket.setSoTimeout(timeoutMs);
                    sslSocket.startHandshake();
                    socket = sslSocket;
                } else {
                    rawSocket.connect(new InetSocketAddress(host, port), timeoutMs);
                    rawSocket.setSoTimeout(timeoutMs);
                }
            }

            BufferedInputStream in = new BufferedInputStream(socket.getInputStream());
            OutputStream out = socket.getOutputStream();

            // RFC 6455 Upgrade 握手
            byte[] keyBytes = new byte[16];
            new SecureRandom().nextBytes(keyBytes);
            String wsKey = Base64.getEncoder().encodeToString(keyBytes);
            String reqTarget = (!tls && viaCharles && proxyPort > 0)
                    ? ("http://" + host + ":" + port + path)
                    : path;

            StringBuilder hs = new StringBuilder();
            hs.append("GET ").append(reqTarget).append(" HTTP/1.1\r\n");
            hs.append("Host: ").append(host).append(':').append(port).append("\r\n");
            hs.append("Upgrade: websocket\r\n");
            hs.append("Connection: Upgrade\r\n");
            hs.append("Sec-WebSocket-Key: ").append(wsKey).append("\r\n");
            hs.append("Sec-WebSocket-Version: 13\r\n");
            JsonObject headers = JsonRpcModels.optObject(args, "headers");
            if (headers != null) {
                for (Map.Entry<String, JsonElement> e : headers.entrySet()) {
                    String k = e.getKey();
                    if (k.equalsIgnoreCase("host") || k.equalsIgnoreCase("upgrade")
                            || k.equalsIgnoreCase("connection") || k.equalsIgnoreCase("sec-websocket-key")
                            || k.equalsIgnoreCase("sec-websocket-version")) continue;
                    hs.append(k).append(": ").append(e.getValue().getAsString()).append("\r\n");
                }
            }
            hs.append("\r\n");
            out.write(hs.toString().getBytes(StandardCharsets.ISO_8859_1));
            out.flush();

            String upgradeStatus = readHttpLine(in);
            Map<String, String> upgradeHeaders = new LinkedHashMap<>();
            String hl;
            while ((hl = readHttpLine(in)) != null && !hl.isEmpty()) {
                int idx = hl.indexOf(':');
                if (idx > 0) {
                    upgradeHeaders.put(hl.substring(0, idx).trim(), hl.substring(idx + 1).trim());
                }
            }
            if (upgradeStatus == null || !upgradeStatus.contains("101")) {
                throw new IOException("WebSocket handshake failed: " + upgradeStatus);
            }

            // 发送客户端帧（必须 masked）
            SecureRandom rng = new SecureRandom();
            for (String msg : msgsToSend) {
                writeWsClientFrame(out, 0x1, msg.getBytes(StandardCharsets.UTF_8), rng);
            }
            out.flush();

            // 读取服务端返回帧
            JsonArray received = new JsonArray();
            socket.setSoTimeout(Math.min(timeoutMs, 3000));
            for (int i = 0; i < expectFrames; i++) {
                try {
                    JsonObject frame = readWsServerFrame(in);
                    if (frame == null) break;
                    received.add(frame);
                    if ("close".equals(JsonRpcModels.optString(frame, "opcode", ""))) {
                        break;
                    }
                } catch (SocketTimeoutException e) {
                    break;
                }
            }

            // 发送 Close 帧
            try {
                writeWsClientFrame(out, 0x8, new byte[0], rng);
                out.flush();
            } catch (Exception ignored) {
            }

            JsonObject res = new JsonObject();
            res.addProperty("protocol", scheme);
            res.addProperty("url", urlStr);
            res.addProperty("viaCharles", viaCharles);
            res.addProperty("handshakeStatus", upgradeStatus);
            res.addProperty("sentCount", msgsToSend.size());
            res.add("receivedFrames", received);
            res.addProperty("durationMs", System.currentTimeMillis() - t0);
            return res;
        } finally {
            try { socket.close(); } catch (Exception ignored) {}
            try { rawSocket.close(); } catch (Exception ignored) {}
        }
    }

    private static void writeWsClientFrame(OutputStream out, int opcode, byte[] payload, SecureRandom rng) throws IOException {
        out.write(0x80 | (opcode & 0x0F));
        int len = payload.length;
        if (len <= 125) {
            out.write(0x80 | len);
        } else if (len <= 65535) {
            out.write(0x80 | 126);
            out.write((len >> 8) & 0xFF);
            out.write(len & 0xFF);
        } else {
            out.write(0x80 | 127);
            long l = len;
            for (int i = 7; i >= 0; i--) {
                out.write((int) ((l >> (i * 8)) & 0xFF));
            }
        }
        byte[] mask = new byte[4];
        rng.nextBytes(mask);
        out.write(mask);
        byte[] masked = new byte[len];
        for (int i = 0; i < len; i++) {
            masked[i] = (byte) (payload[i] ^ mask[i & 3]);
        }
        out.write(masked);
    }

    private static JsonObject readWsServerFrame(InputStream in) throws IOException {
        int b1 = in.read();
        if (b1 < 0) return null;
        int b2 = in.read();
        if (b2 < 0) return null;
        boolean fin = (b1 & 0x80) != 0;
        int opcode = b1 & 0x0F;
        boolean masked = (b2 & 0x80) != 0;
        long len = b2 & 0x7F;
        if (len == 126) {
            len = ((in.read() & 0xFF) << 8) | (in.read() & 0xFF);
        } else if (len == 127) {
            len = 0;
            for (int i = 0; i < 8; i++) {
                len = (len << 8) | (in.read() & 0xFF);
            }
        }
        byte[] mask = null;
        if (masked) {
            mask = readExact(in, 4);
        }
        int safeLen = (int) Math.min(len, 1024 * 1024);
        byte[] payload = readExact(in, safeLen);
        if (masked && mask != null) {
            for (int i = 0; i < payload.length; i++) {
                payload[i] = (byte) (payload[i] ^ mask[i & 3]);
            }
        }
        JsonObject f = new JsonObject();
        f.addProperty("fin", fin);
        f.addProperty("opcode", opcodeName(opcode));
        f.addProperty("length", payload.length);
        if (opcode == 0x1) {
            f.addProperty("text", new String(payload, StandardCharsets.UTF_8));
        } else if (payload.length > 0) {
            f.addProperty("base64", Base64.getEncoder().encodeToString(payload));
        }
        return f;
    }

    private static String opcodeName(int opcode) {
        switch (opcode) {
            case 0x0: return "continuation";
            case 0x1: return "text";
            case 0x2: return "binary";
            case 0x8: return "close";
            case 0x9: return "ping";
            case 0xA: return "pong";
            default: return "opcode_" + opcode;
        }
    }

    // =========================================================================
    // Raw TCP（含可选 Charles SOCKS5 代理）发送实现
    // =========================================================================

    private static JsonObject sendRawTcp(JsonObject args, int defaultSocksPort) throws Exception {
        String host = JsonRpcModels.optString(args, "host", null);
        int port = JsonRpcModels.optInt(args, "port", 0);
        if ((host == null || host.isEmpty() || port <= 0) && args.has("url")) {
            URI uri = URI.create(JsonRpcModels.optString(args, "url", ""));
            if (host == null || host.isEmpty()) host = uri.getHost();
            if (port <= 0) port = uri.getPort();
        }
        if (host == null || host.isEmpty() || port <= 0) {
            throw new IllegalArgumentException("Raw TCP requires host and port");
        }

        boolean viaCharles = JsonRpcModels.optBool(args, "via_charles", false);
        int socksPort = JsonRpcModels.optInt(args, "proxy_port", defaultSocksPort);
        int timeoutMs = JsonRpcModels.optInt(args, "timeout_ms", 5000);
        byte[] payload = extractPayloadBytes(args);

        long t0 = System.currentTimeMillis();
        Socket socket = viaCharles && socksPort > 0
                ? new Socket(new Proxy(Proxy.Type.SOCKS, new InetSocketAddress("127.0.0.1", socksPort)))
                : new Socket(Proxy.NO_PROXY);

        try (Socket s = socket) {
            s.connect(new InetSocketAddress(host, port), timeoutMs);
            s.setSoTimeout(Math.min(timeoutMs, 3000));
            if (payload != null && payload.length > 0) {
                s.getOutputStream().write(payload);
                s.getOutputStream().flush();
            }
            ByteArrayOutputStream resp = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            try {
                int n;
                while ((n = s.getInputStream().read(buf)) != -1) {
                    resp.write(buf, 0, n);
                    if (resp.size() >= 256 * 1024) break;
                }
            } catch (SocketTimeoutException ignored) {
            }

            byte[] respBytes = resp.toByteArray();
            JsonObject res = new JsonObject();
            res.addProperty("protocol", "tcp");
            res.addProperty("host", host);
            res.addProperty("port", port);
            res.addProperty("viaCharlesSocks", viaCharles && socksPort > 0);
            if (viaCharles && socksPort > 0) res.addProperty("socksPort", socksPort);
            res.addProperty("sentBytes", payload != null ? payload.length : 0);
            res.addProperty("receivedBytes", respBytes.length);
            res.addProperty("durationMs", System.currentTimeMillis() - t0);
            if (respBytes.length > 0) {
                res.addProperty("responseUtf8", new String(respBytes, StandardCharsets.UTF_8));
                res.addProperty("responseBase64", Base64.getEncoder().encodeToString(respBytes));
            }
            return res;
        }
    }

    // =========================================================================
    // 辅助工具
    // =========================================================================

    private static byte[] extractPayloadBytes(JsonObject args) {
        String b64 = JsonRpcModels.optString(args, "body_base64", null);
        if (b64 != null) {
            return Base64.getDecoder().decode(b64);
        }
        String hex = JsonRpcModels.optString(args, "body_hex", null);
        if (hex != null) {
            String clean = hex.replaceAll("\\s+", "");
            int len = clean.length();
            byte[] out = new byte[len / 2];
            for (int i = 0; i < out.length; i++) {
                out[i] = (byte) Integer.parseInt(clean.substring(i * 2, i * 2 + 2), 16);
            }
            return out;
        }
        String body = JsonRpcModels.optString(args, "body", null);
        return body != null ? body.getBytes(StandardCharsets.UTF_8) : null;
    }

    private static byte[] readAllLimited(InputStream in, int maxBytes) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) != -1) {
            int allow = Math.min(n, maxBytes - out.size());
            if (allow > 0) out.write(buf, 0, allow);
            if (out.size() >= maxBytes) break;
        }
        return out.toByteArray();
    }

    private static byte[] readExact(InputStream in, int len) throws IOException {
        byte[] buf = new byte[len];
        int off = 0;
        while (off < len) {
            int n = in.read(buf, off, len - off);
            if (n < 0) break;
            off += n;
        }
        return off == len ? buf : java.util.Arrays.copyOf(buf, off);
    }

    private static String readHttpLine(InputStream in) throws IOException {
        ByteArrayOutputStream buf = new ByteArrayOutputStream(128);
        int b;
        boolean any = false;
        while ((b = in.read()) != -1) {
            any = true;
            if (b == '\n') break;
            if (b != '\r') buf.write(b);
        }
        return (!any && buf.size() == 0) ? null : buf.toString(StandardCharsets.ISO_8859_1);
    }

    private static SSLSocketFactory createTrustAllSslSocketFactory() throws Exception {
        TrustManager[] tm = new TrustManager[]{
                new X509TrustManager() {
                    @Override public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
                    @Override public void checkClientTrusted(X509Certificate[] certs, String authType) {}
                    @Override public void checkServerTrusted(X509Certificate[] certs, String authType) {}
                }
        };
        SSLContext ctx = SSLContext.getInstance("TLS");
        ctx.init(null, tm, new SecureRandom());
        return ctx.getSocketFactory();
    }
}
