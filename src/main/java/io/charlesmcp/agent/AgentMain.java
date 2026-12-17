package io.charlesmcp.agent;

import java.lang.instrument.Instrumentation;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.LogManager;

/**
 * Charles Native MCP 零侵入注入入口。
 *
 * 支持三种触发方式：
 * 1. -Djava.util.logging.config.class=io.charlesmcp.agent.AgentMain（推荐，兼容 Charles 5.2.2 内置精简 JRE 25）
 * 2. -javaagent:/path/to/charles-mcp-agent.jar（兼容完整 JDK 25）
 * 3. main() 包装启动（开发/调试）
 */
public class AgentMain {

    private static final AtomicBoolean STARTED = new AtomicBoolean(false);

    /**
     * 当作为 java.util.logging.config.class 被 LogManager 实例化时自动调用。
     */
    public AgentMain() {
        // 清除属性避免影响 Charles 自身日志重置，然后异步启动 MCP 服务
        try {
            System.clearProperty("java.util.logging.config.class");
        } catch (Throwable ignored) {
        }
        bootstrapAsync("jul-config-class");
    }

    /**
     * 标准 Java Agent 入口（完整 JDK 支持 -javaagent 时使用）。
     */
    public static void premain(String agentArgs, Instrumentation inst) {
        bootstrapAsync("premain");
    }

    public static void agentmain(String agentArgs, Instrumentation inst) {
        bootstrapAsync("agentmain");
    }

    public static void bootstrapAsync(String trigger) {
        if (!STARTED.compareAndSet(false, true)) {
            return;
        }
        Thread t = new Thread(() -> {
            try {
                CharlesBridgeBootstrap.getInstance().start(trigger);
            } catch (Throwable ex) {
                System.err.println("[CharlesMCP] Failed to start bootstrap (" + trigger + "): " + ex);
                ex.printStackTrace(System.err);
            }
        }, "charles-mcp-bootstrap");
        t.setDaemon(true);
        t.start();
    }

    /**
     * 独立测试启动入口（无需 Charles，可用于验证 MCP HTTP Server 协议与基础工具）。
     */
    public static void main(String[] args) throws Exception {
        CharlesBridgeBootstrap.getInstance().start("standalone-main");
        System.out.println("[CharlesMCP] Standalone mode running on port "
                + CharlesBridgeBootstrap.getInstance().getPort() + ". Press Ctrl+C to stop.");
        Thread.sleep(Long.MAX_VALUE);
    }

    @SuppressWarnings("unused")
    private static void keepLogManagerRef() {
        LogManager.getLogManager();
    }
}
