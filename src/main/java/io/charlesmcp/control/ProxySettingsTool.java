package io.charlesmcp.control;

import com.google.gson.JsonObject;
import io.charlesmcp.mcp.JsonRpcModels;
import io.charlesmcp.mcp.McpTool;
import io.charlesmcp.reflect.CharlesHandles;
import io.charlesmcp.reflect.ReflectUtil;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

/**
 * proxy_settings 工具：读写 HTTP Proxy、SOCKS5 Proxy、Recording、Throttling（含弱网预设）、
 * DNS、Access Control、External Proxies、External DNS、Web Interface Settings。
 * 全部通过 Lombok 真实字段名零硬编码读写，原地修改 ProxyConfiguration 后调用 reloadProxyConfigSafe()，绝不误开系统代理。
 */
public class ProxySettingsTool implements McpTool {

    private final CharlesHandles handles;

    public ProxySettingsTool(CharlesHandles handles) {
        this.handles = handles;
    }

    @Override
    public String name() {
        return "proxy_settings";
    }

    @Override
    public String description() {
        return "Read or update Charles proxy settings: HTTP proxy port/HTTP2/transparent, SOCKS5 proxy enable/port, Recording limits, Throttling (including 3g/4g/lte/edge/gprs/56k/adsl/fiber/wifi presets), DNS, Access Control IP ranges, External Proxies, External DNS, and Web Interface.";
    }

    @Override
    public JsonObject inputSchema() {
        return JsonRpcModels.schema()
                .strEnum("action", "Settings action",
                        "get", "set_http_proxy", "set_socks_proxy", "set_recording",
                        "set_throttling", "set_dns", "set_access_control",
                        "set_external_proxy", "set_external_dns", "set_web_interface")
                .strEnum("section", "Optional section filter for action=get",
                        "all", "http", "socks", "recording", "throttling", "dns",
                        "access_control", "external_proxy", "external_dns", "web_interface")
                .integer("port", "HTTP or SOCKS5 port")
                .bool("enabled", "Enable/disable flag for socks/external_proxy/external_dns/web_interface/throttling")
                .bool("dynamic_port", "Dynamic port allocation toggle")
                .bool("supports_h2", "Enable HTTP/2")
                .bool("transparent_proxy", "Enable transparent HTTP proxying")
                .arr("bypass_domains", "List of bypass domain strings", "string")
                .integer("memory_limit_mb", "Recording memory limit (MB)")
                .integer("max_transactions", "Recording max transactions")
                .integer("max_ws_messages", "Recording max WebSocket messages")
                .strEnum("preset", "Throttling network preset",
                        "56k", "gprs", "edge", "3g", "4g", "lte", "adsl", "wifi", "fiber")
                .number("bandwidth_down", "Throttling download bandwidth (kbps)")
                .number("bandwidth_up", "Throttling upload bandwidth (kbps)")
                .integer("utilisation_down", "Throttling download utilisation (%)")
                .integer("utilisation_up", "Throttling upload utilisation (%)")
                .integer("latency", "Throttling round-trip latency (ms)")
                .integer("reliability", "Throttling reliability (%)")
                .integer("mtu", "Throttling MTU (bytes)")
                .integer("stability", "Throttling stability (%)")
                .bool("prefer_ipv6", "DNS prefer IPv6 addresses")
                .bool("warn", "Access Control warn on new IP")
                .arr("ip_ranges", "Access Control CIDR IP ranges (e.g. ['0.0.0.0/0', '192.168.1.0/24'])", "string")
                .bool("always_bypass_localhost", "External proxy always bypass localhost")
                .str("resolver_address", "External DNS resolver IP address (e.g. 8.8.8.8)")
                .bool("selected_locations", "Use selected locations only")
                .bool("allow_anonymous", "Web Interface allow anonymous access")
                .bool("save", "Persist changes via saveConfig() (default false)")
                .required("action")
                .build();
    }

