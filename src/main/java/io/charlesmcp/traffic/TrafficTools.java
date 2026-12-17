package io.charlesmcp.traffic;

import com.google.gson.JsonObject;
import io.charlesmcp.mcp.JsonRpcModels;
import io.charlesmcp.mcp.McpTool;
import io.charlesmcp.mcp.McpToolRegistry;

/**
 * 流量查询类 MCP 工具集：traffic_list, traffic_detail, traffic_search, traffic_clear, traffic_stats。
 */
public final class TrafficTools {

    private TrafficTools() {}

    public static void registerAll(McpToolRegistry registry, TrafficStore store) {
        registry.register(new TrafficListTool(store));
        registry.register(new TrafficDetailTool(store));
        registry.register(new TrafficSearchTool(store));
        registry.register(new TrafficClearTool(store));
        registry.register(new TrafficStatsTool(store));
    }

    private static final class TrafficListTool implements McpTool {
        private final TrafficStore store;

        TrafficListTool(TrafficStore store) {
            this.store = store;
        }

        @Override
        public String name() {
            return "traffic_list";
        }

        @Override
        public String description() {
            return "List captured Charles traffic summaries (HTTP/HTTPS, WebSocket, TCP/SOCKS) with pagination and filtering. Summary-first without large bodies.";
        }

        @Override
        public JsonObject inputSchema() {
            return JsonRpcModels.schema()
                    .str("host", "Substring filter on hostname")
                    .strEnum("protocol", "Filter by protocol", "http", "https", "ws", "wss", "tcp", "socks", "tunnel")
                    .str("method", "HTTP method filter (e.g. GET, POST)")
                    .integer("status_code", "HTTP status code filter (e.g. 200, 404)")
                    .str("path_contains", "Substring filter on URL/path")
                    .integer("offset", "Pagination offset (default 0)")
                    .integer("limit", "Max records to return (default 30, max 200)")
                    .bool("newest_first", "Sort newest first (default true)")
                    .build();
        }

        @Override
        public Object execute(JsonObject args) {
            String host = JsonRpcModels.optString(args, "host", null);
            String protocol = JsonRpcModels.optString(args, "protocol", null);
            String method = JsonRpcModels.optString(args, "method", null);
            int statusCode = JsonRpcModels.optInt(args, "status_code", 0);
            String pathContains = JsonRpcModels.optString(args, "path_contains", null);
            int offset = JsonRpcModels.optInt(args, "offset", 0);
            int limit = JsonRpcModels.optInt(args, "limit", 30);
            boolean newestFirst = JsonRpcModels.optBool(args, "newest_first", true);
            return store.listSummary(host, protocol, method, statusCode > 0 ? statusCode : null,
                    pathContains, offset, limit, newestFirst);
        }
    }

    private static final class TrafficDetailTool implements McpTool {
        private final TrafficStore store;

        TrafficDetailTool(TrafficStore store) {
            this.store = store;
        }

        @Override
        public String name() {
            return "traffic_detail";
        }

        @Override
        public String description() {
            return "Get full detail of a captured traffic record by id: headers, HTTP/2 & TLS & timing metadata, decoded request/response bodies (with truncation & offset), WebSocket frames, Raw TCP/SOCKS byte chunks, and optional runnable cURL export.";
        }

        @Override
        public JsonObject inputSchema() {
            return JsonRpcModels.schema()
                    .integer("id", "Traffic record id from traffic_list")
                    .bool("include_bodies", "Include request/response bodies (default true)")
                    .integer("max_body_chars", "Max characters/bytes per body or frame (default 8192)")
                    .integer("body_offset", "Character/byte offset into body for pagination (default 0)")
                    .bool("include_frames", "Include WebSocket frames / TCP chunks (default true)")
                    .integer("frame_offset", "Offset for WebSocket frames or TCP chunks (default 0)")
                    .integer("frame_limit", "Max WebSocket frames or TCP chunks to return (default 50)")
                    .bool("include_curl", "Include a ready-to-run cURL command for this request (default false)")
                    .required("id")
                    .build();
        }

