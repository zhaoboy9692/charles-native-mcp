package io.charlesmcp.traffic;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import java.lang.ref.WeakReference;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 统一全协议流量记录：覆盖 HTTP/HTTPS、WebSocket、TCP/SOCKS。
 */
public class TrafficRecord {

    public static final int MAX_BODY_CAPTURE_BYTES = 2 * 1024 * 1024; // 2 MB cap per body
    public static final int MAX_FRAMES_PER_RECORD = 2000;

    public long id;
    public volatile String protocol = "http"; // http | https | ws | wss | tcp | socks | tunnel
    public volatile String protocolVersion;   // e.g. HTTP/1.1, HTTP/2.0
    public volatile String status = "ACTIVE"; // ACTIVE | COMPLETE | FAILED | ABORTED
    public volatile String method;
    public volatile String scheme;
    public volatile String host;
    public volatile int port;
    public volatile String path;
    public volatile String query;
    public volatile String url;

    public volatile int statusCode;
    public volatile String responseReason;
    public volatile String mimeType;

    public volatile long startTime;
    public volatile long endTime;
    public volatile long durationMs;
    public volatile long dnsDurationMs;
    public volatile long connectDurationMs;
    public volatile long sslDurationMs;

    public volatile String sslProtocol;
    public volatile String cipherSuite;
    public volatile String alpnProtocol;

    public volatile String remoteAddress;
    public volatile String clientAddress;
    public volatile String errorMessage;

    public volatile long requestSize;
    public volatile long responseSize;

    public final Map<String, List<String>> requestHeaders = Collections.synchronizedMap(new LinkedHashMap<>());
    public final Map<String, List<String>> responseHeaders = Collections.synchronizedMap(new LinkedHashMap<>());

    public volatile byte[] requestBody;
    public volatile byte[] responseBody;

    public final List<WsFrameRecord> wsFrames = Collections.synchronizedList(new ArrayList<>());
    public final List<TcpChunkRecord> tcpChunks = Collections.synchronizedList(new ArrayList<>());

    public transient WeakReference<Object> nativeTxRef;

    public TrafficRecord(long id) {
        this.id = id;
        this.startTime = System.currentTimeMillis();
    }

    public void addWsFrame(WsFrameRecord frame) {
        synchronized (wsFrames) {
            if (wsFrames.size() >= MAX_FRAMES_PER_RECORD) {
                wsFrames.remove(0);
            }
            frame.index = wsFrames.size();
            wsFrames.add(frame);
        }
    }

    public void addTcpChunk(String direction, byte[] bytes) {
        if (bytes == null || bytes.length == 0) return;
        synchronized (tcpChunks) {
            if (tcpChunks.size() >= MAX_FRAMES_PER_RECORD) {
                tcpChunks.remove(0);
            }
            TcpChunkRecord chunk = TcpChunkRecord.of(tcpChunks.size(), direction, bytes);
            tcpChunks.add(chunk);
            if ("client_to_server".equals(direction)) {
                requestSize += bytes.length;
            } else if ("server_to_client".equals(direction)) {
                responseSize += bytes.length;
            }
        }
    }

    public void setRequestBodySafe(byte[] bytes) {
        if (bytes == null) return;
        this.requestSize = Math.max(this.requestSize, bytes.length);
        this.requestBody = bytes.length > MAX_BODY_CAPTURE_BYTES
                ? Arrays.copyOf(bytes, MAX_BODY_CAPTURE_BYTES)
                : bytes;
    }

    public void setResponseBodySafe(byte[] bytes) {
        if (bytes == null) return;
        this.responseSize = Math.max(this.responseSize, bytes.length);
        this.responseBody = bytes.length > MAX_BODY_CAPTURE_BYTES
                ? Arrays.copyOf(bytes, MAX_BODY_CAPTURE_BYTES)
                : bytes;
    }

    public String computeUrl() {
        if (url != null && !url.isEmpty()) return url;
        StringBuilder sb = new StringBuilder();
        if (scheme != null && !scheme.isEmpty()) {
            sb.append(scheme).append("://");
        }
        if (host != null && !host.isEmpty()) {
            sb.append(host);
            if (port > 0 && !((port == 80 && "http".equalsIgnoreCase(scheme))
                    || (port == 443 && "https".equalsIgnoreCase(scheme)))) {
                sb.append(':').append(port);
            }
        }
        if (path != null && !path.isEmpty()) {
            if (!path.startsWith("/")) sb.append('/');
            sb.append(path);
        }
        if (query != null && !query.isEmpty()) {
            sb.append('?').append(query);
        }
        return sb.toString();
    }