    @Override
    public Object execute(JsonObject args) throws Exception {
        String action = JsonRpcModels.optString(args, "action", "get").toLowerCase();
        boolean save = JsonRpcModels.optBool(args, "save", false);

        switch (action) {
            case "get": {
                String section = JsonRpcModels.optString(args, "section", "all").toLowerCase();
                return ControlSupport.ok("Proxy settings (" + section + ")", readSettings(section));
            }

            case "set_http_proxy": {
                Object proxyCfg = handles.getProxyConfiguration();
                Integer port = ControlSupport.optIntObj(args, "port");
                if (port != null) ReflectUtil.setLombokField(proxyCfg, "port", port);
                Boolean dyn = ControlSupport.optBooleanObj(args, "dynamic_port");
                if (dyn != null) ReflectUtil.setLombokField(proxyCfg, "dynamicHTTPPort", dyn);
                Boolean h2 = ControlSupport.optBooleanObj(args, "supports_h2");
                if (h2 != null) ReflectUtil.setLombokField(proxyCfg, "supportsH2", h2);
                Boolean tp = ControlSupport.optBooleanObj(args, "transparent_proxy");
                if (tp != null) ReflectUtil.setLombokField(proxyCfg, "transparentProxy", tp);
                String[] bypass = ControlSupport.parseStringArray(args, "bypass_domains");
                if (bypass != null) {
                    ReflectUtil.setLombokField(proxyCfg, "bypassDomains", new ArrayList<>(Arrays.asList(bypass)));
                }
                handles.reloadProxyConfigSafe();
                if (save) handles.saveConfig();
                return ControlSupport.ok("HTTP proxy settings updated", readHttpSettings());
            }

            case "set_socks_proxy": {
                Object proxyCfg = handles.getProxyConfiguration();
                Boolean enabled = ControlSupport.optBooleanObj(args, "enabled");
                if (enabled != null) ReflectUtil.setLombokField(proxyCfg, "enableSOCKSProxy", enabled);
                Integer port = ControlSupport.optIntObj(args, "port");
                if (port != null) ReflectUtil.setLombokField(proxyCfg, "SOCKSPort", port);
                Boolean dyn = ControlSupport.optBooleanObj(args, "dynamic_port");
                if (dyn != null) ReflectUtil.setLombokField(proxyCfg, "dynamicSOCKSPort", dyn);
                Boolean tp = ControlSupport.optBooleanObj(args, "transparent_proxy");
                if (tp != null) ReflectUtil.setLombokField(proxyCfg, "enableSOCKSTransparentHTTPProxying", tp);
                handles.reloadProxyConfigSafe();
                if (save) handles.saveConfig();
                return ControlSupport.ok("SOCKS5 proxy settings updated", readSocksSettings());
            }

            case "set_recording": {
                Object recCfg = handles.getRecordingConfiguration();
                Integer limit = ControlSupport.optIntObj(args, "memory_limit_mb");
                if (limit != null) ReflectUtil.setLombokField(recCfg, "limit", limit);
                Integer maxTx = ControlSupport.optIntObj(args, "max_transactions");
                if (maxTx != null) ReflectUtil.setLombokField(recCfg, "maxTransactions", maxTx);
                Integer maxWs = ControlSupport.optIntObj(args, "max_ws_messages");
                if (maxWs != null) ReflectUtil.setLombokField(recCfg, "maxWebSocketMessages", maxWs);
                if (save) handles.saveConfig();
                return ControlSupport.ok("Recording settings updated", readRecordingSettings());
            }

            case "set_throttling": {
                Object thrCfg = handles.getThrottlingConfiguration();
                String preset = JsonRpcModels.optString(args, "preset", null);
                if (preset != null) {
                    applyThrottlingPreset(thrCfg, preset.toLowerCase());
                }
                Double down = ControlSupport.optDoubleObj(args, "bandwidth_down");
                if (down != null) ReflectUtil.setLombokField(thrCfg, "bandwidthDown", down);
                Double up = ControlSupport.optDoubleObj(args, "bandwidth_up");
                if (up != null) ReflectUtil.setLombokField(thrCfg, "bandwidthUp", up);
                Integer utilDown = ControlSupport.optIntObj(args, "utilisation_down");
                if (utilDown != null) ReflectUtil.setLombokField(thrCfg, "utilisationDown", utilDown);
                Integer utilUp = ControlSupport.optIntObj(args, "utilisation_up");
                if (utilUp != null) ReflectUtil.setLombokField(thrCfg, "utilisationUp", utilUp);
                Integer latency = ControlSupport.optIntObj(args, "latency");
                if (latency != null) ReflectUtil.setLombokField(thrCfg, "latency", latency);
                Integer rel = ControlSupport.optIntObj(args, "reliability");
                if (rel != null) ReflectUtil.setLombokField(thrCfg, "reliability", rel);
                Integer mtu = ControlSupport.optIntObj(args, "mtu");
                if (mtu != null) ReflectUtil.setLombokField(thrCfg, "mtu", mtu);
                Integer stab = ControlSupport.optIntObj(args, "stability");
                if (stab != null) ReflectUtil.setLombokField(thrCfg, "stability", stab);

                Boolean enabled = ControlSupport.optBooleanObj(args, "enabled");
                if (enabled != null) {
                    handles.setThrottling(enabled);
                } else if (handles.isThrottling()) {
                    handles.reloadThrottlingConfig();
                }
                if (save) handles.saveConfig();
                return ControlSupport.ok("Throttling settings updated", readThrottlingSettings());
            }

            case "set_dns": {
                Object dnsCfg = handles.getDnsConfiguration();
                Boolean preferIpv6 = ControlSupport.optBooleanObj(args, "prefer_ipv6");
                if (preferIpv6 != null) ReflectUtil.setLombokField(dnsCfg, "preferIPv6addresses", preferIpv6);
                handles.reloadDnsConfig();
                if (save) handles.saveConfig();
                return ControlSupport.ok("DNS settings updated", readDnsSettings());
            }

            case "set_access_control": {
                Object acCfg = handles.getAccessControlConfiguration();
                Boolean warn = ControlSupport.optBooleanObj(args, "warn");
                if (warn != null) ReflectUtil.setLombokField(acCfg, "warn", warn);
                String[] ranges = ControlSupport.parseStringArray(args, "ip_ranges");
                if (ranges != null) {
                    Class<?> ipRangeClass = handles.requireCharlesClass("com.charlesproxy.lib.IPRange");
                    List<Object> list = new ArrayList<>();
                    for (String r : ranges) {
                        if (r != null && !r.trim().isEmpty()) {
                            list.add(ReflectUtil.newInstanceExact(ipRangeClass, new Class<?>[]{String.class}, r.trim()));
                        }
                    }
                    ReflectUtil.setLombokField(acCfg, "ipRanges", list);
                }
                handles.reloadAccessControlConfig();
                if (save) handles.saveConfig();
                return ControlSupport.ok("Access control settings updated", readAccessControlSettings());
            }

            case "set_external_proxy": {
                Object epCfg = handles.getExternalProxyConfiguration();
                Boolean enabled = ControlSupport.optBooleanObj(args, "enabled");
                if (enabled != null) ReflectUtil.setLombokField(epCfg, "enabled", enabled);
                Boolean bypassLocal = ControlSupport.optBooleanObj(args, "always_bypass_localhost");
                if (bypassLocal != null) ReflectUtil.setLombokField(epCfg, "alwaysBypassLocalhost", bypassLocal);
                String[] bypass = ControlSupport.parseStringArray(args, "bypass_domains");
                if (bypass != null) {
                    ReflectUtil.setLombokField(epCfg, "bypassDomains", new ArrayList<>(Arrays.asList(bypass)));
                }
                handles.reloadExternalProxyConfig();
                if (save) handles.saveConfig();
                return ControlSupport.ok("External proxy settings updated", readExternalProxySettings());
            }

            case "set_external_dns": {
                Object edCfg = handles.getExternalDnsConfiguration();
                Boolean enabled = ControlSupport.optBooleanObj(args, "enabled");
                if (enabled != null) ReflectUtil.setLombokField(edCfg, "enabled", enabled);
                Boolean selLoc = ControlSupport.optBooleanObj(args, "selected_locations");
                if (selLoc != null) ReflectUtil.setLombokField(edCfg, "selectedLocations", selLoc);
                String addr = JsonRpcModels.optString(args, "resolver_address", null);
                if (addr != null) ReflectUtil.setLombokField(edCfg, "externalResolverAddress", addr);
                handles.reloadExternalDnsConfig();
                if (save) handles.saveConfig();
                return ControlSupport.ok("External DNS settings updated", readExternalDnsSettings());
            }

            case "set_web_interface": {
                Object rcCfg = handles.getRemoteControlConfiguration();
                Boolean enabled = ControlSupport.optBooleanObj(args, "enabled");
                if (enabled != null) ReflectUtil.setLombokField(rcCfg, "enabled", enabled);
                Boolean anon = ControlSupport.optBooleanObj(args, "allow_anonymous");
                if (anon != null) ReflectUtil.setLombokField(rcCfg, "allowAnonymous", anon);
                if (save) handles.saveConfig();
                return ControlSupport.ok("Web interface settings updated", readWebInterfaceSettings());
            }

            default:
                return ControlSupport.error("Unknown action: " + action);
        }
    }

