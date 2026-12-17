package io.charlesmcp.control;

import com.google.gson.JsonObject;
import io.charlesmcp.agent.CharlesBridgeBootstrap;
import io.charlesmcp.mcp.JsonRpcModels;
import io.charlesmcp.mcp.McpTool;
import io.charlesmcp.reflect.CharlesHandles;
import io.charlesmcp.reflect.ReflectUtil;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.util.List;

/**
 * session_manage 工具：New / Clear / Open / Save / Import / Export Session（支持 .chls / .chlsj / .har / .chlsx）。
 */
public class SessionManageTool implements McpTool {

    private final CharlesHandles handles;

    public SessionManageTool(CharlesHandles handles) {
        this.handles = handles;
    }

    @Override
    public String name() {
        return "session_manage";
    }

    @Override
    public String description() {
        return "Manage Charles recording sessions: info, new, clear, open/import, save (.chls), and export (.chls / .chlsj / .har / .chlsx).";
    }

    @Override
    public JsonObject inputSchema() {
        return JsonRpcModels.schema()
                .strEnum("action", "Session action",
                        "info", "new", "clear", "open", "import", "save", "export")
                .str("path", "File path for open/import/save/export")
                .strEnum("format", "Export format (auto-detected from path extension if omitted)",
                        "chls", "chlsj", "har", "chlsx")
                .bool("start_recording", "For action=new/open, whether to set as active recording session (default true)")
                .required("action")
                .build();
    }

    @Override
    public Object execute(JsonObject args) throws Exception {
        String action = ControlSupport.requireString(args, "action").toLowerCase();

        switch (action) {
            case "info":
                return ControlSupport.ok("Current session info", buildSessionInfo());

            case "new": {
                boolean startRec = JsonRpcModels.optBool(args, "start_recording", true);
                Object newSession = handles.newSession();
                if (startRec && newSession != null) {
                    handles.setRecordingSession(newSession);
                }
                return ControlSupport.ok("Created new Charles session", buildSessionInfo());
            }

            case "clear": {
                Object session = handles.getRecordingSession();
                if (session == null) {
                    return ControlSupport.error("No active recording session to clear");
                }
                handles.clearSession(session);
                return ControlSupport.ok("Cleared current recording session", buildSessionInfo());
            }

            case "open":
            case "import": {
                String path = ControlSupport.requireString(args, "path");
                File f = new File(path);
                if (!f.exists() || !f.isFile()) {
                    return ControlSupport.error("Session file does not exist: " + path);
                }
                Object opened = handles.openSessionFile(f);
                boolean startRec = JsonRpcModels.optBool(args, "start_recording", false);
                if (startRec && opened != null) {
                    handles.setRecordingSession(opened);
                }
                Object sessionForImport = opened != null ? opened : handles.getRecordingSession();
                int importedCount = 0;
                String importError = null;
                if (sessionForImport != null) {
                    try {
                        importedCount = CharlesBridgeBootstrap.getInstance()
                                .getTrafficStore()
                                .importFromCharlesSession(sessionForImport);
                    } catch (Throwable t) {
                        importError = t.getClass().getSimpleName() + ": " + t.getMessage();
                        System.err.println("[CharlesMCP] importFromCharlesSession failed: " + t);
                    }
                }
                JsonObject info = buildSessionInfo();
                info.addProperty("openedFile", f.getAbsolutePath());
                info.addProperty("importedTransactions", importedCount);
                if (importError != null) {
                    info.addProperty("importError", importError);
                }
                return ControlSupport.ok("Opened session file: " + f.getName()
                        + " (imported " + importedCount + " transactions to TrafficStore)", info);
            }

            case "save": {
                String path = ControlSupport.requireString(args, "path");
                Object session = handles.getRecordingSession();
                if (session == null) {
                    return ControlSupport.error("No active recording session to save");
                }
                File dest = new File(path);
                if (dest.getParentFile() != null) dest.getParentFile().mkdirs();
                boolean ok = handles.saveSessionFile(session, dest);
                if (!ok) {
                    return ControlSupport.error("FileManager failed to save session to: " + path);
                }
                JsonObject res = buildSessionInfo();
                res.addProperty("savedPath", dest.getAbsolutePath());
                res.addProperty("bytes", dest.length());
                return ControlSupport.ok("Saved session to " + dest.getAbsolutePath(), res);
            }

            case "export": {
                String path = ControlSupport.requireString(args, "path");
                Object session = handles.getRecordingSession();
                if (session == null) {
                    return ControlSupport.error("No active recording session to export");
                }
                String format = JsonRpcModels.optString(args, "format", null);
                if (format == null || format.trim().isEmpty()) {
                    format = inferFormatFromPath(path);
                } else {
                    format = format.trim().toLowerCase();
                }

                File dest = new File(path);
                if (dest.getParentFile() != null) dest.getParentFile().mkdirs();

                try (FileOutputStream fos = new FileOutputStream(dest)) {
                    handles.exportSession(session, format, fos);
                    fos.flush();
                }

                JsonObject res = buildSessionInfo();
                res.addProperty("exportedPath", dest.getAbsolutePath());
                res.addProperty("format", format);
                res.addProperty("bytes", dest.length());
                return ControlSupport.ok("Exported session as " + format, res);
            }

            default:
                return ControlSupport.error("Unknown action: " + action);
        }
    }

    private String inferFormatFromPath(String path) {
        String lower = path.toLowerCase();
        if (lower.endsWith(".chlsj") || lower.endsWith(".json")) return "chlsj";
        if (lower.endsWith(".har")) return "har";
        if (lower.endsWith(".chlsx") || lower.endsWith(".xml")) return "chlsx";
        return "chls";
    }

    private JsonObject buildSessionInfo() {
        JsonObject info = new JsonObject();
        Object session = handles.getRecordingSession();
        info.addProperty("recording", session != null);
        if (session != null) {
            info.addProperty("sessionClass", session.getClass().getName());
            info.addProperty("rootNodeCount", handles.getSessionRootNodeCount(session));
        }
        return info;
    }
}