    /**
     * Summary-First 紧凑摘要，防止列表查询撑爆 LLM 上下文。
     */
    public JsonObject toSummaryJson() {
        JsonObject o = new JsonObject();
        o.addProperty("id", id);
        o.addProperty("protocol", protocol);
        o.addProperty("status", status);
        if (method != null) o.addProperty("method", method);
        if (host != null) o.addProperty("host", host);
        if (port > 0) o.addProperty("port", port);
        String p = path != null ? path : "";
        if (query != null && !query.isEmpty()) p = p + "?" + query;
        if (p.length() > 200) p = p.substring(0, 200) + "...";
        if (!p.isEmpty()) o.addProperty("path", p);
        if (statusCode > 0) o.addProperty("statusCode", statusCode);
        if (mimeType != null && !mimeType.isEmpty()) o.addProperty("mimeType", mimeType);
        o.addProperty("requestSize", requestSize);
        o.addProperty("responseSize", responseSize);
        if (durationMs > 0) o.addProperty("durationMs", durationMs);
        int wsCount = wsFrames.size();
        if (wsCount > 0) o.addProperty("wsFrameCount", wsCount);
        int tcpCount = tcpChunks.size();
        if (tcpCount > 0) o.addProperty("tcpChunkCount", tcpCount);
        o.addProperty("startTime", startTime);
        if (errorMessage != null && !errorMessage.isEmpty()) {
            o.addProperty("error", errorMessage);
        }
        return o;
    }

    /**
     * 完整详情（支持 Body 截断/偏移 与 WebSocket/TCP 分片分页）。
     */
    public JsonObject toDetailJson(boolean includeBodies, int maxBodyChars, int bodyOffset,
                                   boolean includeFrames, int frameOffset, int frameLimit) {
        JsonObject o = toSummaryJson();
        o.addProperty("url", computeUrl());
        if (scheme != null) o.addProperty("scheme", scheme);
        if (protocolVersion != null && !protocolVersion.isEmpty()) o.addProperty("protocolVersion", protocolVersion);
        if (responseReason != null) o.addProperty("responseReason", responseReason);
        if (sslProtocol != null && !sslProtocol.isEmpty()) o.addProperty("sslProtocol", sslProtocol);
        if (cipherSuite != null && !cipherSuite.isEmpty()) o.addProperty("cipherSuite", cipherSuite);
        if (alpnProtocol != null && !alpnProtocol.isEmpty()) o.addProperty("alpnProtocol", alpnProtocol);
        if (dnsDurationMs > 0) o.addProperty("dnsDurationMs", dnsDurationMs);
        if (connectDurationMs > 0) o.addProperty("connectDurationMs", connectDurationMs);
        if (sslDurationMs > 0) o.addProperty("sslDurationMs", sslDurationMs);
        if (remoteAddress != null) o.addProperty("remoteAddress", remoteAddress);
        if (clientAddress != null) o.addProperty("clientAddress", clientAddress);
        if (endTime > 0) o.addProperty("endTime", endTime);

        o.add("requestHeaders", headersToJson(requestHeaders));
        o.add("responseHeaders", headersToJson(responseHeaders));

        if (includeBodies) {
            if (requestBody != null && requestBody.length > 0) {
                o.add("requestBody", encodeBody(requestBody, getHeaderFirst(requestHeaders, "content-type"), maxBodyChars, bodyOffset));
            }
            if (responseBody != null && responseBody.length > 0) {
                o.add("responseBody", encodeBody(responseBody, mimeType != null ? mimeType : getHeaderFirst(responseHeaders, "content-type"), maxBodyChars, bodyOffset));
            }
        }

        if (includeFrames) {
            synchronized (wsFrames) {
                if (!wsFrames.isEmpty()) {
                    JsonArray arr = new JsonArray();
                    int start = Math.max(0, frameOffset);
                    int end = Math.min(wsFrames.size(), start + Math.max(1, frameLimit));
                    for (int i = start; i < end; i++) {
                        arr.add(wsFrames.get(i).toJson(maxBodyChars));
                    }
                    o.add("wsFrames", arr);
                    o.addProperty("wsFramesTotal", wsFrames.size());
                }
            }
            synchronized (tcpChunks) {
                if (!tcpChunks.isEmpty()) {
                    JsonArray arr = new JsonArray();
                    int start = Math.max(0, frameOffset);
                    int end = Math.min(tcpChunks.size(), start + Math.max(1, frameLimit));
                    for (int i = start; i < end; i++) {
                        arr.add(tcpChunks.get(i).toJson(maxBodyChars));
                    }
                    o.add("tcpChunks", arr);
                    o.addProperty("tcpChunksTotal", tcpChunks.size());
                }
            }
        }
        return o;
    }

    private static JsonObject headersToJson(Map<String, List<String>> headers) {
        JsonObject obj = new JsonObject();
        synchronized (headers) {
            for (Map.Entry<String, List<String>> e : headers.entrySet()) {
                List<String> vals = e.getValue();
                if (vals == null || vals.isEmpty()) continue;
                if (vals.size() == 1) {
                    obj.addProperty(e.getKey(), vals.get(0));
                } else {
                    JsonArray arr = new JsonArray();
                    for (String v : vals) arr.add(v);
                    obj.add(e.getKey(), arr);
                }
            }
        }
        return obj;
    }