    private void applyThrottlingPreset(Object thrCfg, String preset) {
        double down;
        double up;
        int latency;
        int mtu = 1500;
        switch (preset) {
            case "56k":   down = 56;     up = 33;     latency = 200; mtu = 576; break;
            case "gprs":  down = 50;     up = 20;     latency = 500; break;
            case "edge":  down = 240;    up = 200;    latency = 400; break;
            case "3g":    down = 780;    up = 330;    latency = 100; break;
            case "4g":    down = 4096;   up = 3072;   latency = 60;  break;
            case "lte":   down = 12288;  up = 12288;  latency = 40;  break;
            case "adsl":  down = 8192;   up = 1024;   latency = 50;  break;
            case "wifi":  down = 30720;  up = 15360;  latency = 10;  break;
            case "fiber": down = 102400; up = 102400; latency = 5;   break;
            default:
                throw new IllegalArgumentException("Unknown throttling preset: " + preset);
        }
        ReflectUtil.setLombokField(thrCfg, "bandwidthDown", down);
        ReflectUtil.setLombokField(thrCfg, "bandwidthUp", up);
        ReflectUtil.setLombokField(thrCfg, "utilisationDown", 100);
        ReflectUtil.setLombokField(thrCfg, "utilisationUp", 100);
        ReflectUtil.setLombokField(thrCfg, "latency", latency);
        ReflectUtil.setLombokField(thrCfg, "reliability", 100);
        ReflectUtil.setLombokField(thrCfg, "mtu", mtu);
        ReflectUtil.setLombokField(thrCfg, "stability", 100);
    }

