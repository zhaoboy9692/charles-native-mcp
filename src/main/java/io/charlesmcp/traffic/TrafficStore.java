package io.charlesmcp.traffic;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Date;
import java.util.Deque;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.swing.tree.TreeNode;

/**
 * 线程安全的全协议流量环形缓冲区。
 * 支持按原生 Transaction 对象去重合并、按 ID O(1) 查询、多维度过滤与全文检索。
 */
public class TrafficStore {

    private final int maxCapacity;
    private final AtomicLong idGenerator = new AtomicLong(1);
    private final Deque<TrafficRecord> ring = new ArrayDeque<>();
    private final Map<Long, TrafficRecord> byId = new ConcurrentHashMap<>();
    private final Map<Integer, Long> nativeIdentityToId = new ConcurrentHashMap<>();

    public TrafficStore(int maxCapacity) {
        this.maxCapacity = Math.max(100, maxCapacity);
    }

    public TrafficStore() {
        this(Integer.getInteger("charles.mcp.maxRecords", 2000));
    }

    /**
     * 为 Charles 原生 Transaction 对象查找或创建对应的 TrafficRecord。
     */
    public TrafficRecord getOrCreateForNative(Object nativeTx) {
        if (nativeTx == null) {
            return createNew();
        }
        int identity = System.identityHashCode(nativeTx);
        Long existingId = nativeIdentityToId.get(identity);
        if (existingId != null) {
            TrafficRecord rec = byId.get(existingId);
            if (rec != null && rec.nativeTxRef != null && rec.nativeTxRef.get() == nativeTx) {
                return rec;
            }
        }
        TrafficRecord created = createNew();
        created.nativeTxRef = new WeakReference<>(nativeTx);
        nativeIdentityToId.put(identity, created.id);
        return created;
    }

    public TrafficRecord createNew() {
        TrafficRecord rec = new TrafficRecord(idGenerator.getAndIncrement());
        synchronized (ring) {
            while (ring.size() >= maxCapacity) {
                TrafficRecord evicted = ring.pollFirst();
                if (evicted != null) {
                    byId.remove(evicted.id);
                    Object ref = evicted.nativeTxRef != null ? evicted.nativeTxRef.get() : null;
                    if (ref != null) {
                        nativeIdentityToId.remove(System.identityHashCode(ref), evicted.id);
                    }
                }
            }
            ring.addLast(rec);
            byId.put(rec.id, rec);
        }
        return rec;
    }

    public TrafficRecord get(long id) {
        return byId.get(id);
    }

    public int size() {
        synchronized (ring) {
            return ring.size();
        }
    }

    public int clear() {
        synchronized (ring) {
            int count = ring.size();
            ring.clear();
            byId.clear();
            nativeIdentityToId.clear();
            return count;
        }
    }

    public List<TrafficRecord> snapshot(boolean newestFirst) {
        List<TrafficRecord> list;
        synchronized (ring) {
            list = new ArrayList<>(ring);
        }
        if (newestFirst) {
            java.util.Collections.reverse(list);
        }
        return list;
    }

