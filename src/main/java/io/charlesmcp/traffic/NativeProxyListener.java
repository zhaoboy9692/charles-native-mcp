package io.charlesmcp.traffic;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.zip.GZIPInputStream;
import java.util.zip.InflaterInputStream;

/**
 * Charles 5.2.2 原生 ProxyListener 反射适配器。
 * 通过动态代理实现 com.xk72.proxy.ProxyListener，全协议实时采集：
 * - HTTP / HTTPS（请求/响应头、自动解压 gzip/deflate 后的 Body、状态码、耗时）
 * - WebSocket（ws/wss 升级检测、逐帧方向/类型/文本与二进制载荷）
 * - Raw TCP / SOCKS5 / Tunnel（连接地址与上下行原始字节流分片）
 */
public class NativeProxyListener {

    private final TrafficStore store;
    private final Map<Long, ByteArrayOutputStream> reqBuffers = new ConcurrentHashMap<>();
    private final Map<Long, ByteArrayOutputStream> respBuffers = new ConcurrentHashMap<>();
    private volatile boolean attached = false;
    private volatile Object listenerProxy;

    public NativeProxyListener(TrafficStore store) {
        this.store = store;
    }

    public boolean isAttached() {
        return attached;
    }

    /**
     * 向 Charles ProxyManager (com.charlesproxy.HYrm) 注册动态 ProxyListener。
     * Charles 5.2.2 精确签名：yPDK(com.xk72.proxy.ProxyListener)
     * 跨版本兼容：按参数类型为 com.xk72.proxy.ProxyListener 的首个 void 方法定位。
     */
    public boolean attachToProxyManager(Object proxyManager) {
        if (proxyManager == null) return false;
        if (attached) return true;

        try {
            ClassLoader cl = proxyManager.getClass().getClassLoader();
            Class<?> listenerInterface = Class.forName("com.xk72.proxy.ProxyListener", false, cl);
            Method addListenerMethod = findAddProxyListenerMethod(proxyManager.getClass(), listenerInterface);
            if (addListenerMethod == null) {
                System.err.println("[CharlesMCP] Could not locate addProxyListener method on " + proxyManager.getClass().getName());
                return false;
            }

            InvocationHandler handler = (proxy, method, args) -> {
                String mName = method.getName();
                if ("toString".equals(mName)) return "CharlesMcpNativeProxyListener";
                if ("hashCode".equals(mName)) return System.identityHashCode(proxy);
                if ("equals".equals(mName)) return proxy == (args != null && args.length > 0 ? args[0] : null);
                try {
                    handleCallback(mName, args);
                } catch (Throwable t) {
                    // 严禁异常冒泡影响 Charles 代理转发管线
                }
                return null;
            };

            Object proxy = Proxy.newProxyInstance(cl, new Class<?>[]{listenerInterface}, handler);
            addListenerMethod.setAccessible(true);
            addListenerMethod.invoke(proxyManager, proxy);
            this.listenerProxy = proxy;
            this.attached = true;
            System.err.println("[CharlesMCP] Registered ProxyListener via " + proxyManager.getClass().getName()
                    + "." + addListenerMethod.getName() + "(" + listenerInterface.getName() + ")");
            return true;
        } catch (Throwable t) {
            System.err.println("[CharlesMCP] attachToProxyManager failed: " + t);
            t.printStackTrace(System.err);
            return false;
        }
    }

    private Method findAddProxyListenerMethod(Class<?> pmClass, Class<?> listenerInterface) {
        // 1. Charles 5.2.2 精确签名：yPDK(ProxyListener)
        try {
            Method exact = pmClass.getMethod("yPDK", listenerInterface);
            if (exact.getReturnType() == void.class) {
                return exact;
            }
        } catch (NoSuchMethodException ignored) {
        }

        // 2. 未混淆名称兜底
        try {
            Method named = pmClass.getMethod("addProxyListener", listenerInterface);
            if (named.getReturnType() == void.class) {
                return named;
            }
        } catch (NoSuchMethodException ignored) {
        }

        // 3. 跨版本特征回退：返回 void 且唯一参数为 ProxyListener 的第一个声明方法（add 在 remove 之前）
        for (Method m : pmClass.getDeclaredMethods()) {
            if (m.getParameterCount() == 1
                    && m.getParameterTypes()[0] == listenerInterface
                    && m.getReturnType() == void.class) {
                return m;
            }
        }
        return null;
    }

