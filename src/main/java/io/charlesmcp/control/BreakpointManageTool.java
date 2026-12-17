package io.charlesmcp.control;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import io.charlesmcp.mcp.JsonRpcModels;
import io.charlesmcp.mcp.McpTool;
import io.charlesmcp.reflect.CharlesHandles;
import io.charlesmcp.reflect.ReflectUtil;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * breakpoint_manage 工具：
 * 1. 管理 Charles BreakpointsTool 规则增删改查与开关；
 * 2. 提供无弹窗 AI 断点挂起队列（基于 OrderedProxyListener 拦截，支持 list_paused / resume / modify / abort）。
 */
public class BreakpointManageTool implements McpTool {

    private static final String ATTR_MATCH_REQ = "io.charlesmcp.bp.matchReq";
    private static final String ATTR_MATCH_RESP = "io.charlesmcp.bp.matchResp";

    private final CharlesHandles handles;
    private final AtomicBoolean listenerRegistered = new AtomicBoolean(false);
    private volatile Object listenerProxy;

    public BreakpointManageTool(CharlesHandles handles) {
        this.handles = handles;
    }

    @Override
    public String name() {
        return "breakpoint_manage";
    }

    @Override
    public String description() {
        return "Manage Breakpoints rules (list/add/remove/clear/set_enabled) and headless AI breakpoint queue (set_ai_intercept/list_paused/resume/modify/abort/resume_all/abort_all).";
    }

    @Override
    public JsonObject inputSchema() {
        return JsonRpcModels.schema()
                .strEnum("action", "Action to perform",
                        "list", "add", "remove", "clear", "set_enabled",
                        "set_ai_intercept", "list_paused", "resume", "modify", "abort", "resume_all", "abort_all")
                .bool("enabled", "Tool/rule/AI-intercept enabled state")
                .integer("index", "0-based rule index for remove")
                .obj("location", "Location object {protocol, host, port, path, query}")
                .str("host", "Shorthand host if location not provided")
                .str("method", "HTTP method filter (e.g. GET, POST) or modified method")
                .bool("request", "Break on request (default true)")
                .bool("response", "Break on response (default false)")
                .integer("timeout_seconds", "AI breakpoint auto-resume timeout in seconds (5-3600)")
                .str("pause_id", "Paused item ID from list_paused (for resume/modify/abort)")
                .integer("status_code", "Modified HTTP response status code (for modify)")
                .obj("headers", "Modified headers map {name: value} (for modify)")
                .str("body", "Modified UTF-8 body string (for modify)")
                .bool("save", "Persist changes via saveConfig() (default false)")
                .required("action")
                .build();
    }