    public JsonObject listSummary(String hostFilter, String protocolFilter, String methodFilter,
                                  Integer statusCodeFilter, String pathContains,
                                  int offset, int limit, boolean newestFirst) {
        List<TrafficRecord> all = snapshot(newestFirst);
        List<TrafficRecord> matched = new ArrayList<>();

        String hostLc = hostFilter != null ? hostFilter.toLowerCase(Locale.ROOT) : null;
        String protoLc = protocolFilter != null ? protocolFilter.toLowerCase(Locale.ROOT) : null;
        String methodUc = methodFilter != null ? methodFilter.toUpperCase(Locale.ROOT) : null;
        String pathLc = pathContains != null ? pathContains.toLowerCase(Locale.ROOT) : null;

        for (TrafficRecord r : all) {
            if (hostLc != null && !hostLc.isEmpty()) {
                if (r.host == null || !r.host.toLowerCase(Locale.ROOT).contains(hostLc)) continue;
            }
            if (protoLc != null && !protoLc.isEmpty()) {
                if (r.protocol == null || !r.protocol.equalsIgnoreCase(protoLc)) continue;
            }
            if (methodUc != null && !methodUc.isEmpty()) {
                if (r.method == null || !r.method.equalsIgnoreCase(methodUc)) continue;
            }
            if (statusCodeFilter != null && statusCodeFilter > 0) {
                if (r.statusCode != statusCodeFilter) continue;
            }
            if (pathLc != null && !pathLc.isEmpty()) {
                String u = r.computeUrl().toLowerCase(Locale.ROOT);
                if (!u.contains(pathLc)) continue;
            }
            matched.add(r);
        }

        int start = Math.max(0, offset);
        int lim = Math.max(1, Math.min(limit, 200));
        int end = Math.min(matched.size(), start + lim);

        JsonArray items = new JsonArray();
        for (int i = start; i < end; i++) {
            items.add(matched.get(i).toSummaryJson());
        }

        JsonObject res = new JsonObject();
        res.addProperty("totalCaptured", all.size());
        res.addProperty("totalMatched", matched.size());
        res.addProperty("offset", start);
        res.addProperty("limit", lim);
        res.add("items", items);
        return res;
    }

    public JsonObject search(String query, String scope, String protocolFilter, boolean regex, int limit) {
        if (query == null || query.isEmpty()) {
            throw new IllegalArgumentException("query must not be empty");
        }
        String sc = (scope == null || scope.isEmpty()) ? "all" : scope.toLowerCase(Locale.ROOT);
        Pattern pattern = regex
                ? Pattern.compile(query, Pattern.CASE_INSENSITIVE)
                : Pattern.compile(Pattern.quote(query), Pattern.CASE_INSENSITIVE);

        int maxResults = Math.max(1, Math.min(limit, 100));
        JsonArray hits = new JsonArray();

        for (TrafficRecord r : snapshot(true)) {
            if (hits.size() >= maxResults) break;
            if (protocolFilter != null && !protocolFilter.isEmpty()
                    && (r.protocol == null || !r.protocol.equalsIgnoreCase(protocolFilter))) {
                continue;
            }

            String matchIn = null;
            String snippet = null;

            if (("all".equals(sc) || "url".equals(sc))) {
                snippet = findSnippet(pattern, r.computeUrl());
                if (snippet != null) matchIn = "url";
            }
            if (matchIn == null && ("all".equals(sc) || "headers".equals(sc))) {
                snippet = findSnippet(pattern, headersToString(r.requestHeaders));
                if (snippet != null) {
                    matchIn = "requestHeaders";
                } else {
                    snippet = findSnippet(pattern, headersToString(r.responseHeaders));
                    if (snippet != null) matchIn = "responseHeaders";
                }
            }
            if (matchIn == null && ("all".equals(sc) || "body".equals(sc))) {
                if (r.requestBody != null) {
                    snippet = findSnippet(pattern, new String(r.requestBody, StandardCharsets.UTF_8));
                    if (snippet != null) matchIn = "requestBody";
                }
                if (matchIn == null && r.responseBody != null) {
                    snippet = findSnippet(pattern, new String(r.responseBody, StandardCharsets.UTF_8));
                    if (snippet != null) matchIn = "responseBody";
                }
            }
            if (matchIn == null && ("all".equals(sc) || "ws".equals(sc))) {
                synchronized (r.wsFrames) {
                    for (WsFrameRecord f : r.wsFrames) {
                        snippet = findSnippet(pattern, f.searchableText());
                        if (snippet != null) {
                            matchIn = "wsFrame#" + f.index;
                            break;
                        }
                    }
                }
            }
            if (matchIn == null && ("all".equals(sc) || "tcp".equals(sc))) {
                synchronized (r.tcpChunks) {
                    for (TcpChunkRecord c : r.tcpChunks) {
                        snippet = findSnippet(pattern, c.searchableText());
                        if (snippet != null) {
                            matchIn = "tcpChunk#" + c.index;
                            break;
                        }
                    }
                }
            }

            if (matchIn != null) {
                JsonObject hit = r.toSummaryJson();
                hit.addProperty("matchedIn", matchIn);
                hit.addProperty("snippet", snippet);
                hits.add(hit);
            }
        }

        JsonObject res = new JsonObject();
        res.addProperty("query", query);
        res.addProperty("scope", sc);
        res.addProperty("hitCount", hits.size());
        res.add("hits", hits);
        return res;
    }

