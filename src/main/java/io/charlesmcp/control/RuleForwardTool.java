package io.charlesmcp.control;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import io.charlesmcp.mcp.JsonRpcModels;
import io.charlesmcp.mcp.McpTool;
import io.charlesmcp.reflect.CharlesHandles;
import io.charlesmcp.reflect.ReflectUtil;

import java.util.List;

/**
 * rule_forward 工具：管理 Port Forwarding、Reverse Proxies、Mirror、Auto Save、Client Process 配置与规则（零硬编码混淆名）。
 */
public class RuleForwardTool implements McpTool {

    private final CharlesHandles handles;

    public RuleForwardTool(CharlesHandles handles) {
        this.handles = handles;
    }

    @Override
    public String name() {
        return "rule_forward";
    }

    @Override
    public String description() {
        return "Manage Port Forwarding (TCP/UDP), Reverse Proxies, Mirror, Auto Save, and Client Process tools.";
    }

    @Override
    public JsonObject inputSchema() {
        return JsonRpcModels.schema()
                .strEnum("tool", "Target tool",
                        "port_forwarding", "reverse_proxies", "mirror", "auto_save", "client_process")
                .strEnum("action", "Action to perform",
                        "list", "add", "remove", "clear", "set_enabled", "set_options")
                .bool("enabled", "Tool enabled state or rule enabled state (default true)")
                .integer("index", "0-based rule index for remove")
                .integer("source_port", "Local listening port (port_forwarding / reverse_proxies)")
                .integer("end_port", "Optional end port range (port_forwarding)")
                .str("source_address", "Optional local bind address (e.g. 127.0.0.1)")
                .str("dest_host", "Destination host (port_forwarding / reverse_proxies)")
                .integer("dest_port", "Destination port (port_forwarding / reverse_proxies)")
                .strEnum("protocol_type", "Protocol for port_forwarding: TCP or UDP", "TCP", "UDP")
                .bool("rewrite_redirects", "Rewrite redirects (reverse_proxies, default true)")
                .bool("preserve_host_header", "Preserve Host header (reverse_proxies, default false)")
                .str("save_path", "Save directory path (mirror / auto_save)")
                .integer("save_period", "Auto Save period in minutes (auto_save)")
                .str("exporter", "Auto Save exporter format, e.g. chls or chlsj (auto_save)")
                .bool("enable_on_startup", "Auto Save enable on startup")
                .bool("save_low_mem", "Auto Save on low memory")
                .bool("start_on_multiple", "Auto Save start on multiple of save period")
                .obj("location", "Location object for mirror / client_process")
                .bool("use_selected_locations", "Apply only to selected locations (mirror / client_process)")
                .bool("save", "Persist changes via saveConfig() (default false)")
                .required("tool", "action")
                .build();
    }

    @Override
    public Object execute(JsonObject args) throws Exception {
        String toolKind = ControlSupport.requireString(args, "tool").toLowerCase();
        String action = ControlSupport.requireString(args, "action").toLowerCase();
        boolean save = JsonRpcModels.optBool(args, "save", false);

        switch (toolKind) {
            case "port_forwarding":
                return executePortForwarding(action, args, save);
            case "reverse_proxies":
                return executeReverseProxies(action, args, save);
            case "mirror":
                return executeMirror(action, args, save);
            case "auto_save":
                return executeAutoSave(action, args, save);
            case "client_process":
                return executeClientProcess(action, args, save);
            default:
                return ControlSupport.error("Unknown tool: " + toolKind);
        }
    }