    @Override
    @SuppressWarnings("unchecked")
    public Object execute(JsonObject args) throws Exception {
        String action = ControlSupport.requireString(args, "action").toLowerCase();
        boolean save = JsonRpcModels.optBool(args, "save", false);

        Object tool = handles.getToolByClassName("com.charlesproxy.tools.breakpoints.BreakpointsTool");
        Object cfg = handles.getToolConfiguration(tool);
        List<Object> rules = handles.getToolRuleList(cfg);
        Class<?> locClass = handles.requireCharlesClass("com.xk72.common.net.Location");
        AiBreakpointQueue queue = AiBreakpointQueue.getInstance();

        switch (action) {
            case "list":
                return ControlSupport.ok("Breakpoints configuration", serializeBreakpoints(tool, rules, locClass, queue));

            case "set_enabled": {
                Boolean en = ControlSupport.optBooleanObj(args, "enabled");
                if (en == null) return ControlSupport.error("Missing required boolean parameter: enabled");
                handles.setToolActive(tool, en);
                if (save) handles.saveConfig();
                return ControlSupport.ok("Charles native Breakpoints " + (en ? "enabled" : "disabled"),
                        serializeBreakpoints(tool, rules, locClass, queue));
            }

            case "set_ai_intercept": {
                Boolean en = ControlSupport.optBooleanObj(args, "enabled");
                if (en == null) return ControlSupport.error("Missing required boolean parameter: enabled");
                Integer timeout = ControlSupport.optIntObj(args, "timeout_seconds");
                if (timeout != null) {
                    queue.setDefaultTimeoutSeconds(timeout);
                }
                if (en) {
                    ensureAiListenerRegistered();
                    if (handles.isToolActive(tool)) {
                        handles.setToolActive(tool, false);
                    }
                }
                queue.setInterceptEnabled(en);
                return ControlSupport.ok("Headless AI breakpoint intercept " + (en ? "enabled" : "disabled"),
                        serializeBreakpoints(tool, rules, locClass, queue));
            }

            case "add": {
                JsonObject locObj = JsonRpcModels.optObject(args, "location");
                Object loc = locObj != null
                        ? handles.newLocationFromJson(locObj)
                        : handles.newLocation(null, JsonRpcModels.optString(args, "host", "*"), null, null, null);
                String method = JsonRpcModels.optString(args, "method", null);
                boolean req = JsonRpcModels.optBool(args, "request", true);
                boolean resp = JsonRpcModels.optBool(args, "response", false);
                boolean enabled = JsonRpcModels.optBool(args, "enabled", true);

                Class<?> bpClass = handles.getToolRuleElementClass(cfg);
                Object bp = ReflectUtil.newInstance(bpClass);
                ReflectUtil.setFieldByTypeIndex(bp, locClass, 0, loc);
                if (method != null) ReflectUtil.setFieldByTypeIndex(bp, String.class, 0, method.toUpperCase());
                ReflectUtil.setFieldByTypeIndex(bp, boolean.class, 0, req);
                ReflectUtil.setFieldByTypeIndex(bp, boolean.class, 1, resp);
                ReflectUtil.setFieldByTypeIndex(bp, boolean.class, 2, enabled);

                rules.add(bp);
                handles.updateTool(tool);
                if (save) handles.saveConfig();
                return ControlSupport.ok("Added Breakpoint rule", serializeBreakpoints(tool, rules, locClass, queue));
            }

            case "remove": {
                Integer idx = ControlSupport.optIntObj(args, "index");
                if (idx == null || idx < 0 || idx >= rules.size()) {
                    return ControlSupport.error("Invalid or missing index (size=" + rules.size() + ")");
                }
                rules.remove((int) idx);
                handles.updateTool(tool);
                if (save) handles.saveConfig();
                return ControlSupport.ok("Removed Breakpoint rule #" + idx, serializeBreakpoints(tool, rules, locClass, queue));
            }

            case "clear": {
                int count = rules.size();
                rules.clear();
                handles.updateTool(tool);
                if (save) handles.saveConfig();
                return ControlSupport.ok("Cleared " + count + " Breakpoint rules", serializeBreakpoints(tool, rules, locClass, queue));
            }

            case "list_paused": {
                JsonObject data = new JsonObject();
                data.addProperty("aiInterceptEnabled", queue.isInterceptEnabled());
                data.addProperty("timeoutSeconds", queue.getDefaultTimeoutSeconds());
                data.add("paused", queue.listPaused());
                return ControlSupport.ok("Paused AI breakpoint items", data);
            }

            case "resume": {
                String id = ControlSupport.requireString(args, "pause_id");
                boolean ok = queue.complete(id, AiBreakpointQueue.Decision.resume());
                return ok ? ControlSupport.ok("Resumed " + id)
                        : ControlSupport.error("Paused item not found or already completed: " + id);
            }

            case "abort": {
                String id = ControlSupport.requireString(args, "pause_id");
                boolean ok = queue.complete(id, AiBreakpointQueue.Decision.abort());
                return ok ? ControlSupport.ok("Aborted " + id)
                        : ControlSupport.error("Paused item not found or already completed: " + id);
            }

            case "modify": {
                String id = ControlSupport.requireString(args, "pause_id");
                String method = JsonRpcModels.optString(args, "method", null);
                Integer statusCode = ControlSupport.optIntObj(args, "status_code");
                String body = JsonRpcModels.optString(args, "body", null);
                Map<String, String> headers = null;
                JsonObject hObj = JsonRpcModels.optObject(args, "headers");
                if (hObj != null) {
                    headers = new LinkedHashMap<>();
                    for (Map.Entry<String, JsonElement> e : hObj.entrySet()) {
                        if (!e.getValue().isJsonNull()) {
                            headers.put(e.getKey(), e.getValue().getAsString());
                        }
                    }
                }
                AiBreakpointQueue.Decision decision = new AiBreakpointQueue.Decision(
                        AiBreakpointQueue.DecisionType.MODIFY, method, null, statusCode, headers, body);
                boolean ok = queue.complete(id, decision);
                return ok ? ControlSupport.ok("Modified and resumed " + id)
                        : ControlSupport.error("Paused item not found or already completed: " + id);
            }

            case "resume_all": {
                int count = queue.resumeAll();
                return ControlSupport.ok("Resumed " + count + " paused items");
            }

            case "abort_all": {
                int count = queue.abortAll();
                return ControlSupport.ok("Aborted " + count + " paused items");
            }

            default:
                return ControlSupport.error("Unknown action: " + action);
        }
    }