    private void handleCallback(String callback, Object[] args) {
        if (args == null || args.length == 0 || args[0] == null) return;
        if ("connectionEstablished".equals(callback) || "connectionTerminated".equals(callback)) {
            return;
        }

        Object event = args[0];
        TrafficRecord rec = store.getOrCreateForNative(event);

        switch (callback) {
            case "transactionConnect":
            case "receivedRequestAddress":
            case "receivedRequestURL":
            case "resolvingRemote":
            case "connectingToRemote":
            case "connectedToRemote":
                syncMetadata(event, rec);
                break;

            case "receivedRequestHeader":
                syncMetadata(event, rec);
                syncRequestHeaders(event, rec);
                break;

            case "receivingRequestBody":
                syncMetadata(event, rec);
                if (args.length >= 3 && args[1] instanceof byte[] && args[2] instanceof Number) {
                    byte[] buf = (byte[]) args[1];
                    int len = Math.min(((Number) args[2]).intValue(), buf.length);
                    if (len > 0) {
                        onRequestBodyChunk(event, rec, buf, len);
                    }
                }
                break;

            case "receivedRequest":
                syncMetadata(event, rec);
                syncRequestHeaders(event, rec);
                flushRequestBody(event, rec, false);
                break;

            case "receivedResponseHeader":
                syncMetadata(event, rec);
                syncResponseHeaders(event, rec);
                break;

            case "receivingResponseBody":
                syncMetadata(event, rec);
                if (args.length >= 3 && args[1] instanceof byte[] && args[2] instanceof Number) {
                    byte[] buf = (byte[]) args[1];
                    int len = Math.min(((Number) args[2]).intValue(), buf.length);
                    if (len > 0) {
                        onResponseBodyChunk(event, rec, buf, len);
                    }
                }
                break;

            case "receivedResponse":
                syncMetadata(event, rec);
                syncResponseHeaders(event, rec);
                flushResponseBody(event, rec, false);
                break;

            case "webSocketEstablished":
                syncMetadata(event, rec);
                upgradeToWebSocketProtocol(rec);
                break;

            case "receivingRequestWebSocketMessage":
                syncMetadata(event, rec);
                upgradeToWebSocketProtocol(rec);
                if (args.length >= 2 && args[1] != null) {
                    onWebSocketMessage(rec, args[1], "client_to_server");
                }
                break;

            case "receivingResponseWebSocketMessage":
                syncMetadata(event, rec);
                upgradeToWebSocketProtocol(rec);
                if (args.length >= 2 && args[1] != null) {
                    onWebSocketMessage(rec, args[1], "server_to_client");
                }
                break;

            case "transactionComplete":
                syncMetadata(event, rec);
                syncRequestHeaders(event, rec);
                syncResponseHeaders(event, rec);
                flushRequestBody(event, rec, true);
                flushResponseBody(event, rec, true);
                rec.status = "COMPLETE";
                finalizeTiming(event, rec);
                break;

            case "transactionException":
                syncMetadata(event, rec);
                flushRequestBody(event, rec, true);
                flushResponseBody(event, rec, true);
                rec.status = "FAILED";
                Object ex = invokeNoArg(event, "getException");
                if (ex instanceof Throwable) {
                    Throwable t = (Throwable) ex;
                    rec.errorMessage = t.getMessage() != null ? t.getMessage() : t.getClass().getSimpleName();
                }
                finalizeTiming(event, rec);
                break;

            case "transactionBlocked":
            case "cancelTransaction":
                syncMetadata(event, rec);
                flushRequestBody(event, rec, true);
                flushResponseBody(event, rec, true);
                rec.status = "ABORTED";
                finalizeTiming(event, rec);
                break;

            default:
                syncMetadata(event, rec);
                break;
        }
    }