    private Object executePortForwarding(String action, JsonObject args, boolean save) {
        Object tool = handles.getToolByClassName("com.charlesproxy.tools.PortForwardingTool");
        Object cfg = handles.getToolConfiguration(tool);
        List<Object> list = handles.getToolRuleList(cfg);

        switch (action) {
            case "list":
                return ControlSupport.ok("Port Forwarding rules", serializePortForwarding(tool, list));

            case "set_enabled": {
                Boolean en = ControlSupport.optBooleanObj(args, "enabled");
                if (en == null) return ControlSupport.error("Missing required boolean parameter: enabled");
                handles.setToolActive(tool, en);
                if (save) handles.saveConfig();
                return ControlSupport.ok("Port Forwarding " + (en ? "enabled" : "disabled"), serializePortForwarding(tool, list));
            }

            case "add": {
                Integer srcPort = ControlSupport.optIntObj(args, "source_port");
                String destHost = ControlSupport.requireString(args, "dest_host");
                Integer destPort = ControlSupport.optIntObj(args, "dest_port");
                if (srcPort == null || destPort == null) {
                    return ControlSupport.error("Missing required source_port or dest_port");
                }
                Integer endPort = ControlSupport.optIntObj(args, "end_port");
                String srcAddr = JsonRpcModels.optString(args, "source_address", null);
                String protoType = JsonRpcModels.optString(args, "protocol_type", "TCP").toUpperCase();
                boolean enabled = JsonRpcModels.optBool(args, "enabled", true);

                Class<?> entryClass = handles.getToolRuleElementClass(cfg);
                Object entry = ReflectUtil.newInstance(entryClass);
                ReflectUtil.setFieldByTypeIndex(entry, Integer.class, 0, srcPort);
                if (endPort != null) ReflectUtil.setFieldByTypeIndex(entry, Integer.class, 1, endPort);
                ReflectUtil.setFieldByTypeIndex(entry, Integer.class, 2, destPort);
                ReflectUtil.setFieldByTypeIndex(entry, String.class, 0, destHost);
                if (srcAddr != null) ReflectUtil.setFieldByTypeIndex(entry, String.class, 1, srcAddr);
                ReflectUtil.setFieldByTypeIndex(entry, String.class, 2, protoType);
                ReflectUtil.setFieldByTypeIndex(entry, boolean.class, 0, enabled);

                list.add(entry);
                if (!handles.isToolActive(tool)) {
                    handles.setToolActive(tool, true);
                } else {
                    handles.updateTool(tool);
                }
                if (save) handles.saveConfig();
                return ControlSupport.ok("Added Port Forwarding rule :" + srcPort + " -> " + destHost + ":" + destPort,
                        serializePortForwarding(tool, list));
            }

            case "remove": {
                Integer idx = ControlSupport.optIntObj(args, "index");
                if (idx == null || idx < 0 || idx >= list.size()) {
                    return ControlSupport.error("Invalid or missing index (size=" + list.size() + ")");
                }
                list.remove((int) idx);
                handles.updateTool(tool);
                if (save) handles.saveConfig();
                return ControlSupport.ok("Removed Port Forwarding rule #" + idx, serializePortForwarding(tool, list));
            }

            case "clear": {
                int count = list.size();
                list.clear();
                handles.updateTool(tool);
                if (save) handles.saveConfig();
                return ControlSupport.ok("Cleared " + count + " Port Forwarding rules", serializePortForwarding(tool, list));
            }

            default:
                return ControlSupport.error("Unknown action: " + action);
        }
    }