    private void ensureAiListenerRegistered() {
        if (!listenerRegistered.compareAndSet(false, true)) {
            return;
        }
        try {
            Class<?> orderedListenerClass = handles.requireCharlesClass("com.xk72.proxy.OrderedProxyListener");
            InvocationHandler handler = new AiBreakpointListenerHandler();
            Object proxy = Proxy.newProxyInstance(
                    handles.getCharlesLoader(),
                    new Class<?>[]{orderedListenerClass},
                    handler
            );
            this.listenerProxy = proxy;
            handles.addProxyListener(proxy);
        } catch (Throwable t) {
            listenerRegistered.set(false);
            throw new RuntimeException("Failed to register AI breakpoint listener: " + t.getMessage(), t);
        }
    }

    private final class AiBreakpointListenerHandler implements InvocationHandler {
        @Override
        public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
            String name = method.getName();
            if ("getOrder".equals(name)) {
                return Integer.MAX_VALUE - 2;
            }
            if ("equals".equals(name)) {
                return proxy == (args != null && args.length > 0 ? args[0] : null);
            }
            if ("hashCode".equals(name)) {
                return System.identityHashCode(proxy);
            }
            if ("toString".equals(name)) {
                return "CharlesMcpAiBreakpointListener";
            }

            AiBreakpointQueue queue = AiBreakpointQueue.getInstance();
            if (!queue.isInterceptEnabled() || args == null || args.length == 0 || args[0] == null) {
                return null;
            }

