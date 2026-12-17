package io.charlesmcp.control;

import com.google.gson.JsonObject;
import io.charlesmcp.mcp.JsonRpcModels;
import io.charlesmcp.mcp.McpTool;
import io.charlesmcp.reflect.CharlesHandles;
import io.charlesmcp.reflect.ReflectUtil;

/**
 * proxy_control 工具：查询 Charles 总状态，开关 Recording / SSL Proxying / Throttling / Breakpoints /
 * 跨平台 System Proxy（macOS & Windows，受保护，开启需显式 confirm_system_proxy=true；保留 set_macos_proxy 兼容）。
 */
public class ProxyControlTool implements McpTool {

    private final CharlesHandles handles;

    public ProxyControlTool(CharlesHandles handles) {
        this.handles = handles;
    }

    @Override
    public String name() {
        return "proxy_control";
    }

    @Override
    public String description() {
        return "Query Charles runtime status and toggle Recording, SSL Proxying, Throttling, Breakpoints, or System Proxy (macOS/Windows; enabling requires confirm_system_proxy=true or confirm_macos_proxy=true).";
    }

    @Override
    public JsonObject inputSchema() {
        return JsonRpcModels.schema()
                .strEnum("action", "Control action",
                        "status", "set_recording", "set_ssl_proxying", "set_throttling",
                        "set_breakpoints", "set_system_proxy", "set_macos_proxy", "save_config")
                .bool("enabled", "Target boolean state for set_* actions")
                .bool("confirm_system_proxy", "Must be true to enable OS system proxy (macOS/Windows) for safety")
                .bool("confirm_macos_proxy", "Backward-compatible alias for confirm_system_proxy on macOS")
                .bool("save", "Whether to persist changes via saveConfig() (default false)")
                .required("action")
                .build();
    }

    @Override
    public Object execute(JsonObject args) throws Exception {
        String action = JsonRpcModels.optString(args, "action", "status").toLowerCase();
        boolean save = JsonRpcModels.optBool(args, "save", false);

        switch (action) {
            case "status":
                return ControlSupport.ok("Charles runtime status", buildStatus());

            case "set_recording": {
                Boolean enabled = ControlSupport.optBooleanObj(args, "enabled");
                if (enabled == null) return ControlSupport.error("Missing required boolean parameter: enabled");
                handles.setRecording(enabled);
                if (save) handles.saveConfig();
                return ControlSupport.ok("Recording " + (enabled ? "enabled" : "disabled"), buildStatus());
            }

            case "set_ssl_proxying": {
                Boolean enabled = ControlSupport.optBooleanObj(args, "enabled");
                if (enabled == null) return ControlSupport.error("Missing required boolean parameter: enabled");
                Object proxyCfg = handles.getProxyConfiguration();
                ReflectUtil.setLombokField(proxyCfg, "decryptSSL", enabled);
                handles.reloadProxyConfigSafe();
                if (save) handles.saveConfig();
                return ControlSupport.ok("SSL Proxying " + (enabled ? "enabled" : "disabled"), buildStatus());
            }

            case "set_throttling": {
                Boolean enabled = ControlSupport.optBooleanObj(args, "enabled");
                if (enabled == null) return ControlSupport.error("Missing required boolean parameter: enabled");
                handles.setThrottling(enabled);
                if (save) handles.saveConfig();
                return ControlSupport.ok("Throttling " + (enabled ? "enabled" : "disabled"), buildStatus());
            }

            case "set_breakpoints": {
                Boolean enabled = ControlSupport.optBooleanObj(args, "enabled");
                if (enabled == null) return ControlSupport.error("Missing required boolean parameter: enabled");
                Object bpTool = handles.getToolByClassName("com.charlesproxy.tools.breakpoints.BreakpointsTool");
                handles.setToolActive(bpTool, enabled);
                if (save) handles.saveConfig();
                return ControlSupport.ok("Breakpoints " + (enabled ? "enabled" : "disabled"), buildStatus());
            }

            case "set_system_proxy": {
                Boolean enabled = ControlSupport.optBooleanObj(args, "enabled");
                if (enabled == null) return ControlSupport.error("Missing required boolean parameter: enabled");
                if (!handles.isMacOs() && !handles.isWindows()) {
                    return ControlSupport.error(
                            "System proxy control is not supported on OS: " + handles.getOsFamily()
                                    + ". Configure HTTP_PROXY/HTTPS_PROXY or application proxy settings manually.");
                }
                if (enabled) {
                    boolean confirmed = JsonRpcModels.optBool(args, "confirm_system_proxy", false)
                            || JsonRpcModels.optBool(args, "confirm_macos_proxy", false);
                    if (!confirmed) {
                        return ControlSupport.error(
                                "Security restriction: enabling OS system proxy (" + handles.getOsFamily()
                                        + ") is blocked by default to avoid hijacking host traffic. "
                                        + "Pass confirm_system_proxy=true explicitly if you intend to enable system proxy.");
                    }
                    handles.enableSystemProxyExplicitlyConfirmed();
                    return ControlSupport.ok("System Proxy (" + handles.getOsFamily() + ") enabled (explicitly confirmed)", buildStatus());
                } else {
                    handles.disableSystemProxy();
                    return ControlSupport.ok("System Proxy (" + handles.getOsFamily() + ") disabled", buildStatus());
                }
            }

            case "set_macos_proxy": {
                Boolean enabled = ControlSupport.optBooleanObj(args, "enabled");
                if (enabled == null) return ControlSupport.error("Missing required boolean parameter: enabled");
                if (!handles.isMacOs()) {
                    return ControlSupport.error("set_macos_proxy is only applicable on macOS (current OS: "
                            + handles.getOsFamily() + "). Use set_system_proxy instead.");
                }
                if (enabled) {
                    boolean confirmed = JsonRpcModels.optBool(args, "confirm_macos_proxy", false)
                            || JsonRpcModels.optBool(args, "confirm_system_proxy", false);
                    if (!confirmed) {
                        return ControlSupport.error(
                                "Security restriction: enabling macOS system proxy is blocked by default to avoid hijacking host traffic. "
                                        + "Pass confirm_macos_proxy=true explicitly if you intend to enable macOS Proxy.");
                    }
                    handles.enableMacOsProxyExplicitlyConfirmed();
                    return ControlSupport.ok("macOS Proxy enabled (explicitly confirmed)", buildStatus());
                } else {
                    handles.disableMacOsProxy();
                    return ControlSupport.ok("macOS Proxy disabled", buildStatus());
                }
            }

            case "save_config": {
                handles.saveConfig();
                return ControlSupport.ok("Configuration saved to disk");
            }

            default:
                return ControlSupport.error("Unknown action: " + action);
        }
    }

