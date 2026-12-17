package io.charlesmcp.control;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import io.charlesmcp.mcp.JsonRpcModels;
import io.charlesmcp.mcp.McpTool;
import io.charlesmcp.reflect.CharlesHandles;
import io.charlesmcp.reflect.ReflectUtil;

import java.util.ArrayList;
import java.util.List;

/**
 * rule_rewrite 工具：Rewrite 规则集（RewriteSet）及单条 RewriteRule 的增删改查与开关（零硬编码混淆名）。
 */
public class RuleRewriteTool implements McpTool {

    private final CharlesHandles handles;

    public RuleRewriteTool(CharlesHandles handles) {
        this.handles = handles;
    }

    @Override
    public String name() {
        return "rule_rewrite";
    }

    @Override
    public String description() {
        return "Manage Rewrite sets and rules (Add/Modify/Remove Header, Host, Path, URL, Query Param, Response Status, Body).";
    }

    @Override
    public JsonObject inputSchema() {
        return JsonRpcModels.schema()
                .strEnum("action", "Action to perform",
                        "list", "set_enabled", "add_set", "update_set", "remove_set", "clear_sets", "add_rule", "remove_rule")
                .bool("enabled", "Tool enabled state (for set_enabled) or set active state (default true)")
                .bool("debugging", "Rewrite debugging toggle")
                .integer("set_index", "0-based RewriteSet index for update_set/remove_set/add_rule/remove_rule")
                .integer("rule_index", "0-based RewriteRule index within the set for remove_rule")
                .str("name", "RewriteSet name")
                .arr("locations", "Array of location objects [{protocol, host, port, path, query, enabled}]", "object")
                .obj("rule", "Single RewriteRule object for add_rule")
                .arr("rules", "Array of rule objects [{rule_type, active, match_header, match_value, match_header_regex, match_value_regex, match_request, match_response, new_header, new_value, new_header_regex, new_value_regex, match_whole_value, case_sensitive, replace_type}]", "object")
                .bool("save", "Persist changes via saveConfig() (default false)")
                .required("action")
                .build();
    }