    public JsonObject stats() {
        List<TrafficRecord> all = snapshot(false);
        Map<String, Integer> byProto = new HashMap<>();
        Map<String, Integer> byHost = new HashMap<>();
        long totalWsFrames = 0;
        long totalTcpChunks = 0;

        for (TrafficRecord r : all) {
            String p = r.protocol != null ? r.protocol : "unknown";
            byProto.merge(p, 1, Integer::sum);
            if (r.host != null && !r.host.isEmpty()) {
                byHost.merge(r.host, 1, Integer::sum);
            }
            totalWsFrames += r.wsFrames.size();
            totalTcpChunks += r.tcpChunks.size();
        }

        JsonObject res = new JsonObject();
        res.addProperty("capturedCount", all.size());
        res.addProperty("maxCapacity", maxCapacity);
        res.addProperty("totalWsFrames", totalWsFrames);
        res.addProperty("totalTcpChunks", totalTcpChunks);
        if (!all.isEmpty()) {
            res.addProperty("oldestId", all.get(0).id);
            res.addProperty("newestId", all.get(all.size() - 1).id);
        }

        JsonObject protoObj = new JsonObject();
        byProto.forEach(protoObj::addProperty);
        res.add("byProtocol", protoObj);

        JsonArray topHosts = new JsonArray();
        byHost.entrySet().stream()
                .sorted((a, b) -> Integer.compare(b.getValue(), a.getValue()))
                .limit(15)
                .forEach(e -> {
                    JsonObject h = new JsonObject();
                    h.addProperty("host", e.getKey());
                    h.addProperty("count", e.getValue());
                    topHosts.add(h);
                });
        res.add("topHosts", topHosts);
        return res;
    }

    private static String headersToString(Map<String, List<String>> headers) {
        StringBuilder sb = new StringBuilder();
        synchronized (headers) {
            for (Map.Entry<String, List<String>> e : headers.entrySet()) {
                if (e.getValue() == null) continue;
                for (String v : e.getValue()) {
                    sb.append(e.getKey()).append(": ").append(v).append('\n');
                }
            }
        }
        return sb.toString();
    }

    private static String findSnippet(Pattern pattern, String text) {
        if (text == null || text.isEmpty()) return null;
        Matcher m = pattern.matcher(text);
        if (!m.find()) return null;
        int start = Math.max(0, m.start() - 60);
        int end = Math.min(text.length(), m.end() + 100);
        String s = text.substring(start, end).replace('\r', ' ').replace('\n', ' ');
        return (start > 0 ? "..." : "") + s + (end < text.length() ? "..." : "");
    }

    /**
     * 将 Charles 内存 Session（如打开/导入的 .chls / .har）中的所有 Transaction 转换为 TrafficRecord 灌入缓冲。
     * 零硬编码混淆名，跨 Charles 5.2.2 / 5.2.3 / 5.x / 4.x 通用。
     *
     * @param session Charles Session 对象（com.charlesproxy.model.vuof 等 TreeNode 根节点）
     * @return 成功导入到 TrafficStore 的记录条数
     */
    public int importFromCharlesSession(Object session) {
        if (session == null) return 0;
        List<Object> transactions = new ArrayList<>();
        IdentityHashMap<Object, Boolean> visited = new IdentityHashMap<>();
        collectTransactions(session, transactions, visited, 0);

        int imported = 0;
        for (Object tx : transactions) {
            if (importSingleTransaction(tx)) {
                imported++;
            }
        }
        return imported;
    }

