package io.charlesmcp.control;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import io.charlesmcp.mcp.JsonRpcModels;
import io.charlesmcp.mcp.McpTool;
import io.charlesmcp.reflect.CharlesHandles;
import io.charlesmcp.reflect.ReflectUtil;

import java.util.List;

/**
 * rule_map 工具：Map Local 与 Map Remote 规则的增删改查、开关与热生效（零硬编码混淆名）。
 */
public class RuleMapTool implements McpTool {

    private final CharlesHandles handles;

    public RuleMapTool(CharlesHandles handles) {
        this.handles = handles;
    }

    @Override
    public String name() {
        return "rule_map";
    }

    @Override
    public String description() {
        return "Manage Map Local and Map Remote rules: list, add, update, remove, clear, and toggle tool enabled state.";
    }

    @Override
    public JsonObject inputSchema() {
        return JsonRpcModels.schema()
                .strEnum("type", "Mapping type: local (Map Local) or remote (Map Remote)", "local", "remote")
                .strEnum("action", "Action to perform", "list", "add", "update", "remove", "clear", "set_enabled")
                .bool("enabled", "Tool enabled state (for set_enabled) or rule enabled state (for add/update, default true)")
                .integer("index", "0-based rule index for update/remove")
                .obj("source", "Source Location object: {protocol, host, port, path, query}")
                .str("dest_path", "Local destination file/directory path (for type=local)")
                .obj("dest", "Destination Location object: {protocol, host, port, path, query} (for type=remote)")
                .bool("case_sensitive", "Case sensitive matching for Map Local (default false)")
                .bool("preserve_host_header", "Preserve Host header for Map Remote (default false)")
                .bool("preserve_base_path", "Preserve base path for Map Remote (default false)")
                .bool("save", "Persist changes via saveConfig() (default false)")
                .required("type", "action")
                .build();
    }

    @Override
    public Object execute(JsonObject args) throws Exception {
        String type = ControlSupport.requireString(args, "type").toLowerCase();
        String action = ControlSupport.requireString(args, "action").toLowerCase();
        boolean save = JsonRpcModels.optBool(args, "save", false);

        if ("local".equals(type)) {
            return executeMapLocal(action, args, save);
        } else if ("remote".equals(type)) {
            return executeMapRemote(action, args, save);
        } else {
            return ControlSupport.error("Unknown mapping type: " + type + " (expected local or remote)");
        }
    }

    private Object executeMapLocal(String action, JsonObject args, boolean save) {
        Object tool = handles.getToolByClassName("com.charlesproxy.tools.MapLocalTool");
        Object cfg = handles.getToolConfiguration(tool);
        List<Object> mappings = handles.getToolRuleList(cfg);
        Class<?> locClass = handles.requireCharlesClass("com.xk72.common.net.Location");

        switch (action) {
            case "list":
                return ControlSupport.ok("Map Local rules", serializeMapLocal(tool, mappings, locClass));

            case "set_enabled": {
                Boolean en = ControlSupport.optBooleanObj(args, "enabled");
                if (en == null) return ControlSupport.error("Missing required boolean parameter: enabled");
                handles.setToolActive(tool, en);
                if (save) handles.saveConfig();
                return ControlSupport.ok("Map Local " + (en ? "enabled" : "disabled"), serializeMapLocal(tool, mappings, locClass));
            }

            case "add": {
                JsonObject src = JsonRpcModels.optObject(args, "source");
                String destPath = ControlSupport.requireString(args, "dest_path");
                boolean enabled = JsonRpcModels.optBool(args, "enabled", true);
                boolean caseSensitive = JsonRpcModels.optBool(args, "case_sensitive", false);

                Class<?> entryClass = handles.getToolRuleElementClass(cfg);
                Object entry = ReflectUtil.newInstance(entryClass);
                ReflectUtil.setFieldByTypeIndex(entry, locClass, 0, handles.newLocationFromJson(src));
                ReflectUtil.setFieldByTypeIndex(entry, String.class, 0, destPath);
                ReflectUtil.setFieldByTypeIndex(entry, boolean.class, 0, enabled);
                ReflectUtil.setFieldByTypeIndex(entry, boolean.class, 1, caseSensitive);

                mappings.add(entry);
                if (!handles.isToolActive(tool)) {
                    handles.setToolActive(tool, true);
                } else {
                    handles.updateTool(tool);
                }
                if (save) handles.saveConfig();
                return ControlSupport.ok("Added Map Local rule", serializeMapLocal(tool, mappings, locClass));
            }

            case "update": {
                Integer idx = ControlSupport.optIntObj(args, "index");
                if (idx == null || idx < 0 || idx >= mappings.size()) {
                    return ControlSupport.error("Invalid or missing index (size=" + mappings.size() + ")");
                }
                Object entry = mappings.get(idx);
                JsonObject src = JsonRpcModels.optObject(args, "source");
                if (src != null) ReflectUtil.setFieldByTypeIndex(entry, locClass, 0, handles.newLocationFromJson(src));
                String destPath = JsonRpcModels.optString(args, "dest_path", null);
                if (destPath != null) ReflectUtil.setFieldByTypeIndex(entry, String.class, 0, destPath);
                Boolean enabled = ControlSupport.optBooleanObj(args, "enabled");
                if (enabled != null) ReflectUtil.setFieldByTypeIndex(entry, boolean.class, 0, enabled);
                Boolean cs = ControlSupport.optBooleanObj(args, "case_sensitive");
                if (cs != null) ReflectUtil.setFieldByTypeIndex(entry, boolean.class, 1, cs);
                handles.updateTool(tool);
                if (save) handles.saveConfig();
                return ControlSupport.ok("Updated Map Local rule #" + idx, serializeMapLocal(tool, mappings, locClass));
            }

            case "remove": {
                Integer idx = ControlSupport.optIntObj(args, "index");
                if (idx == null || idx < 0 || idx >= mappings.size()) {
                    return ControlSupport.error("Invalid or missing index (size=" + mappings.size() + ")");
                }
                mappings.remove((int) idx);
                handles.updateTool(tool);
                if (save) handles.saveConfig();
                return ControlSupport.ok("Removed Map Local rule #" + idx, serializeMapLocal(tool, mappings, locClass));
            }

            case "clear": {
                int count = mappings.size();
                mappings.clear();
                handles.updateTool(tool);
                if (save) handles.saveConfig();
                return ControlSupport.ok("Cleared " + count + " Map Local rules", serializeMapLocal(tool, mappings, locClass));
            }

            default:
                return ControlSupport.error("Unknown action: " + action);
        }
    }

