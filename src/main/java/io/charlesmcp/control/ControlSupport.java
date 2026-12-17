package io.charlesmcp.control;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

/**
 * 控制工具公共 JSON 构造与参数读取辅助类。
 */
public final class ControlSupport {

    private ControlSupport() {
    }

    public static JsonObject ok(String message) {
        JsonObject obj = new JsonObject();
        obj.addProperty("ok", true);
        if (message != null && !message.isEmpty()) {
            obj.addProperty("message", message);
        }
        return obj;
    }

    public static JsonObject ok(String message, JsonObject data) {
        JsonObject obj = ok(message);
        if (data != null) {
            obj.add("data", data);
        }
        return obj;
    }

    public static JsonObject error(String message) {
        JsonObject obj = new JsonObject();
        obj.addProperty("_mcp_is_error", true);
        obj.addProperty("ok", false);
        obj.addProperty("error", message != null ? message : "Unknown error");
        return obj;
    }

    public static boolean has(JsonObject args, String key) {
        return args != null && args.has(key) && !args.get(key).isJsonNull();
    }

    public static Boolean optBooleanObj(JsonObject args, String key) {
        if (!has(args, key)) {
            return null;
        }
        try {
            return args.get(key).getAsBoolean();
        } catch (Exception e) {
            return null;
        }
    }

    public static Integer optIntObj(JsonObject args, String key) {
        if (!has(args, key)) {
            return null;
        }
        try {
            return args.get(key).getAsInt();
        } catch (Exception e) {
            return null;
        }
    }

    public static Long optLongObj(JsonObject args, String key) {
        if (!has(args, key)) {
            return null;
        }
        try {
            return args.get(key).getAsLong();
        } catch (Exception e) {
            return null;
        }
    }

    public static Double optDoubleObj(JsonObject args, String key) {
        if (!has(args, key)) {
            return null;
        }
        try {
            return args.get(key).getAsDouble();
        } catch (Exception e) {
            return null;
        }
    }

    public static String requireString(JsonObject args, String key) {
        if (!has(args, key)) {
            throw new IllegalArgumentException("Missing required parameter: " + key);
        }
        String val = args.get(key).getAsString();
        if (val == null || val.trim().isEmpty()) {
            throw new IllegalArgumentException("Parameter must not be empty: " + key);
        }
        return val.trim();
    }

    public static JsonArray toStringArray(Iterable<?> items) {
        JsonArray arr = new JsonArray();
        if (items != null) {
            for (Object item : items) {
                if (item != null) {
                    arr.add(String.valueOf(item));
                }
            }
        }
        return arr;
    }

    public static String[] parseStringArray(JsonObject args, String key) {
        if (!has(args, key) || !args.get(key).isJsonArray()) {
            return null;
        }
        JsonArray arr = args.getAsJsonArray(key);
        String[] res = new String[arr.size()];
        for (int i = 0; i < arr.size(); i++) {
            JsonElement el = arr.get(i);
            res[i] = el.isJsonNull() ? "" : el.getAsString();
        }
        return res;
    }
}