    private JsonObject readSettings(String section) {
        if (!"all".equals(section)) {
            switch (section) {
                case "http": return readHttpSettings();
                case "socks": return readSocksSettings();
                case "recording": return readRecordingSettings();
                case "throttling": return readThrottlingSettings();
                case "dns": return readDnsSettings();
                case "access_control": return readAccessControlSettings();
                case "external_proxy": return readExternalProxySettings();
                case "external_dns": return readExternalDnsSettings();
                case "web_interface": return readWebInterfaceSettings();
                default: break;
            }
        }
        JsonObject all = new JsonObject();
        all.add("http", readHttpSettings());
        all.add("socks", readSocksSettings());
        all.add("recording", readRecordingSettings());
        all.add("throttling", readThrottlingSettings());
        all.add("dns", readDnsSettings());
        all.add("access_control", readAccessControlSettings());
        all.add("external_proxy", readExternalProxySettings());
        all.add("external_dns", readExternalDnsSettings());
        all.add("web_interface", readWebInterfaceSettings());
        return all;
    }

    private JsonObject readHttpSettings() {
        Object proxyCfg = handles.getProxyConfiguration();
        JsonObject obj = new JsonObject();
        obj.addProperty("configuredPort", ((Number) ReflectUtil.getLombokField(proxyCfg, "port")).intValue());
        obj.addProperty("activePort", handles.getHttpProxyPort());
        obj.addProperty("dynamicPort", Boolean.TRUE.equals(ReflectUtil.getLombokField(proxyCfg, "dynamicHTTPPort")));
        obj.addProperty("supportsH2", Boolean.TRUE.equals(ReflectUtil.getLombokField(proxyCfg, "supportsH2")));
        obj.addProperty("transparentProxy", Boolean.TRUE.equals(ReflectUtil.getLombokField(proxyCfg, "transparentProxy")));
        Object bypass = ReflectUtil.getLombokField(proxyCfg, "bypassDomains");
        if (bypass instanceof Iterable) {
            obj.add("bypassDomains", ControlSupport.toStringArray((Iterable<?>) bypass));
        }
        return obj;
    }

    private JsonObject readSocksSettings() {
        Object proxyCfg = handles.getProxyConfiguration();
        JsonObject obj = new JsonObject();
        obj.addProperty("enabled", Boolean.TRUE.equals(ReflectUtil.getLombokField(proxyCfg, "enableSOCKSProxy")));
        obj.addProperty("configuredPort", ((Number) ReflectUtil.getLombokField(proxyCfg, "SOCKSPort")).intValue());
        obj.addProperty("activePort", handles.getSocksProxyPort());
        obj.addProperty("dynamicPort", Boolean.TRUE.equals(ReflectUtil.getLombokField(proxyCfg, "dynamicSOCKSPort")));
        obj.addProperty("transparentHttpProxying", Boolean.TRUE.equals(ReflectUtil.getLombokField(proxyCfg, "enableSOCKSTransparentHTTPProxying")));
        return obj;
    }

    private JsonObject readRecordingSettings() {
        Object recCfg = handles.getRecordingConfiguration();
        JsonObject obj = new JsonObject();
        obj.addProperty("memoryLimitMb", ((Number) ReflectUtil.getLombokField(recCfg, "limit")).intValue());
        obj.addProperty("maxTransactions", ((Number) ReflectUtil.getLombokField(recCfg, "maxTransactions")).intValue());
        obj.addProperty("maxWebSocketMessages", ((Number) ReflectUtil.getLombokField(recCfg, "maxWebSocketMessages")).intValue());
        return obj;
    }

