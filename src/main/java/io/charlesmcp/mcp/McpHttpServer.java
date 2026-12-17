package io.charlesmcp.mcp;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;

/**
 * 纯 java.net.ServerSocket 实现的轻量 MCP Streamable HTTP Server (JSON-RPC 2.0)。
 * 不依赖 jdk.httpserver（Charles 5.2.2 内置精简 JRE 25 未打包 jdk.httpserver 模块）。
 */
public class McpHttpServer {

    private static final String DEFAULT_PROTOCOL_VERSION = "2025-03-26";
    private static final String SERVER_NAME = "charles-native-mcp";
    private static final String SERVER_VERSION = "1.0.0";

    private final String host;
    private final int port;
    private final McpToolRegistry registry;
    private final Supplier<Boolean> charlesAttachedSupplier;
    private final AtomicBoolean running = new AtomicBoolean(false);

    private ServerSocket serverSocket;
    private ExecutorService executor;
    private Thread acceptThread;

    public McpHttpServer(String host, int port, McpToolRegistry registry, Supplier<Boolean> charlesAttachedSupplier) {
        this.host = host;
        this.port = port;
        this.registry = registry;
        this.charlesAttachedSupplier = charlesAttachedSupplier != null ? charlesAttachedSupplier : () -> Boolean.FALSE;
    }

    public void start() throws IOException {
        if (!running.compareAndSet(false, true)) {
            return;
        }
        serverSocket = new ServerSocket(port, 64, InetAddress.getByName(host));
        executor = Executors.newCachedThreadPool(r -> {
            Thread t = new Thread(r, "charles-mcp-http-worker");
            t.setDaemon(true);
            return t;
        });
        acceptThread = new Thread(this::acceptLoop, "charles-mcp-http-accept");
        acceptThread.setDaemon(true);
        acceptThread.start();
    }

    public void stop() {
        if (!running.compareAndSet(true, false)) {
            return;
        }
        try {
            if (serverSocket != null) {
                serverSocket.close();
            }
        } catch (IOException ignored) {
        }
        if (executor != null) {
            executor.shutdownNow();
        }
    }

    public boolean isRunning() {
        return running.get();
    }

    public int getPort() {
        return serverSocket != null ? serverSocket.getLocalPort() : port;
    }

    private void acceptLoop() {
        while (running.get()) {
            try {
                Socket client = serverSocket.accept();
                client.setSoTimeout(60_000);
                executor.submit(() -> handleConnection(client));
            } catch (IOException e) {
                if (running.get()) {
                    System.err.println("[CharlesMCP] HTTP accept error: " + e.getMessage());
                }
            }
        }
    }