    private Object executeMapRemote(String action, JsonObject args, boolean save) {
        Object tool = handles.getToolByClassName("com.charlesproxy.tools.MapTool");
        Object cfg = handles.getToolConfiguration(tool);
        List<Object> mappings = handles.getToolRuleList(cfg);
        Class<?> locClass = handles.requireCharlesClass("com.xk72.common.net.Location");

        switch (action) {
            case "list":
                return ControlSupport.ok("Map Remote rules", serializeMapRemote(tool, mappings, locClass));

            case "set_enabled": {
                Boolean en = ControlSupport.optBooleanObj(args, "enabled");
                if (en == null) return ControlSupport.error("Missing required boolean parameter: enabled");
                handles.setToolActive(tool, en);
                if (save) handles.saveConfig();
                return ControlSupport.ok("Map Remote " + (en ? "enabled" : "disabled"), serializeMapRemote(tool, mappings, locClass));
            }

            case "add": {
                JsonObject src = JsonRpcModels.optObject(args, "source");
                JsonObject dst = JsonRpcModels.optObject(args, "dest");
                if (dst == null) return ControlSupport.error("Missing required parameter: dest");
                boolean enabled = JsonRpcModels.optBool(args, "enabled", true);
                boolean preserveHost = JsonRpcModels.optBool(args, "preserve_host_header", false);
                boolean preserveBase = JsonRpcModels.optBool(args, "preserve_base_path", false);

                Class<?> entryClass = handles.getToolRuleElementClass(cfg);
                Object entry = ReflectUtil.newInstance(entryClass);
                ReflectUtil.setFieldByTypeIndex(entry, locClass, 0, handles.newLocationFromJson(src));
                ReflectUtil.setFieldByTypeIndex(entry, locClass, 1, handles.newLocationFromJson(dst));
                // MapMapping boolean 字段声明顺序：0=preserveHostHeader, 1=preserveBasePath, 2=enabled
                ReflectUtil.setFieldByTypeIndex(entry, boolean.class, 0, preserveHost);
                ReflectUtil.setFieldByTypeIndex(entry, boolean.class, 1, preserveBase);
                ReflectUtil.setFieldByTypeIndex(entry, boolean.class, 2, enabled);

                mappings.add(entry);
                if (!handles.isToolActive(tool)) {
                    handles.setToolActive(tool, true);
                } else {
                    handles.updateTool(tool);
                }
                if (save) handles.saveConfig();
                return ControlSupport.ok("Added Map Remote rule", serializeMapRemote(tool, mappings, locClass));
            }

            case "update": {
                Integer idx = ControlSupport.optIntObj(args, "index");
                if (idx == null || idx < 0 || idx >= mappings.size()) {
                    return ControlSupport.error("Invalid or missing index (size=" + mappings.size() + ")");
                }
                Object entry = mappings.get(idx);
                JsonObject src = JsonRpcModels.optObject(args, "source");
                if (src != null) ReflectUtil.setFieldByTypeIndex(entry, locClass, 0, handles.newLocationFromJson(src));
                JsonObject dst = JsonRpcModels.optObject(args, "dest");
                if (dst != null) ReflectUtil.setFieldByTypeIndex(entry, locClass, 1, handles.newLocationFromJson(dst));
                Boolean ph = ControlSupport.optBooleanObj(args, "preserve_host_header");
                if (ph != null) ReflectUtil.setFieldByTypeIndex(entry, boolean.class, 0, ph);
                Boolean pb = ControlSupport.optBooleanObj(args, "preserve_base_path");
                if (pb != null) ReflectUtil.setFieldByTypeIndex(entry, boolean.class, 1, pb);
                Boolean enabled = ControlSupport.optBooleanObj(args, "enabled");
                if (enabled != null) ReflectUtil.setFieldByTypeIndex(entry, boolean.class, 2, enabled);

                handles.updateTool(tool);
                if (save) handles.saveConfig();
                return ControlSupport.ok("Updated Map Remote rule #" + idx, serializeMapRemote(tool, mappings, locClass));
            }

            case "remove": {
                Integer idx = ControlSupport.optIntObj(args, "index");
                if (idx == null || idx < 0 || idx >= mappings.size()) {
                    return ControlSupport.error("Invalid or missing index (size=" + mappings.size() + ")");
                }
                mappings.remove((int) idx);
                handles.updateTool(tool);
                if (save) handles.saveConfig();
                return ControlSupport.ok("Removed Map Remote rule #" + idx, serializeMapRemote(tool, mappings, locClass));
            }

            case "clear": {
                int count = mappings.size();
                mappings.clear();
                handles.updateTool(tool);
                if (save) handles.saveConfig();
                return ControlSupport.ok("Cleared " + count + " Map Remote rules", serializeMapRemote(tool, mappings, locClass));
            }

            default:
                return ControlSupport.error("Unknown action: " + action);
        }
    }