        @Override
        public Object execute(JsonObject args) {
            long id = JsonRpcModels.optLong(args, "id", -1);
            if (id < 0) {
                throw new IllegalArgumentException("Missing required parameter: id");
            }
            TrafficRecord rec = store.get(id);
            if (rec == null) {
                throw new IllegalArgumentException("Traffic record not found: " + id);
            }
            boolean includeBodies = JsonRpcModels.optBool(args, "include_bodies", true);
            int maxBodyChars = JsonRpcModels.optInt(args, "max_body_chars", 8192);
            int bodyOffset = JsonRpcModels.optInt(args, "body_offset", 0);
            boolean includeFrames = JsonRpcModels.optBool(args, "include_frames", true);
            int frameOffset = JsonRpcModels.optInt(args, "frame_offset", 0);
            int frameLimit = JsonRpcModels.optInt(args, "frame_limit", 50);
            boolean includeCurl = JsonRpcModels.optBool(args, "include_curl", false);
            JsonObject detail = rec.toDetailJson(includeBodies, maxBodyChars, bodyOffset, includeFrames, frameOffset, frameLimit);
            if (includeCurl) {
                detail.addProperty("curl", rec.toCurlCommand());
            }
            return detail;
        }
    }

    private static final class TrafficSearchTool implements McpTool {
        private final TrafficStore store;

        TrafficSearchTool(TrafficStore store) {
            this.store = store;
        }

        @Override
        public String name() {
            return "traffic_search";
        }

        @Override
        public String description() {
            return "Search across captured traffic URLs, headers, bodies, WebSocket frames, and TCP/SOCKS byte streams.";
        }

        @Override
        public JsonObject inputSchema() {
            return JsonRpcModels.schema()
                    .str("query", "Search text or regex pattern")
                    .strEnum("scope", "Where to search (default all)", "all", "url", "headers", "body", "ws", "tcp")
                    .strEnum("protocol", "Optional protocol filter", "http", "https", "ws", "wss", "tcp", "socks", "tunnel")
                    .bool("regex", "Treat query as regular expression (default false)")
                    .integer("limit", "Max hits to return (default 30, max 100)")
                    .required("query")
                    .build();
        }

        @Override
        public Object execute(JsonObject args) {
            String query = JsonRpcModels.optString(args, "query", null);
            String scope = JsonRpcModels.optString(args, "scope", "all");
            String protocol = JsonRpcModels.optString(args, "protocol", null);
            boolean regex = JsonRpcModels.optBool(args, "regex", false);
            int limit = JsonRpcModels.optInt(args, "limit", 30);
            return store.search(query, scope, protocol, regex, limit);
        }
    }

    private static final class TrafficClearTool implements McpTool {
        private final TrafficStore store;

        TrafficClearTool(TrafficStore store) {
            this.store = store;
        }

        @Override
        public String name() {
            return "traffic_clear";
        }

        @Override
        public String description() {
            return "Clear all records in the in-memory MCP traffic ring buffer.";
        }

        @Override
        public JsonObject inputSchema() {
            return JsonRpcModels.schema().build();
        }

        @Override
        public Object execute(JsonObject args) {
            int cleared = store.clear();
            JsonObject res = new JsonObject();
            res.addProperty("cleared", cleared);
            return res;
        }
    }

    private static final class TrafficStatsTool implements McpTool {
        private final TrafficStore store;

        TrafficStatsTool(TrafficStore store) {
            this.store = store;
        }

        @Override
        public String name() {
            return "traffic_stats";
        }

        @Override
        public String description() {
            return "Get statistics of captured traffic (counts by protocol, top hosts, WS frame count, TCP chunk count).";
        }

        @Override
        public JsonObject inputSchema() {
            return JsonRpcModels.schema().build();
        }

        @Override
        public Object execute(JsonObject args) {
            return store.stats();
        }
    }
}