    private void handleConnection(Socket socket) {
        try (Socket s = socket;
             BufferedInputStream in = new BufferedInputStream(s.getInputStream());
             OutputStream out = s.getOutputStream()) {

            String requestLine = readLine(in);
            if (requestLine == null || requestLine.isEmpty()) {
                return;
            }
            String[] parts = requestLine.split(" ");
            if (parts.length < 2) {
                writeResponse(out, 400, "Bad Request", "application/json", "{\"error\":\"Bad request line\"}", null);
                return;
            }
            String method = parts[0].toUpperCase(Locale.ROOT);
            String fullPath = parts[1];
            String path = fullPath;
            int qIdx = path.indexOf('?');
            if (qIdx >= 0) {
                path = path.substring(0, qIdx);
            }

            Map<String, String> headers = new HashMap<>();
            String line;
            while ((line = readLine(in)) != null && !line.isEmpty()) {
                int colon = line.indexOf(':');
                if (colon > 0) {
                    String k = line.substring(0, colon).trim().toLowerCase(Locale.ROOT);
                    String v = line.substring(colon + 1).trim();
                    headers.put(k, v);
                }
            }

            byte[] bodyBytes = readBody(in, headers);

            if ("OPTIONS".equals(method)) {
                writeResponse(out, 204, "No Content", null, "", null);
                return;
            }

            if ("GET".equals(method) && ("/health".equals(path) || "/".equals(path))) {
                JsonObject health = new JsonObject();
                health.addProperty("status", "ok");
                health.addProperty("server", SERVER_NAME);
                health.addProperty("version", SERVER_VERSION);
                health.addProperty("port", getPort());
                health.addProperty("tools", registry.size());
                health.addProperty("charlesAttached", Boolean.TRUE.equals(charlesAttachedSupplier.get()));
                writeResponse(out, 200, "OK", "application/json; charset=utf-8",
                        JsonRpcModels.COMPACT_GSON.toJson(health), null);
                return;
            }

            if ("/mcp".equals(path)) {
                if ("DELETE".equals(method)) {
                    writeResponse(out, 200, "OK", "application/json; charset=utf-8", "{\"closed\":true}", null);
                    return;
                }
                if ("GET".equals(method)) {
                    writeResponse(out, 405, "Method Not Allowed", "application/json; charset=utf-8",
                            "{\"error\":\"Use POST /mcp for MCP Streamable HTTP JSON-RPC requests\"}", null);
                    return;
                }
                if (!"POST".equals(method)) {
                    writeResponse(out, 405, "Method Not Allowed", "application/json; charset=utf-8",
                            "{\"error\":\"Method not allowed\"}", null);
                    return;
                }
                handleMcpPost(bodyBytes, headers, out);
                return;
            }

            writeResponse(out, 404, "Not Found", "application/json; charset=utf-8",
                    "{\"error\":\"Not found: " + path + "\"}", null);

        } catch (Exception e) {
            // 忽略客户端主动断开等常见 IO 异常
        }
    }

    private void handleMcpPost(byte[] bodyBytes, Map<String, String> reqHeaders, OutputStream out) throws IOException {
        String bodyStr = new String(bodyBytes, StandardCharsets.UTF_8).trim();
        if (bodyStr.isEmpty()) {
            JsonObject err = JsonRpcModels.error(null, JsonRpcModels.ERR_INVALID_REQUEST, "Empty request body");
            writeResponse(out, 400, "Bad Request", "application/json; charset=utf-8",
                    JsonRpcModels.COMPACT_GSON.toJson(err), null);
            return;
        }

        JsonElement parsed;
        try {
            parsed = JsonParser.parseString(bodyStr);
        } catch (Exception e) {
            JsonObject err = JsonRpcModels.error(null, JsonRpcModels.ERR_PARSE, "Invalid JSON: " + e.getMessage());
            writeResponse(out, 400, "Bad Request", "application/json; charset=utf-8",
                    JsonRpcModels.COMPACT_GSON.toJson(err), null);
            return;
        }

        Map<String, String> extraHeaders = new HashMap<>();
        String sessionId = reqHeaders.get("mcp-session-id");

        if (parsed.isJsonArray()) {
            JsonArray batch = parsed.getAsJsonArray();
            JsonArray responses = new JsonArray();
            for (JsonElement elem : batch) {
                if (elem.isJsonObject()) {
                    JsonObject resp = dispatchJsonRpc(elem.getAsJsonObject(), extraHeaders);
                    if (resp != null) {
                        responses.add(resp);
                    }
                } else {
                    responses.add(JsonRpcModels.error(null, JsonRpcModels.ERR_INVALID_REQUEST, "Invalid batch item"));
                }
            }
            if (responses.size() == 0) {
                writeResponse(out, 202, "Accepted", null, "", extraHeaders);
            } else {
                writeResponse(out, 200, "OK", "application/json; charset=utf-8",
                        JsonRpcModels.COMPACT_GSON.toJson(responses), extraHeaders);
            }
            return;
        }

        if (!parsed.isJsonObject()) {
            JsonObject err = JsonRpcModels.error(null, JsonRpcModels.ERR_INVALID_REQUEST, "JSON-RPC payload must be object or array");
            writeResponse(out, 400, "Bad Request", "application/json; charset=utf-8",
                    JsonRpcModels.COMPACT_GSON.toJson(err), null);
            return;
        }

        if (sessionId != null && !sessionId.isEmpty()) {
            extraHeaders.put("Mcp-Session-Id", sessionId);
        }

        JsonObject resp = dispatchJsonRpc(parsed.getAsJsonObject(), extraHeaders);
        if (resp == null) {
            // Notification（无 id）按 MCP Streamable HTTP 规范返回 202 Accepted
            writeResponse(out, 202, "Accepted", null, "", extraHeaders);
        } else {
            writeResponse(out, 200, "OK", "application/json; charset=utf-8",
                    JsonRpcModels.COMPACT_GSON.toJson(resp), extraHeaders);
        }
    }