            Object event = args[0];
            if ("receivedRequestHeader".equals(name)) {
                if (matchesBreakpointRule(event, true)) {
                    ReflectUtil.invoke(event, "setAttribute", ATTR_MATCH_REQ, Boolean.TRUE);
                    ReflectUtil.invoke(event, "setBufferRequestBody");
                }
                if (matchesBreakpointRule(event, false)) {
                    ReflectUtil.invoke(event, "setAttribute", ATTR_MATCH_RESP, Boolean.TRUE);
                }
            } else if ("receivedRequest".equals(name)) {
                Object flag = ReflectUtil.invoke(event, "getAttribute", ATTR_MATCH_REQ);
                if (Boolean.TRUE.equals(flag)) {
                    handlePausedEvent(event, "request", queue);
                }
            } else if ("receivedResponseHeader".equals(name)) {
                Object flag = ReflectUtil.invoke(event, "getAttribute", ATTR_MATCH_RESP);
                if (Boolean.TRUE.equals(flag)) {
                    ReflectUtil.invoke(event, "setBufferResponseBody");
                    ReflectUtil.invoke(event, "setWantResponseBodyDecoded");
                }
            } else if ("receivedResponse".equals(name)) {
                Object flag = ReflectUtil.invoke(event, "getAttribute", ATTR_MATCH_RESP);
                if (Boolean.TRUE.equals(flag)) {
                    handlePausedEvent(event, "response", queue);
                }
            }
            return null;
        }
    }

    private boolean matchesBreakpointRule(Object event, boolean isRequest) {
        try {
            Object tool = handles.getToolByClassName("com.charlesproxy.tools.breakpoints.BreakpointsTool");
            Object cfg = handles.getToolConfiguration(tool);
            List<Object> rules = handles.getToolRuleList(cfg);
            if (rules == null || rules.isEmpty()) return false;
            Class<?> locClass = handles.requireCharlesClass("com.xk72.common.net.Location");

            String evHost = strOrEmpty(ReflectUtil.invoke(event, "getHost"));
            String evPort = strOrEmpty(ReflectUtil.invoke(event, "getPort"));
            String evPath = strOrEmpty(ReflectUtil.invoke(event, "getPath"));
            String evMethod = strOrEmpty(ReflectUtil.invoke(event, "getMethod"));

            for (Object bp : rules) {
                if (!Boolean.TRUE.equals(ReflectUtil.getFieldByTypeIndex(bp, boolean.class, 2))) continue;
                boolean want = Boolean.TRUE.equals(ReflectUtil.getFieldByTypeIndex(bp, boolean.class, isRequest ? 0 : 1));
                if (!want) continue;

                Object mObj = ReflectUtil.getFieldByTypeIndex(bp, String.class, 0);
                if (mObj != null && !String.valueOf(mObj).trim().isEmpty()) {
                    if (!String.valueOf(mObj).equalsIgnoreCase(evMethod)) continue;
                }

                Object loc = ReflectUtil.getFieldByTypeIndex(bp, locClass, 0);
                if (loc != null) {
                    String h = strOrEmpty(ReflectUtil.invoke(loc, "getHost"));
                    String p = strOrEmpty(ReflectUtil.invoke(loc, "getPort"));
                    String path = strOrEmpty(ReflectUtil.invoke(loc, "getPath"));
                    if (!wildcardMatch(h, evHost)) continue;
                    if (!wildcardMatch(p, evPort)) continue;
                    if (!wildcardMatch(path, evPath)) continue;
                }
                return true;
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private void handlePausedEvent(Object event, String phase, AiBreakpointQueue queue) throws Throwable {
        String method = strOrEmpty(ReflectUtil.invoke(event, "getMethod"));
        Object urlObj = ReflectUtil.invoke(event, "toURL");
        String url = urlObj != null ? String.valueOf(urlObj) : "";
        boolean isReq = "request".equals(phase);
        Object fields = ReflectUtil.invoke(event, isReq ? "getRequestHeader" : "getResponseHeader");
        int statusCode = 0;
        if (!isReq && fields != null && ReflectUtil.hasMethod(fields.getClass(), "getResponseStatus")) {
            Object sc = ReflectUtil.invoke(fields, "getResponseStatus");
            if (sc instanceof Number) statusCode = ((Number) sc).intValue();
        }
        Map<String, String> headers = extractHeaders(fields);

        byte[] buf = (byte[]) ReflectUtil.invoke(event, "getReceivingBuffer");
        int len = ((Number) ReflectUtil.invoke(event, "getReceivingBufferLength")).intValue();
        String preview = "";
        if (buf != null && len > 0) {
            int previewLen = Math.min(len, 4096);
            preview = new String(buf, 0, previewLen, StandardCharsets.UTF_8);
        }

        AiBreakpointQueue.Decision decision = queue.pauseAndAwait(phase, method, url, statusCode, headers, preview);
        if (decision == null || decision.type == AiBreakpointQueue.DecisionType.RESUME) {
            return;
        }
        if (decision.type == AiBreakpointQueue.DecisionType.ABORT) {
            Class<?> proxyEx = handles.loadCharlesClass("com.xk72.proxy.ProxyException");
            if (proxyEx != null) {
                throw (Throwable) ReflectUtil.newInstanceExact(proxyEx, new Class<?>[]{String.class}, "Aborted by AI breakpoint");
            }
            throw new RuntimeException("Aborted by AI breakpoint");
        }
        if (decision.type == AiBreakpointQueue.DecisionType.MODIFY) {
            if (fields != null && decision.headers != null) {
                for (Map.Entry<String, String> e : decision.headers.entrySet()) {
                    ReflectUtil.invokeExact(fields, "setField", new Class<?>[]{String.class, String.class}, e.getKey(), e.getValue());
                }
            }
            if (!isReq && fields != null && decision.statusCode != null
                    && ReflectUtil.hasMethod(fields.getClass(), "setResponseStatus", int.class, String.class)) {
                ReflectUtil.invokeExact(fields, "setResponseStatus", new Class<?>[]{int.class, String.class},
                        decision.statusCode, "Modified");
            }
            if (decision.body != null) {
                byte[] newBytes = decision.body.getBytes(StandardCharsets.UTF_8);
                ReflectUtil.invokeExact(event, "setReceivingBuffer", new Class<?>[]{byte[].class}, (Object) newBytes);
                ReflectUtil.invokeExact(event, "setReceivingBufferLength", new Class<?>[]{int.class}, newBytes.length);
                if (fields != null) {
                    ReflectUtil.invokeExact(fields, "setField", new Class<?>[]{String.class, String.class},
                            "Content-Length", String.valueOf(newBytes.length));
                }
            }
        }
    }

    private Map<String, String> extractHeaders(Object fields) {
        Map<String, String> map = new LinkedHashMap<>();
        if (fields == null) return map;
        try {
            int count = ((Number) ReflectUtil.invoke(fields, "getFieldCount")).intValue();
            for (int i = 0; i < count; i++) {
                String k = String.valueOf(ReflectUtil.invokeExact(fields, "getFieldName", new Class<?>[]{int.class}, i));
                String v = String.valueOf(ReflectUtil.invokeExact(fields, "getFieldValue", new Class<?>[]{int.class}, i));
                map.put(k, v);
            }
        } catch (Throwable ignored) {
        }
        return map;
    }

    private static boolean wildcardMatch(String pattern, String text) {
        if (pattern == null || pattern.isEmpty() || "*".equals(pattern)) return true;
        if (text == null) return false;
        String regex = "\\Q" + pattern.replace("*", "\\E.*\\Q").replace("?", "\\E.\\Q") + "\\E";
        return text.matches("(?i)" + regex);
    }

    private static String strOrEmpty(Object o) {
        return o == null ? "" : String.valueOf(o);
    }

    private JsonObject serializeBreakpoints(Object tool, List<Object> rules, Class<?> locClass, AiBreakpointQueue queue) {
        JsonObject data = new JsonObject();
        data.addProperty("nativeBreakpointsEnabled", handles.isToolActive(tool));
        data.addProperty("aiInterceptEnabled", queue.isInterceptEnabled());
        data.addProperty("aiPausedCount", queue.pausedCount());
        data.addProperty("aiTimeoutSeconds", queue.getDefaultTimeoutSeconds());
        JsonArray arr = new JsonArray();
        for (int i = 0; i < rules.size(); i++) {
            Object bp = rules.get(i);
            JsonObject item = new JsonObject();
            item.addProperty("index", i);
            item.addProperty("enabled", Boolean.TRUE.equals(ReflectUtil.getFieldByTypeIndex(bp, boolean.class, 2)));
            Object m = ReflectUtil.getFieldByTypeIndex(bp, String.class, 0);
            if (m != null) item.addProperty("method", String.valueOf(m));
            item.addProperty("request", Boolean.TRUE.equals(ReflectUtil.getFieldByTypeIndex(bp, boolean.class, 0)));
            item.addProperty("response", Boolean.TRUE.equals(ReflectUtil.getFieldByTypeIndex(bp, boolean.class, 1)));
            item.add("location", handles.locationToJson(ReflectUtil.getFieldByTypeIndex(bp, locClass, 0)));
            arr.add(item);
        }
        data.add("rules", arr);
        return data;
    }
}
