package io.charlesmcp.control;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import io.charlesmcp.mcp.JsonRpcModels;
import io.charlesmcp.mcp.McpTool;
import io.charlesmcp.reflect.CharlesHandles;
import io.charlesmcp.reflect.ReflectUtil;

import java.util.List;

/**
 * rule_filter 工具：统一管理 Block List、Allow List、No Caching、Block Cookies、DNS Spoofing 规则与开关（零硬编码混淆名）。
 */
public class RuleFilterTool implements McpTool {

    private final CharlesHandles handles;

    public RuleFilterTool(CharlesHandles handles) {
        this.handles = handles;
    }

    @Override
    public String name() {
        return "rule_filter";
    }

    @Override
    public String description() {
        return "Manage filtering rules: block_list (Blacklist), allow_list (Whitelist), no_caching, block_cookies, and dns_spoofing.";
    }

    @Override
    public JsonObject inputSchema() {
        return JsonRpcModels.schema()
                .strEnum("tool", "Target filter tool",
                        "block_list", "allow_list", "no_caching", "block_cookies", "dns_spoofing")
                .strEnum("action", "Action to perform",
                        "list", "add", "remove", "clear", "set_enabled", "set_options")
                .bool("enabled", "Tool enabled state or rule enabled state (default true)")
                .integer("index", "0-based rule index for remove")
                .obj("location", "Location object {protocol, host, port, path, query} for block_list/allow_list/no_caching/block_cookies")
                .str("host", "Shorthand host string if location object not provided (or domain name for dns_spoofing)")
                .str("address", "Target IP address for dns_spoofing (e.g. 127.0.0.1)")
                .strEnum("block_action", "Action for block_list/allow_list: drop (0) or 403 (1)", "drop", "403")
                .bool("use_selected_locations", "Apply only to selected locations")
                .bool("save", "Persist changes via saveConfig() (default false)")
                .required("tool", "action")
                .build();
    }

