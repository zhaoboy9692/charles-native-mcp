package io.charlesmcp.mcp;

import com.google.gson.JsonObject;

/**
 * MCP 工具统一契约。
 * 所有内置流量工具、重放工具与控制工具均实现此接口并注册到 McpToolRegistry。
 */
public interface McpTool {

    /**
     * 工具唯一名称（例如 "traffic_list", "proxy_control"）。
     */
    String name();

    /**
     * 工具功能描述，供 LLM 理解调用时机与参数语义。
     */
    String description();

    /**
     * JSON Schema (Draft 7 / 2020-12 兼容) 对象，顶层 type="object"。
     */
    JsonObject inputSchema();

    /**
     * 执行工具逻辑。
     *
     * @param args 调用方传入的 arguments 对象（保证非 null，缺省为空 JsonObject）
     * @return 任意可被 Gson 序列化的对象、JsonElement 或 String；
     *         若返回包含 {@code "_mcp_is_error": true} 的 JsonObject 或抛出异常，
     *         McpHttpServer 将以 MCP tool error (isError=true) 返回。
     */
    Object execute(JsonObject args) throws Exception;
}