    private Object executeReverseProxies(String action, JsonObject args, boolean save) {
        Object tool = handles.getToolByClassName("com.charlesproxy.tools.ReverseProxiesTool");
        Object cfg = handles.getToolConfiguration(tool);
        List<Object> list = handles.getToolRuleList(cfg);

        switch (action) {
            case "list":
                return ControlSupport.ok("Reverse Proxies rules", serializeReverseProxies(tool, list));

            case "set_enabled": {
                Boolean en = ControlSupport.optBooleanObj(args, "enabled");
                if (en == null) return ControlSupport.error("Missing required boolean parameter: enabled");
                handles.setToolActive(tool, en);
                if (save) handles.saveConfig();
                return ControlSupport.ok("Reverse Proxies " + (en ? "enabled" : "disabled"), serializeReverseProxies(tool, list));
            }

            case "add": {
                Integer srcPort = ControlSupport.optIntObj(args, "source_port");
                String destHost = ControlSupport.requireString(args, "dest_host");
                Integer destPort = ControlSupport.optIntObj(args, "dest_port");
                if (srcPort == null || destPort == null) {
                    return ControlSupport.error("Missing required source_port or dest_port");
                }
                String srcAddr = JsonRpcModels.optString(args, "source_address", null);
                boolean rewriteRedirects = JsonRpcModels.optBool(args, "rewrite_redirects", true);
                boolean preserveHost = JsonRpcModels.optBool(args, "preserve_host_header", false);
                boolean enabled = JsonRpcModels.optBool(args, "enabled", true);

                Class<?> entryClass = handles.getToolRuleElementClass(cfg);
                Object entry = ReflectUtil.newInstance(entryClass);
                ReflectUtil.setFieldByTypeIndex(entry, Integer.class, 0, srcPort);
                ReflectUtil.setFieldByTypeIndex(entry, Integer.class, 1, destPort);
                ReflectUtil.setFieldByTypeIndex(entry, String.class, 0, destHost);
                if (srcAddr != null) ReflectUtil.setFieldByTypeIndex(entry, String.class, 1, srcAddr);
                ReflectUtil.setFieldByTypeIndex(entry, boolean.class, 0, rewriteRedirects);
                ReflectUtil.setFieldByTypeIndex(entry, boolean.class, 1, preserveHost);
                ReflectUtil.setFieldByTypeIndex(entry, boolean.class, 2, enabled);

                list.add(entry);
                if (!handles.isToolActive(tool)) {
                    handles.setToolActive(tool, true);
                } else {
                    handles.updateTool(tool);
                }
                if (save) handles.saveConfig();
                return ControlSupport.ok("Added Reverse Proxy rule :" + srcPort + " -> " + destHost + ":" + destPort,
                        serializeReverseProxies(tool, list));
            }

            case "remove": {
                Integer idx = ControlSupport.optIntObj(args, "index");
                if (idx == null || idx < 0 || idx >= list.size()) {
                    return ControlSupport.error("Invalid or missing index (size=" + list.size() + ")");
                }
                list.remove((int) idx);
                handles.updateTool(tool);
                if (save) handles.saveConfig();
                return ControlSupport.ok("Removed Reverse Proxy rule #" + idx, serializeReverseProxies(tool, list));
            }

            case "clear": {
                int count = list.size();
                list.clear();
                handles.updateTool(tool);
                if (save) handles.saveConfig();
                return ControlSupport.ok("Cleared " + count + " Reverse Proxy rules", serializeReverseProxies(tool, list));
            }

            default:
                return ControlSupport.error("Unknown action: " + action);
        }
    }

