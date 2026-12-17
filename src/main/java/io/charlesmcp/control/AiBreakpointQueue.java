package io.charlesmcp.control;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 无弹窗 AI 断点挂起队列。
 * 当 Charles 内部断点与 Swing GUI 耦合时，可结合 ProxyListener / Interceptor 挂起命中的请求或响应，
 * 由 AI 通过 MCP 工具 list_paused / resume / modify / abort 异步决策放行、改包或中止。
 */
public final class AiBreakpointQueue {

    public enum DecisionType {
        RESUME,
        MODIFY,
        ABORT
    }

    public static final class Decision {
        public final DecisionType type;
        public final String method;
        public final String url;
        public final String path;
        public final Integer statusCode;
        public final Map<String, String> headers;
        public final List<String> removeHeaders;
        public final String body;
        public final String bodyBase64;

        public Decision(DecisionType type, String method, String url, Integer statusCode,
                        Map<String, String> headers, String body) {
            this(type, method, url, null, statusCode, headers, null, body, null);
        }

        public Decision(DecisionType type, String method, String url, String path, Integer statusCode,
                        Map<String, String> headers, List<String> removeHeaders, String body, String bodyBase64) {
            this.type = type;
            this.method = method;
            this.url = url;
            this.path = path;
            this.statusCode = statusCode;
            this.headers = headers;
            this.removeHeaders = removeHeaders;
            this.body = body;
            this.bodyBase64 = bodyBase64;
        }

        public static Decision resume() {
            return new Decision(DecisionType.RESUME, null, null, null, null, null);
        }

        public static Decision abort() {
            return new Decision(DecisionType.ABORT, null, null, null, null, null);
        }
    }

    public static final class PausedItem {
        public final String id;
        public final String phase; // "request" or "response"
        public final String method;
        public final String url;
        public final int statusCode;
        public final Map<String, String> headers;
        public final String bodyPreview;
        public final long createdAtMs;
        public final CompletableFuture<Decision> future;

        public PausedItem(String id, String phase, String method, String url, int statusCode,
                          Map<String, String> headers, String bodyPreview) {
            this.id = id;
            this.phase = phase;
            this.method = method;
            this.url = url;
            this.statusCode = statusCode;
            this.headers = headers;
            this.bodyPreview = bodyPreview;
            this.createdAtMs = System.currentTimeMillis();
            this.future = new CompletableFuture<>();
        }

        public JsonObject toJson() {
            JsonObject obj = new JsonObject();
            obj.addProperty("id", id);
            obj.addProperty("phase", phase);
            if (method != null) obj.addProperty("method", method);
            if (url != null) obj.addProperty("url", url);
            if (statusCode > 0) obj.addProperty("statusCode", statusCode);
            obj.addProperty("createdAtMs", createdAtMs);
            obj.addProperty("waitingMs", System.currentTimeMillis() - createdAtMs);
            if (headers != null) {
                JsonObject h = new JsonObject();
                for (Map.Entry<String, String> e : headers.entrySet()) {
                    h.addProperty(e.getKey(), e.getValue());
                }
                obj.add("headers", h);
            }
            if (bodyPreview != null) {
                obj.addProperty("bodyPreview", bodyPreview);
            }
            return obj;
        }
    }

    private static final AiBreakpointQueue INSTANCE = new AiBreakpointQueue();

    private final AtomicLong seq = new AtomicLong(1);
    private final ConcurrentHashMap<String, PausedItem> paused = new ConcurrentHashMap<>();
    private volatile boolean interceptEnabled = false;
    private volatile long defaultTimeoutSeconds = 120;

    private AiBreakpointQueue() {
    }

    public static AiBreakpointQueue getInstance() {
        return INSTANCE;
    }

    public boolean isInterceptEnabled() {
        return interceptEnabled;
    }

    public void setInterceptEnabled(boolean enabled) {
        this.interceptEnabled = enabled;
        if (!enabled) {
            resumeAll();
        }
    }

    public long getDefaultTimeoutSeconds() {
        return defaultTimeoutSeconds;
    }

    public void setDefaultTimeoutSeconds(long seconds) {
        if (seconds >= 5 && seconds <= 3600) {
            this.defaultTimeoutSeconds = seconds;
        }
    }

    /**
     * 挂起一个命中断点的事务，阻塞等待 AI 决策或超时自动放行。
     */
    public Decision pauseAndAwait(String phase, String method, String url, int statusCode,
                                  Map<String, String> headers, String bodyPreview) {
        String id = "bp-" + seq.getAndIncrement();
        PausedItem item = new PausedItem(id, phase, method, url, statusCode, headers, bodyPreview);
        paused.put(id, item);
        try {
            return item.future.get(defaultTimeoutSeconds, TimeUnit.SECONDS);
        } catch (Exception e) {
            return Decision.resume();
        } finally {
            paused.remove(id);
        }
    }

    public JsonArray listPaused() {
        JsonArray arr = new JsonArray();
        for (PausedItem item : paused.values()) {
            arr.add(item.toJson());
        }
        return arr;
    }

    public int pausedCount() {
        return paused.size();
    }

    public boolean complete(String id, Decision decision) {
        if (id == null) {
            return false;
        }
        PausedItem item = paused.remove(id);
        if (item == null) {
            return false;
        }
        return item.future.complete(decision);
    }

    public int resumeAll() {
        int count = 0;
        for (String id : paused.keySet()) {
            PausedItem item = paused.remove(id);
            if (item != null && item.future.complete(Decision.resume())) {
                count++;
            }
        }
        return count;
    }

    public int abortAll() {
        int count = 0;
        for (String id : paused.keySet()) {
            PausedItem item = paused.remove(id);
            if (item != null && item.future.complete(Decision.abort())) {
                count++;
            }
        }
        return count;
    }
}