    private void collectTransactions(Object node, List<Object> out, IdentityHashMap<Object, Boolean> visited, int depth) {
        if (node == null || depth > 32) return;
        if (visited.put(node, Boolean.TRUE) != null) return;

        String clsName = node.getClass().getName();
        if ("com.xk72.charles.model.Transaction".equals(clsName) || isCharles5xTransactionNode(node.getClass())) {
            out.add(node);
            // 5.x 的 Wtxy 也可能挂有子节点（如隧道内的子事务），继续向下遍历
        }

        // 1. 若节点实现了 TreeNode
        if (node instanceof TreeNode) {
            TreeNode tn = (TreeNode) node;
            int count = tn.getChildCount();
            for (int i = 0; i < count; i++) {
                collectTransactions(tn.getChildAt(i), out, visited, depth + 1);
            }
        }

        // 2. 遍历当前类及父类的直接字段（LuPG.children 为 List<LuPG>，叶子节点为 Wtxy 或持 Transaction）
        Class<?> c = node.getClass();
        while (c != null && c != Object.class) {
            for (Field f : c.getDeclaredFields()) {
                if (Modifier.isStatic(f.getModifiers()) || f.getType().isPrimitive()) continue;
                String ftName = f.getType().getName();
                try {
                    if ("com.xk72.charles.model.Transaction".equals(ftName)) {
                        f.setAccessible(true);
                        Object tx = f.get(node);
                        if (tx != null && visited.put(tx, Boolean.TRUE) == null) {
                            out.add(tx);
                        }
                    } else if (Collection.class.isAssignableFrom(f.getType())) {
                        f.setAccessible(true);
                        Object col = f.get(node);
                        if (col instanceof Collection<?>) {
                            List<?> snapshotCol;
                            synchronized (col) {
                                snapshotCol = new ArrayList<>((Collection<?>) col);
                            }
                            for (Object item : snapshotCol) {
                                if (item == null) continue;
                                String iname = item.getClass().getName();
                                if (item instanceof TreeNode
                                        || "com.xk72.charles.model.Transaction".equals(iname)
                                        || iname.contains(".model.")
                                        || isCharles5xTransactionNode(item.getClass())) {
                                    collectTransactions(item, out, visited, depth + 1);
                                }
                            }
                        }
                    }
                } catch (Throwable ignored) {
                }
            }
            c = c.getSuperclass();
        }
    }

    /**
     * 识别 Charles 5.x 的事务节点（如 com.charlesproxy.model.Wtxy）：
     * 唯一特征：含 public Fields xxx(TransactionSide) 方法。
     */
    private static boolean isCharles5xTransactionNode(Class<?> cls) {
        for (Method m : cls.getMethods()) {
            if (m.getParameterCount() == 1
                    && "com.xk72.proxy.Fields".equals(m.getReturnType().getName())
                    && m.getParameterTypes()[0].getSimpleName().equals("TransactionSide")) {
                return true;
            }
        }
        return false;
    }

    private boolean importSingleTransaction(Object tx) {
        if ("com.xk72.charles.model.Transaction".equals(tx.getClass().getName())) {
            return importLegacyTransaction(tx);
        }
        return importCharles5xTransaction(tx);
    }