    @Override
    public Object execute(JsonObject args) throws Exception {
        String action = ControlSupport.requireString(args, "action").toLowerCase();
        boolean save = JsonRpcModels.optBool(args, "save", false);

        Object tool = handles.getToolByClassName("com.charlesproxy.tools.rewrite.RewriteTool");
        Object cfg = handles.getToolConfiguration(tool);
        List<Object> sets = handles.getToolRuleList(cfg);
        Class<?> setClass = handles.getToolRuleElementClass(cfg);
        Class<?> wmbiClass = handles.getWmbiClass();

        switch (action) {
            case "list":
                return ControlSupport.ok("Rewrite configuration", serializeRewrite(tool, cfg, sets, wmbiClass));

            case "set_enabled": {
                Boolean en = ControlSupport.optBooleanObj(args, "enabled");
                if (en != null) handles.setToolActive(tool, en);
                Boolean dbg = ControlSupport.optBooleanObj(args, "debugging");
                if (dbg != null) ReflectUtil.setFieldByTypeIndex(cfg, boolean.class, 0, dbg);
                handles.updateTool(tool);
                if (save) handles.saveConfig();
                return ControlSupport.ok("Rewrite tool state updated", serializeRewrite(tool, cfg, sets, wmbiClass));
            }

            case "add_set": {
                Object set = buildRewriteSet(setClass, wmbiClass, args);
                sets.add(set);
                if (!handles.isToolActive(tool)) {
                    handles.setToolActive(tool, true);
                } else {
                    handles.updateTool(tool);
                }
                if (save) handles.saveConfig();
                return ControlSupport.ok("Added Rewrite set", serializeRewrite(tool, cfg, sets, wmbiClass));
            }

            case "update_set": {
                Integer idx = ControlSupport.optIntObj(args, "set_index");
                if (idx == null || idx < 0 || idx >= sets.size()) {
                    return ControlSupport.error("Invalid or missing set_index (size=" + sets.size() + ")");
                }
                Object set = sets.get(idx);
                String name = JsonRpcModels.optString(args, "name", null);
                if (name != null) ReflectUtil.setFieldByTypeIndex(set, String.class, 0, name);
                Boolean active = ControlSupport.optBooleanObj(args, "enabled");
                if (active != null) ReflectUtil.setFieldByTypeIndex(set, boolean.class, 0, active);
                JsonArray locs = JsonRpcModels.optArray(args, "locations");
                if (locs != null) {
                    ReflectUtil.setFieldByTypeIndex(set, wmbiClass, 0, buildWmbiFromJsonArray(locs));
                }
                JsonArray rulesArr = JsonRpcModels.optArray(args, "rules");
                if (rulesArr != null) {
                    Class<?> ruleClass = handles.getToolRuleElementClass(set);
                    ReflectUtil.setFieldByTypeIndex(set, List.class, 0, buildRulesFromJsonArray(ruleClass, rulesArr));
                }
                handles.updateTool(tool);
                if (save) handles.saveConfig();
                return ControlSupport.ok("Updated Rewrite set #" + idx, serializeRewrite(tool, cfg, sets, wmbiClass));
            }

            case "remove_set": {
                Integer idx = ControlSupport.optIntObj(args, "set_index");
                if (idx == null || idx < 0 || idx >= sets.size()) {
                    return ControlSupport.error("Invalid or missing set_index (size=" + sets.size() + ")");
                }
                sets.remove((int) idx);
                handles.updateTool(tool);
                if (save) handles.saveConfig();
                return ControlSupport.ok("Removed Rewrite set #" + idx, serializeRewrite(tool, cfg, sets, wmbiClass));
            }

            case "clear_sets": {
                int count = sets.size();
                sets.clear();
                handles.updateTool(tool);
                if (save) handles.saveConfig();
                return ControlSupport.ok("Cleared " + count + " Rewrite sets", serializeRewrite(tool, cfg, sets, wmbiClass));
            }

            case "add_rule": {
                Integer setIdx = ControlSupport.optIntObj(args, "set_index");
                if (setIdx == null || setIdx < 0 || setIdx >= sets.size()) {
                    return ControlSupport.error("Invalid or missing set_index (size=" + sets.size() + ")");
                }
                JsonObject ruleObj = JsonRpcModels.optObject(args, "rule");
                if (ruleObj == null) {
                    return ControlSupport.error("Missing required parameter: rule");
                }
                Object set = sets.get(setIdx);
                Class<?> ruleClass = handles.getToolRuleElementClass(set);
                JsonArray single = new JsonArray();
                single.add(ruleObj);
                List<Object> built = buildRulesFromJsonArray(ruleClass, single);
                handles.getToolRuleList(set).addAll(built);
                handles.updateTool(tool);
                if (save) handles.saveConfig();
                return ControlSupport.ok("Added rule to Rewrite set #" + setIdx, serializeRewrite(tool, cfg, sets, wmbiClass));
            }

            case "remove_rule": {
                Integer setIdx = ControlSupport.optIntObj(args, "set_index");
                if (setIdx == null || setIdx < 0 || setIdx >= sets.size()) {
                    return ControlSupport.error("Invalid or missing set_index (size=" + sets.size() + ")");
                }
                Object set = sets.get(setIdx);
                List<Object> rules = handles.getToolRuleList(set);
                Integer ruleIdx = ControlSupport.optIntObj(args, "rule_index");
                if (ruleIdx == null || ruleIdx < 0 || ruleIdx >= rules.size()) {
                    return ControlSupport.error("Invalid or missing rule_index (size=" + rules.size() + ")");
                }
                rules.remove((int) ruleIdx);
                handles.updateTool(tool);
                if (save) handles.saveConfig();
                return ControlSupport.ok("Removed rule #" + ruleIdx + " from Rewrite set #" + setIdx,
                        serializeRewrite(tool, cfg, sets, wmbiClass));
            }

            default:
                return ControlSupport.error("Unknown action: " + action);
        }
    }

    private Object buildRewriteSet(Class<?> setClass, Class<?> wmbiClass, JsonObject args) {
        Object set = ReflectUtil.newInstance(setClass);
        String name = JsonRpcModels.optString(args, "name", "MCP Rewrite Set");
        boolean active = JsonRpcModels.optBool(args, "enabled", true);
        ReflectUtil.setFieldByTypeIndex(set, boolean.class, 0, active);
        ReflectUtil.setFieldByTypeIndex(set, String.class, 0, name);
        ReflectUtil.setFieldByTypeIndex(set, wmbiClass, 0, buildWmbiFromJsonArray(JsonRpcModels.optArray(args, "locations")));

        Class<?> ruleClass = handles.getToolRuleElementClass(set);
        List<Object> rules = buildRulesFromJsonArray(ruleClass, JsonRpcModels.optArray(args, "rules"));
        ReflectUtil.setFieldByTypeIndex(set, List.class, 0, rules);
        return set;
    }

