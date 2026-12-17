package io.charlesmcp.traffic;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import java.lang.ref.WeakReference;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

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
}