    @Override
    public Object execute(JsonObject args) throws Exception {
        String toolKind = ControlSupport.requireString(args, "tool").toLowerCase();
        String action = ControlSupport.requireString(args, "action").toLowerCase();
        boolean save = JsonRpcModels.optBool(args, "save", false);

        if ("dns_spoofing".equals(toolKind)) {
            return executeDnsSpoofing(action, args, save);
        }

        String className;
        boolean hasBlockAction = false;
        switch (toolKind) {
            case "block_list":
                className = "com.charlesproxy.tools.BlacklistTool";
                hasBlockAction = true;
                break;
            case "allow_list":
                className = "com.charlesproxy.tools.WhitelistTool";
                hasBlockAction = true;
                break;
            case "no_caching":
                className = "com.charlesproxy.tools.NoCachingTool";
                break;
            case "block_cookies":
                className = "com.charlesproxy.tools.BlockCookiesTool";
                break;
            default:
                return ControlSupport.error("Unknown filter tool: " + toolKind);
        }

        Object tool = handles.getToolByClassName(className);
        Object cfg = handles.getToolConfiguration(tool);
        Object wmbi = ReflectUtil.invoke(cfg, "getLocations");
        List<Object> list = handles.getWmbIList(wmbi);

        switch (action) {
            case "list":
                return ControlSupport.ok(toolKind + " rules", serializeSelectedHostsTool(toolKind, tool, cfg, wmbi, hasBlockAction));

            case "set_enabled": {
                Boolean en = ControlSupport.optBooleanObj(args, "enabled");
                if (en == null) return ControlSupport.error("Missing required boolean parameter: enabled");
                handles.setToolActive(tool, en);
                if (save) handles.saveConfig();
                return ControlSupport.ok(toolKind + " " + (en ? "enabled" : "disabled"),
                        serializeSelectedHostsTool(toolKind, tool, cfg, wmbi, hasBlockAction));
            }

            case "set_options": {
                Boolean useSel = ControlSupport.optBooleanObj(args, "use_selected_locations");
                if (useSel != null) {
                    ReflectUtil.invokeExact(cfg, "setUseSelectedLocations", new Class<?>[]{boolean.class}, useSel);
                }
                if (hasBlockAction) {
                    String ba = JsonRpcModels.optString(args, "block_action", null);
                    if (ba != null) {
                        int code = "403".equals(ba) ? 1 : 0;
                        setBlockActionCode(cfg, code);
                    }
                }
                handles.updateTool(tool);
                if (save) handles.saveConfig();
                return ControlSupport.ok(toolKind + " options updated",
                        serializeSelectedHostsTool(toolKind, tool, cfg, wmbi, hasBlockAction));
            }

            case "add": {
                JsonObject locObj = JsonRpcModels.optObject(args, "location");
                Object loc = locObj != null
                        ? handles.newLocationFromJson(locObj)
                        : handles.newLocation(null, ControlSupport.requireString(args, "host"), null, null, null);
                boolean enabled = JsonRpcModels.optBool(args, "enabled", true);
                list.add(handles.newLocationEntry(loc, enabled));
                if (!handles.isToolActive(tool)) {
                    handles.setToolActive(tool, true);
                } else {
                    handles.updateTool(tool);
                }
                if (save) handles.saveConfig();
                return ControlSupport.ok("Added rule to " + toolKind,
                        serializeSelectedHostsTool(toolKind, tool, cfg, wmbi, hasBlockAction));
            }

            case "remove": {
                Integer idx = ControlSupport.optIntObj(args, "index");
                if (idx == null || idx < 0 || idx >= list.size()) {
                    return ControlSupport.error("Invalid or missing index (size=" + list.size() + ")");
                }
                list.remove((int) idx);
                handles.updateTool(tool);
                if (save) handles.saveConfig();
                return ControlSupport.ok("Removed rule #" + idx + " from " + toolKind,
                        serializeSelectedHostsTool(toolKind, tool, cfg, wmbi, hasBlockAction));
            }

            case "clear": {
                int count = list.size();
                list.clear();
                handles.updateTool(tool);
                if (save) handles.saveConfig();
                return ControlSupport.ok("Cleared " + count + " rules from " + toolKind,
                        serializeSelectedHostsTool(toolKind, tool, cfg, wmbi, hasBlockAction));
            }

            default:
                return ControlSupport.error("Unknown action: " + action);
        }
    }

    private Object executeDnsSpoofing(String action, JsonObject args, boolean save) {
        Object tool = handles.getToolByClassName("com.charlesproxy.tools.DNSSpoofingTool");
        Object cfg = handles.getToolConfiguration(tool);
        List<Object> spoofs = handles.getToolRuleList(cfg);

        switch (action) {
            case "list":
                return ControlSupport.ok("DNS Spoofing rules", serializeDnsSpoofing(tool, spoofs));

            case "set_enabled": {
                Boolean en = ControlSupport.optBooleanObj(args, "enabled");
                if (en == null) return ControlSupport.error("Missing required boolean parameter: enabled");
                handles.setToolActive(tool, en);
                if (save) handles.saveConfig();
                return ControlSupport.ok("DNS Spoofing " + (en ? "enabled" : "disabled"), serializeDnsSpoofing(tool, spoofs));
            }

            case "add": {
                String host = ControlSupport.requireString(args, "host");
                String address = ControlSupport.requireString(args, "address");
                boolean enabled = JsonRpcModels.optBool(args, "enabled", true);
                Class<?> spoofClass = handles.getToolRuleElementClass(cfg);
                Object spoof = ReflectUtil.newInstance(spoofClass);
                ReflectUtil.setFieldByTypeIndex(spoof, String.class, 0, host);
                ReflectUtil.setFieldByTypeIndex(spoof, String.class, 1, address);
                ReflectUtil.setFieldByTypeIndex(spoof, boolean.class, 0, enabled);
                spoofs.add(spoof);
                if (!handles.isToolActive(tool)) {
                    handles.setToolActive(tool, true);
                } else {
                    handles.updateTool(tool);
                }
                if (save) handles.saveConfig();
                return ControlSupport.ok("Added DNS Spoofing rule " + host + " -> " + address, serializeDnsSpoofing(tool, spoofs));
            }

            case "remove": {
                Integer idx = ControlSupport.optIntObj(args, "index");
                if (idx == null || idx < 0 || idx >= spoofs.size()) {
                    return ControlSupport.error("Invalid or missing index (size=" + spoofs.size() + ")");
                }
                spoofs.remove((int) idx);
                handles.updateTool(tool);
                if (save) handles.saveConfig();
                return ControlSupport.ok("Removed DNS Spoofing rule #" + idx, serializeDnsSpoofing(tool, spoofs));
            }

            case "clear": {
                int count = spoofs.size();
                spoofs.clear();
                handles.updateTool(tool);
                if (save) handles.saveConfig();
                return ControlSupport.ok("Cleared " + count + " DNS Spoofing rules", serializeDnsSpoofing(tool, spoofs));
            }

            default:
                return ControlSupport.error("Unknown action: " + action);
        }
    }