    private Object buildWmbiFromJsonArray(JsonArray locs) {
        Object wmbi = handles.newWmbI();
        List<Object> list = handles.getWmbIList(wmbi);
        if (locs != null) {
            for (JsonElement el : locs) {
                if (!el.isJsonObject()) continue;
                JsonObject obj = el.getAsJsonObject();
                boolean en = JsonRpcModels.optBool(obj, "enabled", true);
                list.add(handles.newLocationEntry(handles.newLocationFromJson(obj), en));
            }
        }
        return wmbi;
    }

    private List<Object> buildRulesFromJsonArray(Class<?> ruleClass, JsonArray rulesArr) {
        List<Object> result = new ArrayList<>();
        if (rulesArr == null) return result;
        for (JsonElement el : rulesArr) {
            if (!el.isJsonObject()) continue;
            JsonObject r = el.getAsJsonObject();
            Object rule = ReflectUtil.newInstance(ruleClass);

            ReflectUtil.setFieldByTypeIndex(rule, boolean.class, 0, JsonRpcModels.optBool(r, "active", true));
            ReflectUtil.setFieldByTypeIndex(rule, int.class, 0, parseRuleType(r));

            String matchHeader = JsonRpcModels.optString(r, "match_header", null);
            if (matchHeader != null) ReflectUtil.setFieldByTypeIndex(rule, String.class, 0, matchHeader);
            String matchValue = JsonRpcModels.optString(r, "match_value", null);
            if (matchValue != null) ReflectUtil.setFieldByTypeIndex(rule, String.class, 1, matchValue);

            ReflectUtil.setFieldByTypeIndex(rule, boolean.class, 1, JsonRpcModels.optBool(r, "match_header_regex", false));
            ReflectUtil.setFieldByTypeIndex(rule, boolean.class, 2, JsonRpcModels.optBool(r, "match_value_regex", false));
            ReflectUtil.setFieldByTypeIndex(rule, boolean.class, 3, JsonRpcModels.optBool(r, "match_request", false));
            ReflectUtil.setFieldByTypeIndex(rule, boolean.class, 4, JsonRpcModels.optBool(r, "match_response", true));

            String newHeader = JsonRpcModels.optString(r, "new_header", null);
            if (newHeader != null) ReflectUtil.setFieldByTypeIndex(rule, String.class, 2, newHeader);
            String newValue = JsonRpcModels.optString(r, "new_value", null);
            if (newValue != null) ReflectUtil.setFieldByTypeIndex(rule, String.class, 3, newValue);

            ReflectUtil.setFieldByTypeIndex(rule, boolean.class, 5, JsonRpcModels.optBool(r, "new_header_regex", false));
            ReflectUtil.setFieldByTypeIndex(rule, boolean.class, 6, JsonRpcModels.optBool(r, "new_value_regex", false));
            ReflectUtil.setFieldByTypeIndex(rule, boolean.class, 7, JsonRpcModels.optBool(r, "match_whole_value", false));

            Boolean cs = ControlSupport.optBooleanObj(r, "case_sensitive");
            if (cs != null) ReflectUtil.setFieldByTypeIndex(rule, Boolean.class, 0, cs);
            ReflectUtil.setFieldByTypeIndex(rule, int.class, 1, JsonRpcModels.optInt(r, "replace_type", 2));

            result.add(rule);
        }
        return result;
    }

    private int parseRuleType(JsonObject r) {
        if (!ControlSupport.has(r, "rule_type")) return 1;
        JsonElement el = r.get("rule_type");
        if (el.isJsonPrimitive() && el.getAsJsonPrimitive().isNumber()) return el.getAsInt();
        String s = el.getAsString().trim().toLowerCase().replace('_', ' ');
        switch (s) {
            case "add header": return 1;
            case "remove header": return 2;
            case "modify header": return 3;
            case "host": return 4;
            case "path": return 5;
            case "url": return 6;
            case "body": return 7;
            case "add query param": return 8;
            case "modify query param": return 9;
            case "remove query param": return 10;
            case "response status": return 11;
            default:
                try {
                    return Integer.parseInt(s);
                } catch (NumberFormatException e) {
                    throw new IllegalArgumentException("Unknown Rewrite rule_type: " + s);
                }
        }
    }