    private void syncMetadata(Object event, TrafficRecord rec) {
        String method = asString(invokeNoArg(event, "getMethod"));
        if (method != null && !method.isEmpty()) rec.method = method;

        String protoVer = asString(invokeNoArg(event, "getProtocolVersion"));
        if (protoVer != null && !protoVer.isEmpty()) rec.protocolVersion = protoVer;

        String proto = asString(invokeNoArg(event, "getProtocol"));
        if (proto != null && !proto.isEmpty()) {
            rec.scheme = proto.toLowerCase(Locale.ROOT);
            if (!"ws".equals(rec.protocol) && !"wss".equals(rec.protocol)) {
                rec.protocol = rec.scheme;
            }
        }

        String sslProto = asString(invokeNoArg(event, "getSslProtocol"));
        if (sslProto != null && !sslProto.isEmpty()) rec.sslProtocol = sslProto;

        String cipher = asString(invokeNoArg(event, "getCipherSuite"));
        if (cipher != null && !cipher.isEmpty()) rec.cipherSuite = cipher;

        String alpn = asString(invokeNoArg(event, "getAlpnProtocol"));
        if (alpn != null && !alpn.isEmpty()) rec.alpnProtocol = alpn;

        Long dnsDur = asLong(invokeNoArg(event, "getDnsDuration"));
        if (dnsDur != null && dnsDur > 0) rec.dnsDurationMs = dnsDur;

        Long connDur = asLong(invokeNoArg(event, "getConnectDuration"));
        if (connDur != null && connDur > 0) rec.connectDurationMs = connDur;

        Long sslDur = asLong(invokeNoArg(event, "getSslDuration"));
        if (sslDur != null && sslDur > 0) rec.sslDurationMs = sslDur;

        String host = asString(invokeNoArg(event, "getHost"));
        if (host != null && !host.isEmpty()) rec.host = host;

        Integer port = asInt(invokeNoArg(event, "getPortOrDefault"));
        if (port == null || port <= 0) port = asInt(invokeNoArg(event, "getPort"));
        if (port != null && port > 0) rec.port = port;

        String path = asString(invokeNoArg(event, "getPath"));
        if (path != null && !path.isEmpty()) rec.path = path;

        String query = asString(invokeNoArg(event, "getQuery"));
        if (query != null && !query.isEmpty()) rec.query = query;

        Object urlObj = invokeNoArg(event, "toURL");
        if (urlObj != null) {
            String u = urlObj.toString();
            if (!u.isEmpty()) rec.url = u;
        }

        Object remoteAddr = invokeNoArg(event, "getRemoteAddress");
        if (remoteAddr != null) rec.remoteAddress = remoteAddr.toString();

        Object clientAddr = invokeNoArg(event, "getClientAddress");
        if (clientAddr != null) rec.clientAddress = clientAddr.toString();

        Boolean isWs = asBool(invokeNoArg(event, "isWebSocket"));
        if (Boolean.TRUE.equals(isWs)) {
            upgradeToWebSocketProtocol(rec);
        } else {
            Boolean isTunnel = asBool(invokeNoArg(event, "isTunnel"));
            if (Boolean.TRUE.equals(isTunnel) && (rec.method == null || "CONNECT".equalsIgnoreCase(rec.method))) {
                if (rec.protocol == null || "http".equals(rec.protocol)) {
                    rec.protocol = "tunnel";
                }
            }
        }

        Long reqSize = asLong(invokeNoArg(event, "getRequestSize"));
        if (reqSize != null && reqSize > rec.requestSize) rec.requestSize = reqSize;
        Long respSize = asLong(invokeNoArg(event, "getResponseSize"));
        if (respSize != null && respSize > rec.responseSize) rec.responseSize = respSize;

        Object startTime = invokeNoArg(event, "getStartTime");
        if (startTime instanceof Date) {
            rec.startTime = ((Date) startTime).getTime();
        }
    }

    private void syncRequestHeaders(Object event, TrafficRecord rec) {
        Object fields = invokeNoArg(event, "getRequestHeader");
        if (fields == null) return;
        extractFields(fields, rec.requestHeaders);
        if (rec.method == null || rec.method.isEmpty()) {
            String m = asString(invokeNoArg(fields, "getRequestMethod"));
            if (m != null && !m.isEmpty()) rec.method = m;
        }
    }