    public static String getHeaderFirst(Map<String, List<String>> headers, String name) {
        synchronized (headers) {
            for (Map.Entry<String, List<String>> e : headers.entrySet()) {
                if (e.getKey() != null && e.getKey().equalsIgnoreCase(name)) {
                    List<String> v = e.getValue();
                    if (v != null && !v.isEmpty()) return v.get(0);
                }
            }
        }
        return null;
    }

    private static JsonObject encodeBody(byte[] bytes, String contentType, int maxChars, int offset) {
        JsonObject o = new JsonObject();
        o.addProperty("totalBytes", bytes.length);
        boolean textLike = isTextContent(contentType, bytes);
        if (textLike) {
            String full = new String(bytes, StandardCharsets.UTF_8);
            int start = Math.max(0, Math.min(offset, full.length()));
            int end = maxChars > 0 ? Math.min(full.length(), start + maxChars) : full.length();
            o.addProperty("encoding", "utf-8");
            o.addProperty("text", full.substring(start, end));
            if (end < full.length() || start > 0) {
                o.addProperty("truncated", true);
                o.addProperty("offset", start);
                o.addProperty("totalChars", full.length());
            }
        } else {
            int start = Math.max(0, Math.min(offset, bytes.length));
            int limit = maxChars > 0 ? Math.min(bytes.length - start, maxChars) : (bytes.length - start);
            byte[] slice = Arrays.copyOfRange(bytes, start, start + limit);
            o.addProperty("encoding", "base64");
            o.addProperty("base64", Base64.getEncoder().encodeToString(slice));
            if (start + limit < bytes.length || start > 0) {
                o.addProperty("truncated", true);
                o.addProperty("offset", start);
            }
        }
        return o;
    }

    public static boolean isTextContent(String contentType, byte[] bytes) {
        if (contentType != null) {
            String ct = contentType.toLowerCase(Locale.ROOT);
            if (ct.startsWith("text/") || ct.contains("json") || ct.contains("xml")
                    || ct.contains("javascript") || ct.contains("x-www-form-urlencoded")
                    || ct.contains("graphql") || ct.contains("html") || ct.contains("csv")) {
                return true;
            }
            if (ct.startsWith("image/") || ct.startsWith("video/") || ct.startsWith("audio/")
                    || ct.contains("octet-stream") || ct.contains("protobuf") || ct.contains("pdf")) {
                return false;
            }
        }
        int checkLen = Math.min(bytes.length, 512);
        int nonPrintable = 0;
        for (int i = 0; i < checkLen; i++) {
            int b = bytes[i] & 0xFF;
            if (b == 0) return false;
            if (b < 0x09 || (b > 0x0D && b < 0x20)) {
                nonPrintable++;
            }
        }
        return checkLen == 0 || (nonPrintable * 100 / checkLen) < 15;
    }

    /**
     * 生成可直接执行的可复制 cURL 命令。
     */
    public String toCurlCommand() {
        StringBuilder sb = new StringBuilder("curl");
        String m = (method != null && !method.isEmpty()) ? method.toUpperCase(Locale.ROOT) : "GET";
        if (!"GET".equals(m)) {
            sb.append(" -X ").append(shellQuote(m));
        }
        String u = computeUrl();
        sb.append(' ').append(shellQuote(u != null ? u : ""));

        synchronized (requestHeaders) {
            for (Map.Entry<String, List<String>> e : requestHeaders.entrySet()) {
                String k = e.getKey();
                if (k == null || k.isEmpty() || k.startsWith(":")) continue;
                if (k.equalsIgnoreCase("content-length") || k.equalsIgnoreCase("host")) continue;
                List<String> vals = e.getValue();
                if (vals == null) continue;
                for (String v : vals) {
                    sb.append(" \\\n  -H ").append(shellQuote(k + ": " + (v != null ? v : "")));
                }
            }
        }

        if (requestBody != null && requestBody.length > 0) {
            String ct = getHeaderFirst(requestHeaders, "content-type");
            if (isTextContent(ct, requestBody)) {
                String bodyStr = new String(requestBody, StandardCharsets.UTF_8);
                sb.append(" \\\n  --data-raw ").append(shellQuote(bodyStr));
            } else {
                String b64 = Base64.getEncoder().encodeToString(requestBody);
                sb.append(" \\\n  --data-binary \"$(printf '%s' ").append(shellQuote(b64)).append(" | base64 -d)\"");
            }
        }
        return sb.toString();
    }

    private static String shellQuote(String s) {
        if (s == null) return "''";
        return "'" + s.replace("'", "'\"'\"'") + "'";
    }
}
