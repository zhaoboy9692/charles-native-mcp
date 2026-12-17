package io.charlesmcp.traffic;

import com.google.gson.JsonObject;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Base64;

/**
 * Raw TCP / SOCKS 原始字节流分片记录。
 */
public class TcpChunkRecord {

    public static final int MAX_CHUNK_CAPTURE_BYTES = 262_144; // 256 KB per chunk cap

    public int index;
    public long timestamp;
    public String direction; // "client_to_server" | "server_to_client" | "unknown"
    public int length;
    public byte[] data;

    public static TcpChunkRecord of(int index, String direction, byte[] raw) {
        TcpChunkRecord r = new TcpChunkRecord();
        r.index = index;
        r.timestamp = System.currentTimeMillis();
        r.direction = direction != null ? direction : "unknown";
        if (raw != null) {
            r.length = raw.length;
            r.data = raw.length > MAX_CHUNK_CAPTURE_BYTES
                    ? Arrays.copyOf(raw, MAX_CHUNK_CAPTURE_BYTES)
                    : Arrays.copyOf(raw, raw.length);
        } else {
            r.length = 0;
            r.data = new byte[0];
        }
        return r;
    }

    public JsonObject toJson(int maxBytes) {
        JsonObject o = new JsonObject();
        o.addProperty("index", index);
        o.addProperty("timestamp", timestamp);
        o.addProperty("direction", direction != null ? direction : "unknown");
        o.addProperty("length", length);
        if (data != null && data.length > 0) {
            int limit = maxBytes > 0 ? Math.min(data.length, maxBytes) : data.length;
            byte[] slice = limit == data.length ? data : Arrays.copyOf(data, limit);
            o.addProperty("utf8", toPrintableUtf8(slice));
            o.addProperty("hex", toHex(slice, Math.min(slice.length, 512)));
            o.addProperty("base64", Base64.getEncoder().encodeToString(slice));
            if (limit < length) {
                o.addProperty("truncated", true);
            }
        }
        return o;
    }

    public String searchableText() {
        return data == null ? "" : new String(data, StandardCharsets.UTF_8);
    }

    private static String toPrintableUtf8(byte[] bytes) {
        String s = new String(bytes, StandardCharsets.UTF_8);
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\n' || c == '\r' || c == '\t' || (c >= 0x20 && c != 0x7F)) {
                sb.append(c);
            } else {
                sb.append('.');
            }
        }
        return sb.toString();
    }

    private static String toHex(byte[] bytes, int maxLen) {
        StringBuilder sb = new StringBuilder(maxLen * 2);
        for (int i = 0; i < maxLen; i++) {
            sb.append(String.format("%02x", bytes[i] & 0xFF));
        }
        return sb.toString();
    }
}