    private void syncResponseHeaders(Object event, TrafficRecord rec) {
        Object fields = invokeNoArg(event, "getResponseHeader");
        if (fields == null) return;
        extractFields(fields, rec.responseHeaders);

        Integer status = asInt(invokeNoArg(fields, "getResponseStatus"));
        if (status != null && status > 0) {
            rec.statusCode = status;
        }
        String reason = asString(invokeNoArg(fields, "getResponseStatusDescription"));
        if (reason != null && !reason.isEmpty()) {
            rec.responseReason = reason;
        }
        String ct = TrafficRecord.getHeaderFirst(rec.responseHeaders, "content-type");
        if (ct != null && !ct.isEmpty()) {
            int semi = ct.indexOf(';');
            rec.mimeType = semi > 0 ? ct.substring(0, semi).trim() : ct.trim();
        }
    }

    private void extractFields(Object fields, Map<String, List<String>> target) {
        Integer count = asInt(invokeNoArg(fields, "getFieldCount"));
        if (count == null || count <= 0) return;
        try {
            Method getName = fields.getClass().getMethod("getFieldName", int.class);
            Method getVal = fields.getClass().getMethod("getFieldValue", int.class);
            getName.setAccessible(true);
            getVal.setAccessible(true);
            for (int i = 0; i < count; i++) {
                String name = asString(getName.invoke(fields, i));
                String val = asString(getVal.invoke(fields, i));
                putHeader(target, name, val);
            }
        } catch (Throwable ignored) {
        }
    }

    private boolean isRawStream(Object event, TrafficRecord rec) {
        if ("ws".equals(rec.protocol) || "wss".equals(rec.protocol)) return false;
        if ("tcp".equals(rec.protocol) || "socks".equals(rec.protocol) || "tunnel".equals(rec.protocol)) return true;
        Boolean isTunnel = asBool(invokeNoArg(event, "isTunnel"));
        Object reqHdr = invokeNoArg(event, "getRequestHeader");
        if (Boolean.TRUE.equals(isTunnel) && reqHdr == null) return true;
        return reqHdr == null && (rec.method == null || rec.method.isEmpty());
    }

    private void onRequestBodyChunk(Object event, TrafficRecord rec, byte[] buf, int len) {
        if (isRawStream(event, rec)) {
            if (rec.protocol == null || "http".equals(rec.protocol)) {
                rec.protocol = "tcp";
            }
            rec.addTcpChunk("client_to_server", Arrays.copyOf(buf, len));
            return;
        }
        ByteArrayOutputStream baos = reqBuffers.computeIfAbsent(rec.id, k -> new ByteArrayOutputStream());
        synchronized (baos) {
            if (baos.size() < TrafficRecord.MAX_BODY_CAPTURE_BYTES) {
                int allow = Math.min(len, TrafficRecord.MAX_BODY_CAPTURE_BYTES - baos.size());
                baos.write(buf, 0, allow);
            }
        }
    }

    private void onResponseBodyChunk(Object event, TrafficRecord rec, byte[] buf, int len) {
        if (isRawStream(event, rec)) {
            if (rec.protocol == null || "http".equals(rec.protocol)) {
                rec.protocol = "tcp";
            }
            rec.addTcpChunk("server_to_client", Arrays.copyOf(buf, len));
            return;
        }
        ByteArrayOutputStream baos = respBuffers.computeIfAbsent(rec.id, k -> new ByteArrayOutputStream());
        synchronized (baos) {
            if (baos.size() < TrafficRecord.MAX_BODY_CAPTURE_BYTES) {
                int allow = Math.min(len, TrafficRecord.MAX_BODY_CAPTURE_BYTES - baos.size());
                baos.write(buf, 0, allow);
            }
        }
    }