    private Object executeMirror(String action, JsonObject args, boolean save) {
        Object tool = handles.getToolByClassName("com.charlesproxy.tools.MirrorTool");
        Object cfg = handles.getToolConfiguration(tool);
        Object wmbi = ReflectUtil.invoke(cfg, "getLocations");
        List<Object> list = handles.getWmbIList(wmbi);

        switch (action) {
            case "list":
                return ControlSupport.ok("Mirror configuration", serializeMirror(tool, cfg, wmbi));

            case "set_enabled": {
                Boolean en = ControlSupport.optBooleanObj(args, "enabled");
                if (en == null) return ControlSupport.error("Missing required boolean parameter: enabled");
                handles.setToolActive(tool, en);
                if (save) handles.saveConfig();
                return ControlSupport.ok("Mirror " + (en ? "enabled" : "disabled"), serializeMirror(tool, cfg, wmbi));
            }

            case "set_options": {
                String path = JsonRpcModels.optString(args, "save_path", null);
                if (path != null) ReflectUtil.setFieldByTypeIndex(cfg, String.class, 0, path);
                Boolean useSel = ControlSupport.optBooleanObj(args, "use_selected_locations");
                if (useSel != null) ReflectUtil.invokeExact(cfg, "setUseSelectedLocations", new Class<?>[]{boolean.class}, useSel);
                handles.updateTool(tool);
                if (save) handles.saveConfig();
                return ControlSupport.ok("Mirror options updated", serializeMirror(tool, cfg, wmbi));
            }

            case "add": {
                JsonObject locObj = JsonRpcModels.optObject(args, "location");
                if (locObj == null) return ControlSupport.error("Missing required parameter: location");
                boolean en = JsonRpcModels.optBool(args, "enabled", true);
                list.add(handles.newLocationEntry(handles.newLocationFromJson(locObj), en));
                handles.updateTool(tool);
                if (save) handles.saveConfig();
                return ControlSupport.ok("Added Mirror location", serializeMirror(tool, cfg, wmbi));
            }

            case "remove": {
                Integer idx = ControlSupport.optIntObj(args, "index");
                if (idx == null || idx < 0 || idx >= list.size()) {
                    return ControlSupport.error("Invalid or missing index (size=" + list.size() + ")");
                }
                list.remove((int) idx);
                handles.updateTool(tool);
                if (save) handles.saveConfig();
                return ControlSupport.ok("Removed Mirror location #" + idx, serializeMirror(tool, cfg, wmbi));
            }

            case "clear": {
                list.clear();
                handles.updateTool(tool);
                if (save) handles.saveConfig();
                return ControlSupport.ok("Cleared Mirror locations", serializeMirror(tool, cfg, wmbi));
            }

            default:
                return ControlSupport.error("Unknown action: " + action);
        }
    }

    private Object executeAutoSave(String action, JsonObject args, boolean save) {
        Object tool = handles.getToolByClassName("com.charlesproxy.tools.AutoSaveTool");
        Object cfg = handles.getToolConfiguration(tool);

        switch (action) {
            case "list":
                return ControlSupport.ok("Auto Save configuration", serializeAutoSave(tool, cfg));

            case "set_enabled": {
                Boolean en = ControlSupport.optBooleanObj(args, "enabled");
                if (en == null) return ControlSupport.error("Missing required boolean parameter: enabled");
                handles.setToolActive(tool, en);
                if (save) handles.saveConfig();
                return ControlSupport.ok("Auto Save " + (en ? "enabled" : "disabled"), serializeAutoSave(tool, cfg));
            }

            case "set_options": {
                Boolean onStartup = ControlSupport.optBooleanObj(args, "enable_on_startup");
                if (onStartup != null) ReflectUtil.setFieldByTypeIndex(cfg, boolean.class, 0, onStartup);
                Boolean lowMem = ControlSupport.optBooleanObj(args, "save_low_mem");
                if (lowMem != null) ReflectUtil.setFieldByTypeIndex(cfg, boolean.class, 1, lowMem);
                Boolean startMult = ControlSupport.optBooleanObj(args, "start_on_multiple");
                if (startMult != null) ReflectUtil.setFieldByTypeIndex(cfg, boolean.class, 2, startMult);
                String path = JsonRpcModels.optString(args, "save_path", null);
                if (path != null) ReflectUtil.setFieldByTypeIndex(cfg, String.class, 0, path);
                Integer period = ControlSupport.optIntObj(args, "save_period");
                if (period != null) ReflectUtil.setFieldByTypeIndex(cfg, int.class, 0, period);
                String exporter = JsonRpcModels.optString(args, "exporter", null);
                if (exporter != null) ReflectUtil.setFieldByTypeIndex(cfg, String.class, 1, exporter);
                handles.updateTool(tool);
                if (save) handles.saveConfig();
                return ControlSupport.ok("Auto Save options updated", serializeAutoSave(tool, cfg));
            }

            default:
                return ControlSupport.error("Unsupported action for auto_save: " + action + " (use list, set_enabled, set_options)");
        }
    }