    private String ruleTypeName(int code) {
        switch (code) {
            case 1: return "Add Header";
            case 2: return "Remove Header";
            case 3: return "Modify Header";
            case 4: return "Host";
            case 5: return "Path";
            case 6: return "URL";
            case 7: return "Body";
            case 8: return "Add Query Param";
            case 9: return "Modify Query Param";
            case 10: return "Remove Query Param";
            case 11: return "Response Status";
            default: return "Type(" + code + ")";
        }
    }

    private JsonObject serializeRewrite(Object tool, Object cfg, List<Object> sets, Class<?> wmbiClass) {
        JsonObject data = new JsonObject();
        data.addProperty("enabled", handles.isToolActive(tool));
        data.addProperty("debugging", Boolean.TRUE.equals(ReflectUtil.getFieldByTypeIndex(cfg, boolean.class, 0)));
        JsonArray setsArr = new JsonArray();
        for (int i = 0; i < sets.size(); i++) {
            Object s = sets.get(i);
            JsonObject so = new JsonObject();
            so.addProperty("setIndex", i);
            so.addProperty("active", Boolean.TRUE.equals(ReflectUtil.getFieldByTypeIndex(s, boolean.class, 0)));
            Object name = ReflectUtil.getFieldByTypeIndex(s, String.class, 0);
            if (name != null) so.addProperty("name", String.valueOf(name));
            Object wmbi = ReflectUtil.getFieldByTypeIndex(s, wmbiClass, 0);
            so.add("locations", handles.wmbiToJsonArray(wmbi));

            JsonArray rulesArr = new JsonArray();
            List<Object> rules = handles.getToolRuleList(s);
            for (int j = 0; j < rules.size(); j++) {
                Object r = rules.get(j);
                JsonObject ro = new JsonObject();
                ro.addProperty("ruleIndex", j);
                ro.addProperty("active", Boolean.TRUE.equals(ReflectUtil.getFieldByTypeIndex(r, boolean.class, 0)));
                int rt = ((Number) ReflectUtil.getFieldByTypeIndex(r, int.class, 0)).intValue();
                ro.addProperty("ruleType", rt);
                ro.addProperty("ruleTypeName", ruleTypeName(rt));
                putIfNotNull(ro, "matchHeader", ReflectUtil.getFieldByTypeIndex(r, String.class, 0));
                putIfNotNull(ro, "matchValue", ReflectUtil.getFieldByTypeIndex(r, String.class, 1));
                ro.addProperty("matchHeaderRegex", Boolean.TRUE.equals(ReflectUtil.getFieldByTypeIndex(r, boolean.class, 1)));
                ro.addProperty("matchValueRegex", Boolean.TRUE.equals(ReflectUtil.getFieldByTypeIndex(r, boolean.class, 2)));
                ro.addProperty("matchRequest", Boolean.TRUE.equals(ReflectUtil.getFieldByTypeIndex(r, boolean.class, 3)));
                ro.addProperty("matchResponse", Boolean.TRUE.equals(ReflectUtil.getFieldByTypeIndex(r, boolean.class, 4)));
                putIfNotNull(ro, "newHeader", ReflectUtil.getFieldByTypeIndex(r, String.class, 2));
                putIfNotNull(ro, "newValue", ReflectUtil.getFieldByTypeIndex(r, String.class, 3));
                ro.addProperty("newHeaderRegex", Boolean.TRUE.equals(ReflectUtil.getFieldByTypeIndex(r, boolean.class, 5)));
                ro.addProperty("newValueRegex", Boolean.TRUE.equals(ReflectUtil.getFieldByTypeIndex(r, boolean.class, 6)));
                ro.addProperty("matchWholeValue", Boolean.TRUE.equals(ReflectUtil.getFieldByTypeIndex(r, boolean.class, 7)));
                Object csObj = ReflectUtil.getFieldByTypeIndex(r, Boolean.class, 0);
                if (csObj instanceof Boolean) {
                    ro.addProperty("caseSensitive", (Boolean) csObj);
                }
                ro.addProperty("replaceType", ((Number) ReflectUtil.getFieldByTypeIndex(r, int.class, 1)).intValue());
                rulesArr.add(ro);
            }
            so.add("rules", rulesArr);
            setsArr.add(so);
        }
        data.add("sets", setsArr);
        return data;
    }

    private static void putIfNotNull(JsonObject obj, String key, Object val) {
        if (val != null) obj.addProperty(key, String.valueOf(val));
    }
}