    private int getBlockActionCode(Object cfg) {
        Class<?> cur = cfg.getClass();
        while (cur != null && cur != Object.class) {
            java.lang.reflect.Field f = ReflectUtil.findInstanceFieldByTypeIndex(cur, int.class, 0);
            if (f != null) {
                try {
                    return ((Number) f.get(cfg)).intValue();
                } catch (IllegalAccessException ignored) {
                }
            }
            cur = cur.getSuperclass();
        }
        return 0;
    }

    private void setBlockActionCode(Object cfg, int code) {
        Class<?> cur = cfg.getClass();
        while (cur != null && cur != Object.class) {
            java.lang.reflect.Field f = ReflectUtil.findInstanceFieldByTypeIndex(cur, int.class, 0);
            if (f != null) {
                try {
                    f.set(cfg, code);
                    return;
                } catch (IllegalAccessException ignored) {
                }
            }
            cur = cur.getSuperclass();
        }
    }

    private JsonObject serializeSelectedHostsTool(String toolKind, Object tool, Object cfg, Object wmbi, boolean hasBlockAction) {
        JsonObject data = new JsonObject();
        data.addProperty("tool", toolKind);
        data.addProperty("enabled", handles.isToolActive(tool));
        data.addProperty("useSelectedLocations", Boolean.TRUE.equals(ReflectUtil.invoke(cfg, "isUseSelectedLocations")));
        if (hasBlockAction) {
            int code = getBlockActionCode(cfg);
            data.addProperty("blockAction", code == 1 ? "403" : "drop");
        }
        data.add("locations", handles.wmbiToJsonArray(wmbi));
        return data;
    }

    private JsonObject serializeDnsSpoofing(Object tool, List<Object> spoofs) {
        JsonObject data = new JsonObject();
        data.addProperty("tool", "dns_spoofing");
        data.addProperty("enabled", handles.isToolActive(tool));
        JsonArray arr = new JsonArray();
        for (int i = 0; i < spoofs.size(); i++) {
            Object s = spoofs.get(i);
            JsonObject item = new JsonObject();
            item.addProperty("index", i);
            item.addProperty("enabled", Boolean.TRUE.equals(ReflectUtil.getFieldByTypeIndex(s, boolean.class, 0)));
            Object name = ReflectUtil.getFieldByTypeIndex(s, String.class, 0);
            Object addr = ReflectUtil.getFieldByTypeIndex(s, String.class, 1);
            if (name != null) item.addProperty("host", String.valueOf(name));
            if (addr != null) item.addProperty("address", String.valueOf(addr));
            arr.add(item);
        }
        data.add("rules", arr);
        return data;
    }
}