    private Object executeClientProcess(String action, JsonObject args, boolean save) {
        Object tool = handles.getToolByClassName("com.charlesproxy.tools.ClientProcessTool");
        Object cfg = handles.getToolConfiguration(tool);
        Object wmbi = ReflectUtil.invoke(cfg, "getLocations");
        List<Object> list = handles.getWmbIList(wmbi);

        switch (action) {
            case "list":
                return ControlSupport.ok("Client Process configuration", serializeClientProcess(tool, cfg, wmbi));

            case "set_enabled": {
                Boolean en = ControlSupport.optBooleanObj(args, "enabled");
                if (en == null) return ControlSupport.error("Missing required boolean parameter: enabled");
                handles.setToolActive(tool, en);
                if (save) handles.saveConfig();
                return ControlSupport.ok("Client Process " + (en ? "enabled" : "disabled"), serializeClientProcess(tool, cfg, wmbi));
            }

            case "set_options": {
                Boolean useSel = ControlSupport.optBooleanObj(args, "use_selected_locations");
                if (useSel != null) ReflectUtil.invokeExact(cfg, "setUseSelectedLocations", new Class<?>[]{boolean.class}, useSel);
                handles.updateTool(tool);
                if (save) handles.saveConfig();
                return ControlSupport.ok("Client Process options updated", serializeClientProcess(tool, cfg, wmbi));
            }

            case "add": {
                JsonObject locObj = JsonRpcModels.optObject(args, "location");
                if (locObj == null) return ControlSupport.error("Missing required parameter: location");
                boolean en = JsonRpcModels.optBool(args, "enabled", true);
                list.add(handles.newLocationEntry(handles.newLocationFromJson(locObj), en));
                handles.updateTool(tool);
                if (save) handles.saveConfig();
                return ControlSupport.ok("Added Client Process location", serializeClientProcess(tool, cfg, wmbi));
            }

            case "remove": {
                Integer idx = ControlSupport.optIntObj(args, "index");
                if (idx == null || idx < 0 || idx >= list.size()) {
                    return ControlSupport.error("Invalid or missing index (size=" + list.size() + ")");
                }
                list.remove((int) idx);
                handles.updateTool(tool);
                if (save) handles.saveConfig();
                return ControlSupport.ok("Removed Client Process location #" + idx, serializeClientProcess(tool, cfg, wmbi));
            }

            case "clear": {
                list.clear();
                handles.updateTool(tool);
                if (save) handles.saveConfig();
                return ControlSupport.ok("Cleared Client Process locations", serializeClientProcess(tool, cfg, wmbi));
            }

            default:
                return ControlSupport.error("Unknown action: " + action);
        }
    }

    private JsonObject serializePortForwarding(Object tool, List<Object> list) {
        JsonObject data = new JsonObject();
        data.addProperty("tool", "port_forwarding");
        data.addProperty("enabled", handles.isToolActive(tool));
        JsonArray arr = new JsonArray();
        for (int i = 0; i < list.size(); i++) {
            Object e = list.get(i);
            JsonObject item = new JsonObject();
            item.addProperty("index", i);
            item.addProperty("enabled", Boolean.TRUE.equals(ReflectUtil.getFieldByTypeIndex(e, boolean.class, 0)));
            putNumber(item, "sourcePort", ReflectUtil.getFieldByTypeIndex(e, Integer.class, 0));
            putNumber(item, "endPort", ReflectUtil.getFieldByTypeIndex(e, Integer.class, 1));
            putNumber(item, "destPort", ReflectUtil.getFieldByTypeIndex(e, Integer.class, 2));
            putStr(item, "destHost", ReflectUtil.getFieldByTypeIndex(e, String.class, 0));
            putStr(item, "sourceAddress", ReflectUtil.getFieldByTypeIndex(e, String.class, 1));
            putStr(item, "type", ReflectUtil.getFieldByTypeIndex(e, String.class, 2));
            arr.add(item);
        }
        data.add("rules", arr);
        return data;
    }