    private JsonObject serializeMapLocal(Object tool, List<Object> mappings, Class<?> locClass) {
        JsonObject data = new JsonObject();
        data.addProperty("type", "local");
        data.addProperty("enabled", handles.isToolActive(tool));
        JsonArray arr = new JsonArray();
        for (int i = 0; i < mappings.size(); i++) {
            Object e = mappings.get(i);
            JsonObject item = new JsonObject();
            item.addProperty("index", i);
            item.addProperty("enabled", Boolean.TRUE.equals(ReflectUtil.getFieldByTypeIndex(e, boolean.class, 0)));
            item.addProperty("caseSensitive", Boolean.TRUE.equals(ReflectUtil.getFieldByTypeIndex(e, boolean.class, 1)));
            Object dest = ReflectUtil.getFieldByTypeIndex(e, String.class, 0);
            if (dest != null) item.addProperty("destPath", String.valueOf(dest));
            item.add("source", handles.locationToJson(ReflectUtil.getFieldByTypeIndex(e, locClass, 0)));
            arr.add(item);
        }
        data.add("rules", arr);
        return data;
    }

    private JsonObject serializeMapRemote(Object tool, List<Object> mappings, Class<?> locClass) {
        JsonObject data = new JsonObject();
        data.addProperty("type", "remote");
        data.addProperty("enabled", handles.isToolActive(tool));
        JsonArray arr = new JsonArray();
        for (int i = 0; i < mappings.size(); i++) {
            Object e = mappings.get(i);
            JsonObject item = new JsonObject();
            item.addProperty("index", i);
            item.addProperty("preserveHostHeader", Boolean.TRUE.equals(ReflectUtil.getFieldByTypeIndex(e, boolean.class, 0)));
            item.addProperty("preserveBasePath", Boolean.TRUE.equals(ReflectUtil.getFieldByTypeIndex(e, boolean.class, 1)));
            item.addProperty("enabled", Boolean.TRUE.equals(ReflectUtil.getFieldByTypeIndex(e, boolean.class, 2)));
            item.add("source", handles.locationToJson(ReflectUtil.getFieldByTypeIndex(e, locClass, 0)));
            item.add("dest", handles.locationToJson(ReflectUtil.getFieldByTypeIndex(e, locClass, 1)));
            arr.add(item);
        }
        data.add("rules", arr);
        return data;
    }
}
