package io.charlesmcp.mcp;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * JSON-RPC 2.0 & MCP 协议模型与 Schema 构造工具。
 */
public final class JsonRpcModels {

    public static final Gson GSON = new GsonBuilder()
            .disableHtmlEscaping()
            .serializeNulls()
            .create();

    public static final Gson COMPACT_GSON = new GsonBuilder()
            .disableHtmlEscaping()
            .create();

    public static final int ERR_PARSE = -32700;
    public static final int ERR_INVALID_REQUEST = -32600;
    public static final int ERR_METHOD_NOT_FOUND = -32601;
    public static final int ERR_INVALID_PARAMS = -32602;
    public static final int ERR_INTERNAL = -32603;

    private JsonRpcModels() {}

    public static JsonObject ok(JsonElement id, JsonElement result) {
        JsonObject resp = new JsonObject();
        resp.addProperty("jsonrpc", "2.0");
        resp.add("id", id != null ? id : JsonNull.INSTANCE);
        resp.add("result", result != null ? result : new JsonObject());
        return resp;
    }

    public static JsonObject error(JsonElement id, int code, String message) {
        JsonObject resp = new JsonObject();
        resp.addProperty("jsonrpc", "2.0");
        resp.add("id", id != null ? id : JsonNull.INSTANCE);
        JsonObject err = new JsonObject();
        err.addProperty("code", code);
        err.addProperty("message", message != null ? message : "Unknown error");
        resp.add("error", err);
        return resp;
    }

    public static JsonObject toolCallResult(Object payload, boolean isError) {
        String text;
        if (payload == null) {
            text = "{}";
        } else if (payload instanceof String) {
            text = (String) payload;
        } else if (payload instanceof JsonElement) {
            text = COMPACT_GSON.toJson((JsonElement) payload);
        } else {
            text = COMPACT_GSON.toJson(payload);
        }
        JsonObject item = new JsonObject();
        item.addProperty("type", "text");
        item.addProperty("text", text);

        JsonArray content = new JsonArray();
        content.add(item);

        JsonObject res = new JsonObject();
        res.add("content", content);
        if (isError) {
            res.addProperty("isError", true);
        }
        return res;
    }

    // ---- JSON Schema 便捷构造器 ----

    public static SchemaBuilder schema() {
        return new SchemaBuilder();
    }

    public static final class SchemaBuilder {
        private final Map<String, JsonObject> props = new LinkedHashMap<>();
        private final JsonArray required = new JsonArray();

        public SchemaBuilder str(String name, String description) {
            JsonObject p = new JsonObject();
            p.addProperty("type", "string");
            if (description != null) p.addProperty("description", description);
            props.put(name, p);
            return this;
        }

        public SchemaBuilder strEnum(String name, String description, String... values) {
            JsonObject p = new JsonObject();
            p.addProperty("type", "string");
            if (description != null) p.addProperty("description", description);
            JsonArray e = new JsonArray();
            for (String v : values) e.add(v);
            p.add("enum", e);
            props.put(name, p);
            return this;
        }

        public SchemaBuilder bool(String name, String description) {
            JsonObject p = new JsonObject();
            p.addProperty("type", "boolean");
            if (description != null) p.addProperty("description", description);
            props.put(name, p);
            return this;
        }

        public SchemaBuilder integer(String name, String description) {
            JsonObject p = new JsonObject();
            p.addProperty("type", "integer");
            if (description != null) p.addProperty("description", description);
            props.put(name, p);
            return this;
        }

        public SchemaBuilder number(String name, String description) {
            JsonObject p = new JsonObject();
            p.addProperty("type", "number");
            if (description != null) p.addProperty("description", description);
            props.put(name, p);
            return this;
        }

        public SchemaBuilder obj(String name, String description) {
            JsonObject p = new JsonObject();
            p.addProperty("type", "object");
            if (description != null) p.addProperty("description", description);
            props.put(name, p);
            return this;
        }

        public SchemaBuilder arr(String name, String description, String itemType) {
            JsonObject p = new JsonObject();
            p.addProperty("type", "array");
            if (description != null) p.addProperty("description", description);
            if (itemType != null) {
                JsonObject items = new JsonObject();
                items.addProperty("type", itemType);
                p.add("items", items);
            }
            props.put(name, p);
            return this;
        }

        public SchemaBuilder raw(String name, JsonObject propSchema) {
            props.put(name, propSchema);
            return this;
        }

        public SchemaBuilder required(String... names) {
            for (String n : names) {
                required.add(n);
            }
            return this;
        }

        public JsonObject build() {
            JsonObject root = new JsonObject();
            root.addProperty("type", "object");
            JsonObject pObj = new JsonObject();
            for (Map.Entry<String, JsonObject> e : props.entrySet()) {
                pObj.add(e.getKey(), e.getValue());
            }
            root.add("properties", pObj);
            if (required.size() > 0) {
                root.add("required", required);
            }
            return root;
        }
    }

    // ---- 参数安全读取辅助方法 ----

    public static String optString(JsonObject obj, String key, String def) {
        if (obj == null || !obj.has(key) || obj.get(key).isJsonNull()) return def;
        try {
            return obj.get(key).getAsString();
        } catch (Exception e) {
            return def;
        }
    }

    public static int optInt(JsonObject obj, String key, int def) {
        if (obj == null || !obj.has(key) || obj.get(key).isJsonNull()) return def;
        try {
            return obj.get(key).getAsInt();
        } catch (Exception e) {
            return def;
        }
    }

    public static long optLong(JsonObject obj, String key, long def) {
        if (obj == null || !obj.has(key) || obj.get(key).isJsonNull()) return def;
        try {
            return obj.get(key).getAsLong();
        } catch (Exception e) {
            return def;
        }
    }

    public static boolean optBool(JsonObject obj, String key, boolean def) {
        if (obj == null || !obj.has(key) || obj.get(key).isJsonNull()) return def;
        try {
            return obj.get(key).getAsBoolean();
        } catch (Exception e) {
            return def;
        }
    }

    public static JsonObject optObject(JsonObject obj, String key) {
        if (obj == null || !obj.has(key) || !obj.get(key).isJsonObject()) return null;
        return obj.getAsJsonObject(key);
    }

    public static JsonArray optArray(JsonObject obj, String key) {
        if (obj == null || !obj.has(key) || !obj.get(key).isJsonArray()) return null;
        return obj.getAsJsonArray(key);
    }
}