    private JsonObject buildStatus() {
        JsonObject data = new JsonObject();
        data.addProperty("os", handles.getOsFamily());
        data.addProperty("charlesVersion", handles.getVersionName());
        data.addProperty("charlesRootPackage", handles.getRootPackage());
        data.addProperty("proxyRunning", handles.isProxyRunning());
        data.addProperty("httpProxyPort", handles.getHttpProxyPort());
        data.addProperty("socksProxyPort", handles.getSocksProxyPort());
        data.addProperty("recording", handles.isRecording());
        data.addProperty("throttling", handles.isThrottling());

        // 跨平台系统代理状态
        data.addProperty("systemProxyEnabled", handles.isSystemProxyEnabled());
        data.addProperty("systemProxyEnableAtStartup", handles.isSystemProxyEnableAtStartup());
        // 向后兼容字段
        data.addProperty("macOsProxyEnabled", handles.isMacOsProxyEnabled());
        data.addProperty("macOsProxyEnableAtStartup", handles.isMacOsProxyEnableAtStartup());

        try {
            Object proxyCfg = handles.getProxyConfiguration();
            boolean sslEnabled = Boolean.TRUE.equals(ReflectUtil.getLombokField(proxyCfg, "decryptSSL"));
            boolean socksEnabled = Boolean.TRUE.equals(ReflectUtil.getLombokField(proxyCfg, "enableSOCKSProxy"));
            boolean http2Enabled = Boolean.TRUE.equals(ReflectUtil.getLombokField(proxyCfg, "supportsH2"));
            data.addProperty("sslProxyingEnabled", sslEnabled);
            data.addProperty("socksProxyConfigured", socksEnabled);
            data.addProperty("http2Enabled", http2Enabled);
        } catch (Throwable ignored) {
        }

        try {
            Object bpTool = handles.getToolByClassName("com.charlesproxy.tools.breakpoints.BreakpointsTool");
            data.addProperty("breakpointsEnabled", handles.isToolActive(bpTool));
        } catch (Throwable ignored) {
        }

        data.addProperty("aiBreakpointInterceptEnabled", AiBreakpointQueue.getInstance().isInterceptEnabled());
        data.addProperty("aiBreakpointPausedCount", AiBreakpointQueue.getInstance().pausedCount());
        data.addProperty("currentProfile", handles.getCurrentProfile());
        return data;
    }
}