    private void flushRequestBody(Object event, TrafficRecord rec, boolean remove) {
        ByteArrayOutputStream baos = remove ? reqBuffers.remove(rec.id) : reqBuffers.get(rec.id);
        if (baos == null) return;
        byte[] raw;
        synchronized (baos) {
            raw = baos.toByteArray();
        }
        if (raw.length == 0) return;
        Boolean decoded = asBool(invokeNoArg(event, "isRequestBodyDecoded"));
        if (!Boolean.TRUE.equals(decoded)) {
            String ce = TrafficRecord.getHeaderFirst(rec.requestHeaders, "content-encoding");
            raw = tryDecompress(raw, ce, event != null ? event.getClass().getClassLoader() : null);
        }
        rec.setRequestBodySafe(raw);
    }

    private void flushResponseBody(Object event, TrafficRecord rec, boolean remove) {
        ByteArrayOutputStream baos = remove ? respBuffers.remove(rec.id) : respBuffers.get(rec.id);
        if (baos == null) return;
        byte[] raw;
        synchronized (baos) {
            raw = baos.toByteArray();
        }
        if (raw.length == 0) return;
        Boolean decoded = asBool(invokeNoArg(event, "isResponseBodyDecoded"));
        if (!Boolean.TRUE.equals(decoded)) {
            String ce = TrafficRecord.getHeaderFirst(rec.responseHeaders, "content-encoding");
            raw = tryDecompress(raw, ce, event != null ? event.getClass().getClassLoader() : null);
        }
        rec.setResponseBodySafe(raw);
    }

    private void upgradeToWebSocketProtocol(TrafficRecord rec) {
        if ("https".equalsIgnoreCase(rec.scheme) || "wss".equalsIgnoreCase(rec.protocol)) {
            rec.protocol = "wss";
        } else {
            rec.protocol = "ws";
        }
    }

    private void onWebSocketMessage(TrafficRecord rec, Object wsMsg, String fallbackDirection) {
        WsFrameRecord frame = new WsFrameRecord();
        frame.timestamp = System.currentTimeMillis();
        Object start = invokeNoArg(wsMsg, "getStart");
        if (start instanceof Date) {
            frame.timestamp = ((Date) start).getTime();
        }

        String direction = fallbackDirection;
        Object src = invokeNoArg(wsMsg, "getSource");
        if (src instanceof Enum<?>) {
            String srcName = ((Enum<?>) src).name();
            if ("CLIENT".equalsIgnoreCase(srcName)) direction = "client_to_server";
            else if ("SERVER".equalsIgnoreCase(srcName)) direction = "server_to_client";
        }
        frame.direction = direction;

        String opcode = "unknown";
        Object typeObj = invokeNoArg(wsMsg, "getType");
        if (typeObj instanceof Enum<?>) {
            opcode = ((Enum<?>) typeObj).name().toLowerCase(Locale.ROOT);
        } else if (typeObj != null) {
            opcode = typeObj.toString().toLowerCase(Locale.ROOT);
        }
        frame.opcode = opcode;

        byte[] content = asBytes(invokeNoArg(wsMsg, "getContent"));
        String strContent = asString(invokeNoArg(wsMsg, "getStringContent"));

        if (opcode.contains("text")) {
            if (strContent != null) {
                frame.textPayload = strContent;
                frame.payloadLength = content != null ? content.length : strContent.getBytes(StandardCharsets.UTF_8).length;
            } else if (content != null) {
                frame.textPayload = new String(content, StandardCharsets.UTF_8);
                frame.payloadLength = content.length;
            }
        } else if (content != null) {
            frame.binaryPayload = content;
            frame.payloadLength = content.length;
            if (strContent != null && !strContent.isEmpty() && opcode.contains("close")) {
                frame.textPayload = strContent;
            }
        } else if (strContent != null) {
            frame.textPayload = strContent;
            frame.payloadLength = strContent.getBytes(StandardCharsets.UTF_8).length;
        }

        rec.addWsFrame(frame);
    }

    private void finalizeTiming(Object event, TrafficRecord rec) {
        Object endObj = invokeNoArg(event, "getEndTime");
        long endMs = (endObj instanceof Date) ? ((Date) endObj).getTime() : System.currentTimeMillis();
        rec.endTime = endMs;
        if (rec.startTime > 0 && endMs >= rec.startTime) {
            rec.durationMs = endMs - rec.startTime;
        }
    }