    private JsonObject dispatchJsonRpc(JsonObject req, Map<String, String> extraHeaders) {
        boolean hasId = req.has("id") && !req.get("id").isJsonNull();
        JsonElement id = hasId ? req.get("id") : null;
        String method = JsonRpcModels.optString(req, "method", null);

        if (method == null || method.isEmpty()) {
            return hasId ? JsonRpcModels.error(id, JsonRpcModels.ERR_INVALID_REQUEST, "Missing method") : null;
        }

        JsonObject params = JsonRpcModels.optObject(req, "params");
        if (params == null) {
            params = new JsonObject();
        }

        // Notifications（无 id）
        if ("notifications/initialized".equals(method) || "initialized".equals(method)
                || "notifications/cancelled".equals(method)) {
            return null;
        }

        switch (method) {
            case "initialize": {
                String clientVersion = JsonRpcModels.optString(params, "protocolVersion", DEFAULT_PROTOCOL_VERSION);
                JsonObject result = new JsonObject();
                result.addProperty("protocolVersion", clientVersion != null && !clientVersion.isEmpty() ? clientVersion : DEFAULT_PROTOCOL_VERSION);

                JsonObject toolsCap = new JsonObject();
                toolsCap.addProperty("listChanged", true);
                JsonObject capabilities = new JsonObject();
                capabilities.add("tools", toolsCap);
                result.add("capabilities", capabilities);

                JsonObject serverInfo = new JsonObject();
                serverInfo.addProperty("name", SERVER_NAME);
                serverInfo.addProperty("version", SERVER_VERSION);
                result.add("serverInfo", serverInfo);

                extraHeaders.put("Mcp-Session-Id", UUID.randomUUID().toString());
                return JsonRpcModels.ok(id, result);
            }
            case "ping": {
                return JsonRpcModels.ok(id, new JsonObject());
            }
            case "tools/list": {
                JsonObject result = new JsonObject();
                result.add("tools", registry.toMcpToolsJson());
                return JsonRpcModels.ok(id, result);
            }
            case "tools/call": {
                String toolName = JsonRpcModels.optString(params, "name", null);
                if (toolName == null || toolName.isEmpty()) {
                    return JsonRpcModels.error(id, JsonRpcModels.ERR_INVALID_PARAMS, "Missing tool name");
                }
                McpTool tool = registry.get(toolName);
                if (tool == null) {
                    return JsonRpcModels.error(id, JsonRpcModels.ERR_METHOD_NOT_FOUND, "Unknown tool: " + toolName);
                }
                JsonObject args = JsonRpcModels.optObject(params, "arguments");
                if (args == null) {
                    args = new JsonObject();
                }
                try {
                    Object res = tool.execute(args);
                    boolean isError = false;
                    if (res instanceof JsonObject) {
                        JsonObject jo = (JsonObject) res;
                        if (jo.has("_mcp_is_error") && jo.get("_mcp_is_error").getAsBoolean()) {
                            isError = true;
                        }
                    }
                    return JsonRpcModels.ok(id, JsonRpcModels.toolCallResult(res, isError));
                } catch (Throwable t) {
                    JsonObject errObj = new JsonObject();
                    errObj.addProperty("error", t.getMessage() != null ? t.getMessage() : t.getClass().getSimpleName());
                    errObj.addProperty("exception", t.getClass().getName());
                    return JsonRpcModels.ok(id, JsonRpcModels.toolCallResult(errObj, true));
                }
            }
            case "resources/list": {
                JsonObject result = new JsonObject();
                result.add("resources", new JsonArray());
                return JsonRpcModels.ok(id, result);
            }
            case "prompts/list": {
                JsonObject result = new JsonObject();
                result.add("prompts", new JsonArray());
                return JsonRpcModels.ok(id, result);
            }
            default: {
                if (!hasId) {
                    return null;
                }
                return JsonRpcModels.error(id, JsonRpcModels.ERR_METHOD_NOT_FOUND, "Method not found: " + method);
            }
        }
    }