    private JsonObject readThrottlingSettings() {
        Object thrCfg = handles.getThrottlingConfiguration();
        JsonObject obj = new JsonObject();
        obj.addProperty("active", handles.isThrottling());
        obj.addProperty("bandwidthDownKbps", ((Number) ReflectUtil.getLombokField(thrCfg, "bandwidthDown")).doubleValue());
        obj.addProperty("bandwidthUpKbps", ((Number) ReflectUtil.getLombokField(thrCfg, "bandwidthUp")).doubleValue());
        obj.addProperty("utilisationDown", ((Number) ReflectUtil.getLombokField(thrCfg, "utilisationDown")).intValue());
        obj.addProperty("utilisationUp", ((Number) ReflectUtil.getLombokField(thrCfg, "utilisationUp")).intValue());
        obj.addProperty("latencyMs", ((Number) ReflectUtil.getLombokField(thrCfg, "latency")).intValue());
        obj.addProperty("reliability", ((Number) ReflectUtil.getLombokField(thrCfg, "reliability")).intValue());
        obj.addProperty("mtu", ((Number) ReflectUtil.getLombokField(thrCfg, "mtu")).intValue());
        obj.addProperty("stability", ((Number) ReflectUtil.getLombokField(thrCfg, "stability")).intValue());
        obj.addProperty("selectedHostsOnly", Boolean.TRUE.equals(ReflectUtil.getLombokField(thrCfg, "selectedHosts")));
        return obj;
    }

    private JsonObject readDnsSettings() {
        Object dnsCfg = handles.getDnsConfiguration();
        JsonObject obj = new JsonObject();
        obj.addProperty("preferIPv6", Boolean.TRUE.equals(ReflectUtil.getLombokField(dnsCfg, "preferIPv6addresses")));
        return obj;
    }

    private JsonObject readAccessControlSettings() {
        Object acCfg = handles.getAccessControlConfiguration();
        JsonObject obj = new JsonObject();
        obj.addProperty("warn", Boolean.TRUE.equals(ReflectUtil.getLombokField(acCfg, "warn")));
        Object ranges = ReflectUtil.getLombokField(acCfg, "ipRanges");
        if (ranges instanceof Iterable) {
            obj.add("ipRanges", ControlSupport.toStringArray((Iterable<?>) ranges));
        }
        return obj;
    }

    private JsonObject readExternalProxySettings() {
        Object epCfg = handles.getExternalProxyConfiguration();
        JsonObject obj = new JsonObject();
        obj.addProperty("enabled", Boolean.TRUE.equals(ReflectUtil.getLombokField(epCfg, "enabled")));
        obj.addProperty("alwaysBypassLocalhost", Boolean.TRUE.equals(ReflectUtil.getLombokField(epCfg, "alwaysBypassLocalhost")));
        Object bypass = ReflectUtil.getLombokField(epCfg, "bypassDomains");
        if (bypass instanceof Iterable) {
            obj.add("bypassDomains", ControlSupport.toStringArray((Iterable<?>) bypass));
        }
        Object map = ReflectUtil.getFieldByTypeIndex(epCfg, Map.class, 0);
        if (map instanceof Map) {
            JsonObject proxies = new JsonObject();
            for (Map.Entry<?, ?> e : ((Map<?, ?>) map).entrySet()) {
                proxies.addProperty(String.valueOf(e.getKey()), e.getValue() != null ? e.getValue().toString() : null);
            }
            obj.add("configurations", proxies);
        }
        return obj;
    }

    private JsonObject readExternalDnsSettings() {
        Object edCfg = handles.getExternalDnsConfiguration();
        JsonObject obj = new JsonObject();
        obj.addProperty("enabled", Boolean.TRUE.equals(ReflectUtil.getLombokField(edCfg, "enabled")));
        obj.addProperty("selectedLocations", Boolean.TRUE.equals(ReflectUtil.getLombokField(edCfg, "selectedLocations")));
        Object addr = ReflectUtil.getLombokField(edCfg, "externalResolverAddress");
        if (addr != null) obj.addProperty("resolverAddress", String.valueOf(addr));
        return obj;
    }

    private JsonObject readWebInterfaceSettings() {
        Object rcCfg = handles.getRemoteControlConfiguration();
        JsonObject obj = new JsonObject();
        obj.addProperty("enabled", Boolean.TRUE.equals(ReflectUtil.getLombokField(rcCfg, "enabled")));
        obj.addProperty("allowAnonymous", Boolean.TRUE.equals(ReflectUtil.getLombokField(rcCfg, "allowAnonymous")));
        return obj;
    }
}