    private JsonObject serializeReverseProxies(Object tool, List<Object> list) {
        JsonObject data = new JsonObject();
        data.addProperty("tool", "reverse_proxies");
        data.addProperty("enabled", handles.isToolActive(tool));
        JsonArray arr = new JsonArray();
        for (int i = 0; i < list.size(); i++) {
            Object e = list.get(i);
            JsonObject item = new JsonObject();
            item.addProperty("index", i);
            item.addProperty("enabled", Boolean.TRUE.equals(ReflectUtil.getFieldByTypeIndex(e, boolean.class, 2)));
            putNumber(item, "sourcePort", ReflectUtil.getFieldByTypeIndex(e, Integer.class, 0));
            putNumber(item, "destPort", ReflectUtil.getFieldByTypeIndex(e, Integer.class, 1));
            putStr(item, "destHost", ReflectUtil.getFieldByTypeIndex(e, String.class, 0));
            putStr(item, "sourceAddress", ReflectUtil.getFieldByTypeIndex(e, String.class, 1));
            item.addProperty("rewriteRedirects", Boolean.TRUE.equals(ReflectUtil.getFieldByTypeIndex(e, boolean.class, 0)));
            item.addProperty("preserveHostHeader", Boolean.TRUE.equals(ReflectUtil.getFieldByTypeIndex(e, boolean.class, 1)));
            arr.add(item);
        }
        data.add("rules", arr);
        return data;
    }

    private JsonObject serializeMirror(Object tool, Object cfg, Object wmbi) {
        JsonObject data = new JsonObject();
        data.addProperty("tool", "mirror");
        data.addProperty("enabled", handles.isToolActive(tool));
        putStr(data, "savePath", ReflectUtil.getFieldByTypeIndex(cfg, String.class, 0));
        data.addProperty("useSelectedLocations", Boolean.TRUE.equals(ReflectUtil.invoke(cfg, "isUseSelectedLocations")));
        data.add("locations", handles.wmbiToJsonArray(wmbi));
        return data;
    }

    private JsonObject serializeAutoSave(Object tool, Object cfg) {
        JsonObject data = new JsonObject();
        data.addProperty("tool", "auto_save");
        data.addProperty("enabled", handles.isToolActive(tool));
        data.addProperty("enableOnStartup", Boolean.TRUE.equals(ReflectUtil.getFieldByTypeIndex(cfg, boolean.class, 0)));
        data.addProperty("saveLowMem", Boolean.TRUE.equals(ReflectUtil.getFieldByTypeIndex(cfg, boolean.class, 1)));
        data.addProperty("startOnMultiple", Boolean.TRUE.equals(ReflectUtil.getFieldByTypeIndex(cfg, boolean.class, 2)));
        putStr(data, "savePath", ReflectUtil.getFieldByTypeIndex(cfg, String.class, 0));
        putNumber(data, "savePeriod", ReflectUtil.getFieldByTypeIndex(cfg, int.class, 0));
        putStr(data, "exporter", ReflectUtil.getFieldByTypeIndex(cfg, String.class, 1));
        return data;
    }

    private JsonObject serializeClientProcess(Object tool, Object cfg, Object wmbi) {
        JsonObject data = new JsonObject();
        data.addProperty("tool", "client_process");
        data.addProperty("enabled", handles.isToolActive(tool));
        data.addProperty("useSelectedLocations", Boolean.TRUE.equals(ReflectUtil.invoke(cfg, "isUseSelectedLocations")));
        data.add("locations", handles.wmbiToJsonArray(wmbi));
        return data;
    }

    private static void putStr(JsonObject obj, String key, Object val) {
        if (val != null) obj.addProperty(key, String.valueOf(val));
    }

    private static void putNumber(JsonObject obj, String key, Object val) {
        if (val instanceof Number) obj.addProperty(key, (Number) val);
    }
}
