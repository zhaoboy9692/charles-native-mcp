package io.charlesmcp.traffic;

import com.google.gson.JsonObject;

import java.util.Base64;

/**
 * WebSocket 单个数据帧记录。
 */
public class WsFrameRecord {

    public int index;
    public long timestamp;
    public String direction; // "client_to_server" | "server_to_client" | "unknown"
    public String opcode;    // "text" | "binary" | "ping" | "pong" | "close" | "continuation" | "unknown"
    public boolean fin = true;
    public int payloadLength;
    public String textPayload;
    public byte[] binaryPayload;

    public JsonObject toJson(int maxChars) {
        JsonObject o = new JsonObject();
        o.addProperty("index", index);
        o.addProperty("timestamp", timestamp);
        o.addProperty("direction", direction != null ? direction : "unknown");
        o.addProperty("opcode", opcode != null ? opcode : "unknown");
        o.addProperty("fin", fin);
        o.addProperty("payloadLength", payloadLength);
        if (textPayload != null) {
            if (maxChars > 0 && textPayload.length() > maxChars) {
                o.addProperty("text", textPayload.substring(0, maxChars));
                o.addProperty("truncated", true);
            } else {
                o.addProperty("text", textPayload);
            }
        } else if (binaryPayload != null && binaryPayload.length > 0) {
            int limit = maxChars > 0 ? Math.min(binaryPayload.length, maxChars) : binaryPayload.length;
            byte[] slice = limit == binaryPayload.length ? binaryPayload : java.util.Arrays.copyOf(binaryPayload, limit);
            o.addProperty("base64", Base64.getEncoder().encodeToString(slice));
            if (limit < binaryPayload.length) {
                o.addProperty("truncated", true);
            }
        }
        return o;
    }

    public String searchableText() {
        if (textPayload != null) return textPayload;
        if (binaryPayload != null) {
            return new String(binaryPayload, java.nio.charset.StandardCharsets.UTF_8);
        }
        return "";
    }
}
