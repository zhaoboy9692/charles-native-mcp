package io.charlesmcp.control;

import io.charlesmcp.mcp.McpToolRegistry;
import io.charlesmcp.reflect.CharlesHandles;

/**
 * 统一注册全部 10 个 Charles 控制与规则引擎 MCP 工具。
 */
public final class ControlToolsRegistrar {

    private ControlToolsRegistrar() {
    }

    public static void registerAll(McpToolRegistry registry, CharlesHandles handles) {
        if (registry == null) {
            throw new IllegalArgumentException("McpToolRegistry must not be null");
        }
        if (handles == null) {
            throw new IllegalArgumentException("CharlesHandles must not be null");
        }

        registry.register(new ProxyControlTool(handles));
        registry.register(new SslProxyingTool(handles));
        registry.register(new ProxySettingsTool(handles));
        registry.register(new RuleMapTool(handles));
        registry.register(new RuleRewriteTool(handles));
        registry.register(new RuleFilterTool(handles));
        registry.register(new RuleForwardTool(handles));
        registry.register(new BreakpointManageTool(handles));
        registry.register(new SessionManageTool(handles));
        registry.register(new ProfileManageTool(handles));

        // 启动安全兜底：立即将 macOS & Windows 的 enableAtStartup 置为 false 并关闭当前 OS 系统代理，
        // 并在启动后前 5 秒内做多次异步兜底检查
        enforceStartupSystemProxyGuard(handles);
    }

    private static void enforceStartupSystemProxyGuard(CharlesHandles handles) {
        try {
            boolean disabled = handles.enforceSystemProxyDisabledOnStartup();
            if (disabled) {
                System.err.println("[CharlesMCP] Startup guard disabled system proxy (" + handles.getOsFamily()
                        + ") and cleared enableAtStartup.");
            }
        } catch (Throwable ignored) {
        }
        if (!handles.isMacOs() && !handles.isWindows()) {
            return;
        }
        Thread guard = new Thread(() -> {
            long[] delaysMs = new long[]{500L, 1000L, 1500L, 2000L};
            boolean savedOnce = false;
            for (long delay : delaysMs) {
                try {
                    Thread.sleep(delay);
                } catch (InterruptedException e) {
                    return;
                }
                if (handles.isSystemProxyExplicitlyConfirmed()) {
                    return;
                }
                try {
                    boolean changed = handles.enforceSystemProxyDisabledOnStartup();
                    if (changed) {
                        System.err.println("[CharlesMCP] Startup delayed guard disabled system proxy ("
                                + handles.getOsFamily() + ", enableAtStartup=false).");
                        if (!savedOnce) {
                            savedOnce = true;
                            try {
                                handles.saveConfig();
                            } catch (Throwable ignored) {
                            }
                        }
                    }
                } catch (Throwable ignored) {
                }
            }
        }, "charles-mcp-system-proxy-guard");
        guard.setDaemon(true);
        guard.start();
    }
}