    private static byte[] tryDecompress(byte[] raw, String contentEncoding, ClassLoader charlesLoader) {
        if (raw == null || raw.length == 0 || contentEncoding == null || contentEncoding.isEmpty()) {
            return raw;
        }
        String ce = contentEncoding.toLowerCase(Locale.ROOT).trim();
        try {
            if (ce.contains("gzip")) {
                try (GZIPInputStream gis = new GZIPInputStream(new ByteArrayInputStream(raw))) {
                    return readLimited(gis);
                }
            } else if (ce.contains("deflate")) {
                try (InflaterInputStream iis = new InflaterInputStream(new ByteArrayInputStream(raw))) {
                    return readLimited(iis);
                }
            } else if (ce.equals("br") || ce.contains("br")) {
                // 反射调用 Charles 自带 dec-0.1.2.jar 中的 org.brotli.dec.BrotliInputStream
                try (java.io.InputStream brIn = openReflectiveStream(
                        "org.brotli.dec.BrotliInputStream", new ByteArrayInputStream(raw), charlesLoader)) {
                    if (brIn != null) {
                        return readLimited(brIn);
                    }
                }
            } else if (ce.contains("zstd") || ce.contains("zst")) {
                // 反射调用 Charles 自带 zstd-jni 中的 com.github.luben.zstd.ZstdInputStream
                try (java.io.InputStream zstdIn = openReflectiveStream(
                        "com.github.luben.zstd.ZstdInputStream", new ByteArrayInputStream(raw), charlesLoader)) {
                    if (zstdIn != null) {
                        return readLimited(zstdIn);
                    }
                }
            }
        } catch (Throwable ignored) {
            // 解压失败或依赖不可用时安全降级保留原始字节
        }
        return raw;
    }

    private static java.io.InputStream openReflectiveStream(String className, java.io.InputStream in, ClassLoader preferred) {
        ClassLoader[] loaders = new ClassLoader[]{
                preferred,
                Thread.currentThread().getContextClassLoader(),
                ClassLoader.getSystemClassLoader(),
                NativeProxyListener.class.getClassLoader()
        };
        for (ClassLoader cl : loaders) {
            if (cl == null) continue;
            try {
                Class<?> cls = Class.forName(className, true, cl);
                java.lang.reflect.Constructor<?> ctor = cls.getConstructor(java.io.InputStream.class);
                return (java.io.InputStream) ctor.newInstance(in);
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    private static byte[] readLimited(java.io.InputStream in) throws java.io.IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int n;
        while ((n = in.read(buf)) != -1) {
            int allow = Math.min(n, TrafficRecord.MAX_BODY_CAPTURE_BYTES - out.size());
            if (allow > 0) out.write(buf, 0, allow);
            if (out.size() >= TrafficRecord.MAX_BODY_CAPTURE_BYTES) break;
        }
        return out.toByteArray();
    }

    private static Object invokeNoArg(Object target, String name) {
        if (target == null) return null;
        try {
            Method m = target.getClass().getMethod(name);
            m.setAccessible(true);
            return m.invoke(target);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static String asString(Object o) {
        return o == null ? null : String.valueOf(o);
    }

    private static Integer asInt(Object o) {
        return o instanceof Number ? ((Number) o).intValue() : null;
    }

    private static Long asLong(Object o) {
        return o instanceof Number ? ((Number) o).longValue() : null;
    }

    private static Boolean asBool(Object o) {
        return o instanceof Boolean ? (Boolean) o : null;
    }

    private static byte[] asBytes(Object o) {
        if (o == null) return null;
        if (o instanceof byte[]) return (byte[]) o;
        if (o instanceof String) return ((String) o).getBytes(StandardCharsets.UTF_8);
        return null;
    }

    private static void putHeader(Map<String, List<String>> map, String name, String value) {
        if (name == null || name.isEmpty()) return;
        synchronized (map) {
            List<String> list = map.computeIfAbsent(name, k -> new ArrayList<>());
            if (value != null && !list.contains(value)) {
                list.add(value);
            }
        }
    }
}