    private boolean importCharles5xTransaction(Object tx) {
        try {
            Class<?> cls = tx.getClass();
            Method getFieldsBySide = null;
            Method getLocation = null;
            Method getUrl = null;
            List<Method> getBodyBySide = new ArrayList<>();
            Class<?> sideEnumClass = null;

            for (Method m : cls.getMethods()) {
                if (Modifier.isStatic(m.getModifiers())) continue;
                int pc = m.getParameterCount();
                Class<?> rt = m.getReturnType();
                if (pc == 1 && m.getParameterTypes()[0].getSimpleName().equals("TransactionSide")) {
                    sideEnumClass = m.getParameterTypes()[0];
                    if ("com.xk72.proxy.Fields".equals(rt.getName())) {
                        getFieldsBySide = m;
                    } else if (rt == byte[].class) {
                        getBodyBySide.add(m);
                    }
                } else if (pc == 0 && "com.xk72.common.net.Location".equals(rt.getName())) {
                    getLocation = m;
                } else if (pc == 0 && rt == java.net.URL.class) {
                    getUrl = m;
                }
            }

            if (sideEnumClass == null || !sideEnumClass.isEnum()) {
                return false;
            }

            Object reqSide = null;
            Object respSide = null;
            for (Object c : sideEnumClass.getEnumConstants()) {
                String n = ((Enum<?>) c).name();
                if ("REQUEST".equalsIgnoreCase(n)) reqSide = c;
                else if ("RESPONSE".equalsIgnoreCase(n)) respSide = c;
            }

            TrafficRecord rec = getOrCreateForNative(tx);

            // 1. Location 与 URL
            if (getLocation != null) {
                getLocation.setAccessible(true);
                Object loc = getLocation.invoke(tx);
                if (loc != null) {
                    String proto = asStr(invoke0(loc, "getProtocol"));
                    if (proto != null && !proto.isEmpty()) {
                        rec.scheme = proto.toLowerCase(Locale.ROOT);
                        rec.protocol = rec.scheme;
                    }
                    String host = asStr(invoke0(loc, "getHost"));
                    if (host != null && !host.isEmpty()) rec.host = host;
                    String portStr = asStr(invoke0(loc, "getPort"));
                    if (portStr != null && !portStr.isEmpty()) {
                        try { rec.port = Integer.parseInt(portStr); } catch (NumberFormatException ignored) {}
                    }
                    String path = asStr(invoke0(loc, "getPath"));
                    if (path != null && !path.isEmpty()) rec.path = path;
                    String query = asStr(invoke0(loc, "getQuery"));
                    if (query != null && !query.isEmpty()) rec.query = query;
                }
            }
            if (getUrl != null) {
                getUrl.setAccessible(true);
                Object u = getUrl.invoke(tx);
                if (u != null) rec.url = u.toString();
            }

            // 2. Request / Response Headers (HttpFields)
            if (getFieldsBySide != null) {
                getFieldsBySide.setAccessible(true);
                if (reqSide != null) {
                    Object reqFields = getFieldsBySide.invoke(tx, reqSide);
                    extractHeadersFromFields(reqFields, rec.requestHeaders);
                    String m = asStr(invoke0(reqFields, "getRequestMethod"));
                    if (m != null && !m.isEmpty()) rec.method = m;
                    String pv = asStr(invoke0(reqFields, "getRequestProtocolVersion"));
                    if (pv != null && !pv.isEmpty()) rec.protocolVersion = pv;
                }
                if (respSide != null) {
                    Object respFields = getFieldsBySide.invoke(tx, respSide);
                    extractHeadersFromFields(respFields, rec.responseHeaders);
                    Object sc = invoke0(respFields, "getResponseStatus");
                    if (sc instanceof Number && ((Number) sc).intValue() > 0) {
                        rec.statusCode = ((Number) sc).intValue();
                    }
                    String reason = asStr(invoke0(respFields, "getResponseStatusDescription"));
                    if (reason != null && !reason.isEmpty()) rec.responseReason = reason;
                }
            }

            String ct = TrafficRecord.getHeaderFirst(rec.responseHeaders, "content-type");
            if (ct != null && !ct.isEmpty()) {
                int semi = ct.indexOf(';');
                rec.mimeType = semi > 0 ? ct.substring(0, semi).trim() : ct.trim();
            }

            // 3. Request / Response Bodies（在两个 byte[](TransactionSide) 方法中优先取较长/已解码的非空载荷）
            if (!getBodyBySide.isEmpty()) {
                if (reqSide != null) {
                    byte[] best = extractBestBody(tx, getBodyBySide, reqSide);
                    if (best != null && best.length > 0) rec.setRequestBodySafe(best);
                }
                if (respSide != null) {
                    byte[] best = extractBestBody(tx, getBodyBySide, respSide);
                    if (best != null && best.length > 0) rec.setResponseBodySafe(best);
                }
            }

            // 4. ProxyEventStatus 字段
            for (Field f : cls.getDeclaredFields()) {
                if ("com.xk72.proxy.ProxyEventStatus".equals(f.getType().getName())) {
                    f.setAccessible(true);
                    Object st = f.get(tx);
                    if (st != null) rec.status = st.toString();
                    break;
                }
            }
            if (rec.status == null || "ACTIVE".equals(rec.status)) {
                rec.status = "COMPLETE";
            }

            // 5. 起止时间（取类上第一个与最后一个非 null Date 字段）
            long minDate = Long.MAX_VALUE;
            long maxDate = 0L;
            for (Field f : cls.getDeclaredFields()) {
                if (f.getType() == Date.class) {
                    f.setAccessible(true);
                    Object d = f.get(tx);
                    if (d instanceof Date) {
                        long ms = ((Date) d).getTime();
                        if (ms > 0) {
                            if (ms < minDate) minDate = ms;
                            if (ms > maxDate) maxDate = ms;
                        }
                    }
                }
            }
            if (minDate < Long.MAX_VALUE) rec.startTime = minDate;
            if (maxDate > 0) {
                rec.endTime = maxDate;
                if (rec.startTime > 0 && rec.endTime >= rec.startTime) {
                    rec.durationMs = rec.endTime - rec.startTime;
                }
            }
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static byte[] extractBestBody(Object tx, List<Method> methods, Object side) {
        byte[] best = null;
        for (Method m : methods) {
            try {
                m.setAccessible(true);
                Object res = m.invoke(tx, side);
                if (res instanceof byte[]) {
                    byte[] arr = (byte[]) res;
                    if (arr.length > 0 && (best == null || arr.length > best.length)) {
                        best = arr;
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        return best;
    }

    private boolean importLegacyTransaction(Object tx) {
        try {
            TrafficRecord rec = getOrCreateForNative(tx);
            String method = asStr(invoke0(tx, "getMethod"));
            if (method != null && !method.isEmpty()) rec.method = method;

            String proto = asStr(invoke0(tx, "getProtocol"));
            if (proto != null && !proto.isEmpty()) {
                rec.scheme = proto.toLowerCase(Locale.ROOT);
                rec.protocol = rec.scheme;
            }
            String protoVer = asStr(invoke0(tx, "getProtocolVersion"));
            if (protoVer != null && !protoVer.isEmpty()) rec.protocolVersion = protoVer;

            String host = asStr(invoke0(tx, "getHost"));
            if (host != null && !host.isEmpty()) rec.host = host;

            Object portObj = invoke0(tx, "getActualPort");
            if (!(portObj instanceof Number) || ((Number) portObj).intValue() <= 0) {
                portObj = invoke0(tx, "getPort");
            }
            if (portObj instanceof Number && ((Number) portObj).intValue() > 0) {
                rec.port = ((Number) portObj).intValue();
            }

            String path = asStr(invoke0(tx, "getPath"));
            if (path != null && !path.isEmpty()) rec.path = path;

            String query = asStr(invoke0(tx, "getQuery"));
            if (query != null && !query.isEmpty()) rec.query = query;

            String urlStr = asStr(invoke0(tx, "toUrlString"));
            if (urlStr != null && !urlStr.isEmpty()) rec.url = urlStr;

            Object statusCodeObj = invoke0(tx, "getResponseStatus");
            if (statusCodeObj instanceof Number && ((Number) statusCodeObj).intValue() > 0) {
                rec.statusCode = ((Number) statusCodeObj).intValue();
            }

            Object statusObj = invoke0(tx, "getStatus");
            rec.status = statusObj != null ? statusObj.toString() : "COMPLETE";

            Object startObj = invoke0(tx, "getStartTime");
            if (startObj instanceof Date) rec.startTime = ((Date) startObj).getTime();
            Object endObj = invoke0(tx, "getEndTime");
            if (endObj instanceof Date) {
                rec.endTime = ((Date) endObj).getTime();
                if (rec.startTime > 0 && rec.endTime >= rec.startTime) {
                    rec.durationMs = rec.endTime - rec.startTime;
                }
            }

            Object reqHdr = invoke0(tx, "getRequestHeader");
            extractHeadersFromFields(reqHdr, rec.requestHeaders);
            Object respHdr = invoke0(tx, "getResponseHeader");
            extractHeadersFromFields(respHdr, rec.responseHeaders);

            String ct = TrafficRecord.getHeaderFirst(rec.responseHeaders, "content-type");
            if (ct != null && !ct.isEmpty()) {
                int semi = ct.indexOf(';');
                rec.mimeType = semi > 0 ? ct.substring(0, semi).trim() : ct.trim();
            }

            Object reqBody = invoke0(tx, "getDecodedRequestBody");
            if (!(reqBody instanceof byte[]) || ((byte[]) reqBody).length == 0) {
                reqBody = invoke0(tx, "getRequestBody");
            }
            if (reqBody instanceof byte[] && ((byte[]) reqBody).length > 0) {
                rec.setRequestBodySafe((byte[]) reqBody);
            }

            Object respBody = invoke0(tx, "getDecodedResponseBody");
            if (!(respBody instanceof byte[]) || ((byte[]) respBody).length == 0) {
                respBody = invoke0(tx, "getResponseBody");
            }
            if (respBody instanceof byte[] && ((byte[]) respBody).length > 0) {
                rec.setResponseBodySafe((byte[]) respBody);
            }

            // WebSocket 消息导入
            Object wsMsgs = invoke0(tx, "getWebSocketMessages");
            if (wsMsgs instanceof Collection<?>) {
                Collection<?> col = (Collection<?>) wsMsgs;
                if (!col.isEmpty()) {
                    rec.protocol = "https".equalsIgnoreCase(rec.scheme) ? "wss" : "ws";
                    for (Object m : col) {
                        if (m == null) continue;
                        WsFrameRecord f = new WsFrameRecord();
                        Object st = invoke0(m, "getStart");
                        f.timestamp = st instanceof Date ? ((Date) st).getTime() : System.currentTimeMillis();
                        Object src = invoke0(m, "getSource");
                        String srcName = src instanceof Enum<?> ? ((Enum<?>) src).name() : "";
                        f.direction = "CLIENT".equalsIgnoreCase(srcName) ? "client_to_server"
                                : ("SERVER".equalsIgnoreCase(srcName) ? "server_to_client" : "unknown");
                        Object typeObj = invoke0(m, "getType");
                        f.opcode = typeObj instanceof Enum<?> ? ((Enum<?>) typeObj).name().toLowerCase(Locale.ROOT) : "unknown";
                        Object content = invoke0(m, "getContent");
                        String strContent = asStr(invoke0(m, "getStringContent"));
                        if (f.opcode.contains("text") && strContent != null) {
                            f.textPayload = strContent;
                            f.payloadLength = content instanceof byte[] ? ((byte[]) content).length : strContent.getBytes(StandardCharsets.UTF_8).length;
                        } else if (content instanceof byte[]) {
                            f.binaryPayload = (byte[]) content;
                            f.payloadLength = f.binaryPayload.length;
                        }
                        rec.addWsFrame(f);
                    }
                }
            }
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static void extractHeadersFromFields(Object fields, Map<String, List<String>> target) {
        if (fields == null) return;
        try {
            Object countObj = invoke0(fields, "getFieldCount");
            if (!(countObj instanceof Number)) return;
            int count = ((Number) countObj).intValue();
            Method getName = fields.getClass().getMethod("getFieldName", int.class);
            Method getVal = fields.getClass().getMethod("getFieldValue", int.class);
            getName.setAccessible(true);
            getVal.setAccessible(true);
            for (int i = 0; i < count; i++) {
                String n = asStr(getName.invoke(fields, i));
                String v = asStr(getVal.invoke(fields, i));
                if (n == null || n.isEmpty()) continue;
                synchronized (target) {
                    List<String> list = target.computeIfAbsent(n, k -> new ArrayList<>());
                    if (v != null && !list.contains(v)) list.add(v);
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static Object invoke0(Object target, String name) {
        if (target == null) return null;
        try {
            Method m = target.getClass().getMethod(name);
            m.setAccessible(true);
            return m.invoke(target);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static String asStr(Object o) {
        return o == null ? null : String.valueOf(o);
    }
}