    private static String readLine(InputStream in) throws IOException {
        ByteArrayOutputStream buf = new ByteArrayOutputStream(128);
        int b;
        boolean any = false;
        while ((b = in.read()) != -1) {
            any = true;
            if (b == '\n') {
                break;
            }
            if (b != '\r') {
                buf.write(b);
            }
        }
        if (!any && buf.size() == 0) {
            return null;
        }
        return buf.toString(StandardCharsets.UTF_8);
    }

    private static byte[] readBody(InputStream in, Map<String, String> headers) throws IOException {
        String te = headers.get("transfer-encoding");
        if (te != null && te.toLowerCase(Locale.ROOT).contains("chunked")) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            while (true) {
                String sizeLine = readLine(in);
                if (sizeLine == null) break;
                int semi = sizeLine.indexOf(';');
                if (semi >= 0) sizeLine = sizeLine.substring(0, semi);
                int chunkSize = Integer.parseInt(sizeLine.trim(), 16);
                if (chunkSize == 0) {
                    readLine(in);
                    break;
                }
                byte[] chunk = readExact(in, chunkSize);
                out.write(chunk);
                readLine(in); // CRLF after chunk
            }
            return out.toByteArray();
        }
        String cl = headers.get("content-length");
        if (cl == null) {
            return new byte[0];
        }
        int len = Integer.parseInt(cl.trim());
        if (len <= 0) {
            return new byte[0];
        }
        return readExact(in, len);
    }

    private static byte[] readExact(InputStream in, int len) throws IOException {
        byte[] buf = new byte[len];
        int off = 0;
        while (off < len) {
            int n = in.read(buf, off, len - off);
            if (n < 0) break;
            off += n;
        }
        if (off < len) {
            byte[] trimmed = new byte[off];
            System.arraycopy(buf, 0, trimmed, 0, off);
            return trimmed;
        }
        return buf;
    }

    private static void writeResponse(OutputStream out, int status, String reason, String contentType,
                                      String body, Map<String, String> extraHeaders) throws IOException {
        byte[] bytes = body != null ? body.getBytes(StandardCharsets.UTF_8) : new byte[0];
        StringBuilder sb = new StringBuilder(256);
        sb.append("HTTP/1.1 ").append(status).append(' ').append(reason).append("\r\n");
        if (contentType != null) {
            sb.append("Content-Type: ").append(contentType).append("\r\n");
        }
        sb.append("Content-Length: ").append(bytes.length).append("\r\n");
        sb.append("Access-Control-Allow-Origin: *\r\n");
        sb.append("Access-Control-Allow-Methods: GET, POST, DELETE, OPTIONS\r\n");
        sb.append("Access-Control-Allow-Headers: Content-Type, Mcp-Session-Id, Accept\r\n");
        sb.append("Access-Control-Expose-Headers: Mcp-Session-Id\r\n");
        sb.append("Connection: close\r\n");
        if (extraHeaders != null) {
            for (Map.Entry<String, String> e : extraHeaders.entrySet()) {
                sb.append(e.getKey()).append(": ").append(e.getValue()).append("\r\n");
            }
        }
        sb.append("\r\n");
        out.write(sb.toString().getBytes(StandardCharsets.ISO_8859_1));
        if (bytes.length > 0) {
            out.write(bytes);
        }
        out.flush();
    }
}
