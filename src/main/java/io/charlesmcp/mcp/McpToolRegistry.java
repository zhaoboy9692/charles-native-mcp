package io.charlesmcp.mcp;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 线程安全的 MCP 工具注册表（保留注册顺序）。
 */
public class McpToolRegistry {

    private final Map<String, McpTool> tools = Collections.synchronizedMap(new LinkedHashMap<>());

    public void register(McpTool tool) {
        if (tool == null || tool.name() == null || tool.name().isEmpty()) {
            throw new IllegalArgumentException("McpTool and its name must not be empty");
        }
        tools.put(tool.name(), tool);
    }

    public void unregister(String name) {
        if (name != null) {
            tools.remove(name);
        }
    }

    public McpTool get(String name) {
        return name == null ? null : tools.get(name);
    }

    public Collection<McpTool> list() {
        synchronized (tools) {
            return Collections.unmodifiableList(new java.util.ArrayList<>(tools.values()));
        }
    }

    public int size() {
        return tools.size();
    }

    public JsonArray toMcpToolsJson() {
        JsonArray arr = new JsonArray();
        for (McpTool tool : list()) {
            JsonObject obj = new JsonObject();
            obj.addProperty("name", tool.name());
            obj.addProperty("description", tool.description() != null ? tool.description() : "");
            JsonObject schema = tool.inputSchema();
            if (schema == null) {
                schema = new JsonObject();
                schema.addProperty("type", "object");
                schema.add("properties", new JsonObject());
            }
            obj.add("inputSchema", schema);
            arr.add(obj);
        }
        return arr;
    }
}
