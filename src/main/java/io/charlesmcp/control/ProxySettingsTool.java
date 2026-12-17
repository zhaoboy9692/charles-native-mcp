package io.charlesmcp.control;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import io.charlesmcp.mcp.JsonRpcModels;
import io.charlesmcp.mcp.McpTool;
import io.charlesmcp.reflect.CharlesHandles;
import io.charlesmcp.reflect.ReflectUtil;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

/**
 * proxy_settings 工具：读写 HTTP Proxy、SOCKS5 Proxy（含自定义透明 HTTP 端口）、
 * Recording（含 Include/Exclude 过滤列表）、Throttling（含弱网预设、Selected Hosts 及丢包/抖动参数）、
 * DNS、Access Control（含单条 add_ip/remove_ip）、External Proxies（含 http/https/socks 上游节点 CRUD）、
 * External DNS、Web Interface Settings。
 * 全部通过 Lombok 真实字段名与类型特征零硬编码读写，绝不误开系统代理。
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
        return "Read or update Charles proxy settings: HTTP proxy, SOCKS5 proxy (with transparent HTTP ports), Recording (with record_hosts/ignore_hosts), Throttling (presets, selected hosts, reliability/quality), DNS, Access Control (ip_ranges/add_ip/remove_ip), External Proxies (http/https/socks upstream host:port/auth), External DNS, and Web Interface.";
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
                .integer("port", "HTTP or SOCKS5 port (or upstream proxy port when used with protocol)")
                .bool("enabled", "Enable/disable flag for socks/external_proxy/external_dns/web_interface/throttling")
                .bool("dynamic_port", "Dynamic port allocation toggle")
                .bool("supports_h2", "Enable HTTP/2")
                .bool("transparent_proxy", "Enable transparent HTTP proxying")
                .bool("include_default_http_ports", "SOCKS5 transparent HTTP proxying default ports (80,443,8080,8443)")
                .arr("http_ports", "SOCKS5 custom transparent HTTP ports (e.g. [8000, 8880] or ['8000', '9000-9010'])", "string")
                .arr("bypass_domains", "List of bypass domain strings", "string")
                .integer("memory_limit_mb", "Recording memory limit (MB)")
                .integer("max_transactions", "Recording max transactions")
                .integer("max_ws_messages", "Recording max WebSocket messages")
                .arr("record_hosts", "Recording Include locations [{protocol, host, port, path, query, enabled}]", "object")
                .arr("ignore_hosts", "Recording Exclude locations [{protocol, host, port, path, query, enabled}]", "object")
                .strEnum("preset", "Throttling network preset",
                        "56k", "gprs", "edge", "3g", "4g", "lte", "adsl", "wifi", "fiber")
                .number("bandwidth_down", "Throttling download bandwidth (kbps)")
                .number("bandwidth_up", "Throttling upload bandwidth (kbps)")
                .integer("utilisation_down", "Throttling download utilisation (%)")
                .integer("utilisation_up", "Throttling upload utilisation (%)")
                .integer("latency", "Throttling round-trip latency (ms)")
                .integer("reliability", "Throttling reliability (%)")
                .integer("reliability_blocksize", "Throttling reliability block size (bytes)")
                .integer("mtu", "Throttling MTU (bytes)")
                .integer("stability", "Throttling stability (%)")
                .integer("low_quality", "Throttling low quality (%)")
                .integer("high_quality", "Throttling high quality (%)")
                .bool("selected_hosts_only", "Throttling apply only to selected hosts")
                .arr("hosts", "Throttling selected hosts [{protocol, host, port, path, query, enabled}]", "object")
                .bool("prefer_ipv6", "DNS prefer IPv6 addresses")
                .bool("warn", "Access Control warn on new IP")
                .arr("ip_ranges", "Access Control full CIDR IP ranges list (replaces all)", "string")
                .str("add_ip", "Add a single CIDR IP range to Access Control (e.g. 192.168.1.0/24)")
                .str("remove_ip", "Remove a matching CIDR IP range from Access Control")
                .bool("always_bypass_localhost", "External proxy always bypass localhost")
                .obj("proxies", "External proxy per-protocol config map: {http/https/socks: {enabled, host, port, requires_auth, username, password, domain}}")
                .strEnum("protocol", "Shorthand protocol for set_external_proxy: http, https, or socks", "http", "https", "socks")
                .str("host", "Upstream external proxy host (used with protocol)")
                .bool("proxy_enabled", "Enable specific upstream protocol proxy (used with protocol)")
                .bool("requires_auth", "External proxy requires authentication (used with protocol)")
                .str("username", "External proxy username (used with protocol)")
                .str("password", "External proxy password (used with protocol)")
                .str("domain", "External proxy NTLM domain (used with protocol)")
                .str("resolver_address", "External DNS resolver IP address (e.g. 8.8.8.8)")
                .bool("selected_locations", "Use selected locations only")
                .bool("allow_anonymous", "Web Interface allow anonymous access")
                .bool("save", "Persist changes via saveConfig() (default false)")
                .required("action")
                .build();
    }

    @Override
    @SuppressWarnings("unchecked")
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
                Boolean defPorts = ControlSupport.optBooleanObj(args, "include_default_http_ports");
                if (defPorts != null) {
                    ReflectUtil.setLombokField(proxyCfg, "defaultSOCKSTransparentHTTPProxyPorts", defPorts);
                }
                JsonArray httpPortsArr = JsonRpcModels.optArray(args, "http_ports");
                if (httpPortsArr != null) {
                    List<Integer> singlePorts = new ArrayList<>();
                    List<Integer> rangePorts = new ArrayList<>();
                    for (JsonElement el : httpPortsArr) {
                        if (el.isJsonNull()) continue;
                        String s = el.getAsString().trim();
                        if (s.contains("-")) {
                            String[] parts = s.split("-", 2);
                            int a = Integer.parseInt(parts[0].trim());
                            int b = Integer.parseInt(parts[1].trim());
                            rangePorts.add(a);
                            rangePorts.add(b);
                        } else if (!s.isEmpty()) {
                            singlePorts.add(Integer.parseInt(s));
                        }
                    }
                    ReflectUtil.setLombokField(proxyCfg, "socksTransparentHTTPProxyPorts", toIntArray(singlePorts));
                    ReflectUtil.setLombokField(proxyCfg, "socksTransparentHTTPProxyPortRanges", toIntArray(rangePorts));
                }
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

                JsonArray recordHosts = JsonRpcModels.optArray(args, "record_hosts");
                if (recordHosts != null) {
                    Object wmbi = ReflectUtil.getLombokField(recCfg, "recordHosts");
                    if (wmbi == null) {
                        wmbi = handles.newWmbI();
                        ReflectUtil.setLombokField(recCfg, "recordHosts", wmbi);
                    }
                    replaceWmbiEntries(wmbi, recordHosts);
                }
                JsonArray ignoreHosts = JsonRpcModels.optArray(args, "ignore_hosts");
                if (ignoreHosts != null) {
                    Object wmbi = ReflectUtil.getLombokField(recCfg, "ignoreHosts");
                    if (wmbi == null) {
                        wmbi = handles.newWmbI();
                        ReflectUtil.setLombokField(recCfg, "ignoreHosts", wmbi);
                    }
                    replaceWmbiEntries(wmbi, ignoreHosts);
                }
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
                Integer relBlock = ControlSupport.optIntObj(args, "reliability_blocksize");
                if (relBlock != null) ReflectUtil.setLombokField(thrCfg, "reliabilityBlocksize", relBlock);
                Integer mtu = ControlSupport.optIntObj(args, "mtu");
                if (mtu != null) ReflectUtil.setLombokField(thrCfg, "mtu", mtu);
                Integer lowQ = ControlSupport.optIntObj(args, "low_quality");
                if (lowQ != null) ReflectUtil.setLombokField(thrCfg, "lowQuality", lowQ);
                Integer highQ = ControlSupport.optIntObj(args, "high_quality");
                if (highQ != null) ReflectUtil.setLombokField(thrCfg, "highQuality", highQ);
                Integer stab = ControlSupport.optIntObj(args, "stability");
                if (stab != null) ReflectUtil.setLombokField(thrCfg, "stability", stab);
                Boolean selHostsOnly = ControlSupport.optBooleanObj(args, "selected_hosts_only");
                if (selHostsOnly != null) ReflectUtil.setLombokField(thrCfg, "selectedHosts", selHostsOnly);

                JsonArray hostsArr = JsonRpcModels.optArray(args, "hosts");
                if (hostsArr != null) {
                    Object hostsContainer = ReflectUtil.getLombokField(thrCfg, "hosts");
                    if (hostsContainer != null) {
                        replaceWmbiEntries(hostsContainer, hostsArr);
                    }
                }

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
                Class<?> ipRangeClass = handles.requireCharlesClass("com.charlesproxy.lib.IPRange");
                Boolean warn = ControlSupport.optBooleanObj(args, "warn");
                if (warn != null) ReflectUtil.setLombokField(acCfg, "warn", warn);

                String[] ranges = ControlSupport.parseStringArray(args, "ip_ranges");
                if (ranges != null) {
                    List<Object> list = new ArrayList<>();
                    for (String r : ranges) {
                        if (r != null && !r.trim().isEmpty()) {
                            list.add(ReflectUtil.newInstanceExact(ipRangeClass, new Class<?>[]{String.class}, r.trim()));
                        }
                    }
                    ReflectUtil.setLombokField(acCfg, "ipRanges", list);
                }

                String addIp = JsonRpcModels.optString(args, "add_ip", null);
                if (addIp != null && !addIp.trim().isEmpty()) {
                    List<Object> cur = (List<Object>) ReflectUtil.getLombokField(acCfg, "ipRanges");
                    if (cur == null) {
                        cur = new ArrayList<>();
                        ReflectUtil.setLombokField(acCfg, "ipRanges", cur);
                    }
                    Object newRange = ReflectUtil.newInstanceExact(ipRangeClass, new Class<?>[]{String.class}, addIp.trim());
                    boolean exists = false;
                    for (Object item : cur) {
                        if (String.valueOf(item).equals(String.valueOf(newRange))) {
                            exists = true;
                            break;
                        }
                    }
                    if (!exists) cur.add(newRange);
                }

                String removeIp = JsonRpcModels.optString(args, "remove_ip", null);
                if (removeIp != null && !removeIp.trim().isEmpty()) {
                    List<Object> cur = (List<Object>) ReflectUtil.getLombokField(acCfg, "ipRanges");
                    if (cur != null) {
                        String target = removeIp.trim();
                        String normalized = target;
                        try {
                            normalized = String.valueOf(ReflectUtil.newInstanceExact(ipRangeClass, new Class<?>[]{String.class}, target));
                        } catch (Throwable ignored) {
                        }
                        final String normFinal = normalized;
                        cur.removeIf(item -> String.valueOf(item).equals(target) || String.valueOf(item).equals(normFinal));
                    }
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

                Map<String, Object> configMap = (Map<String, Object>) ReflectUtil.getFieldByTypeIndex(epCfg, Map.class, 0);
                // 1. 支持 proxies: { http: {...}, https: {...}, socks: {...} }
                JsonObject proxiesObj = JsonRpcModels.optObject(args, "proxies");
                if (proxiesObj != null && configMap != null) {
                    for (Map.Entry<String, JsonElement> entry : proxiesObj.entrySet()) {
                        if (entry.getValue().isJsonObject()) {
                            updateExternalProxyNode(configMap, entry.getKey().toLowerCase(), entry.getValue().getAsJsonObject());
                        }
                    }
                }
                // 2. 支持单协议快捷参数 protocol + host/port/proxy_enabled/requires_auth/username/password/domain
                String proto = JsonRpcModels.optString(args, "protocol", null);
                if (proto != null && !proto.trim().isEmpty() && configMap != null) {
                    JsonObject nodeArgs = new JsonObject();
                    Boolean pe = ControlSupport.optBooleanObj(args, "proxy_enabled");
                    if (pe != null) nodeArgs.addProperty("enabled", pe);
                    if (ControlSupport.has(args, "host")) nodeArgs.addProperty("host", JsonRpcModels.optString(args, "host", ""));
                    Integer p = ControlSupport.optIntObj(args, "port");
                    if (p != null) nodeArgs.addProperty("port", p);
                    Boolean ra = ControlSupport.optBooleanObj(args, "requires_auth");
                    if (ra != null) nodeArgs.addProperty("requires_auth", ra);
                    if (ControlSupport.has(args, "username")) nodeArgs.addProperty("username", JsonRpcModels.optString(args, "username", ""));
                    if (ControlSupport.has(args, "password")) nodeArgs.addProperty("password", JsonRpcModels.optString(args, "password", ""));
                    if (ControlSupport.has(args, "domain")) nodeArgs.addProperty("domain", JsonRpcModels.optString(args, "domain", ""));
                    updateExternalProxyNode(configMap, proto.trim().toLowerCase(), nodeArgs);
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

    /**
     * 更新单个协议（http/https/socks）的上游外部代理节点（零硬编码混淆类名）。
     * EKMc 字段声明顺序：boolean[0]=active, boolean[1]=requiresAuth, String[0]=host, int[0]=port,
     * String[1]=username, String[2]=encryptedPassword, String[3]=transient password, String[4]=domain。
     */
    private void updateExternalProxyNode(Map<String, Object> configMap, String proto, JsonObject nodeArgs) {
        Object node = configMap.get(proto);
        if (node == null && !configMap.isEmpty()) {
            Object sample = configMap.values().iterator().next();
            if (sample != null) {
                node = ReflectUtil.newInstance(sample.getClass());
                configMap.put(proto, node);
            }
        }
        if (node == null) {
            throw new IllegalStateException("External proxy node not found for protocol: " + proto);
        }

        Boolean enabled = ControlSupport.optBooleanObj(nodeArgs, "enabled");
        if (enabled != null) ReflectUtil.setFieldByTypeIndex(node, boolean.class, 0, enabled);
        Boolean reqAuth = ControlSupport.optBooleanObj(nodeArgs, "requires_auth");
        if (reqAuth != null) ReflectUtil.setFieldByTypeIndex(node, boolean.class, 1, reqAuth);
        if (ControlSupport.has(nodeArgs, "host")) {
            ReflectUtil.setFieldByTypeIndex(node, String.class, 0, JsonRpcModels.optString(nodeArgs, "host", ""));
        }
        Integer port = ControlSupport.optIntObj(nodeArgs, "port");
        if (port != null) ReflectUtil.setFieldByTypeIndex(node, int.class, 0, port);
        if (ControlSupport.has(nodeArgs, "username")) {
            ReflectUtil.setFieldByTypeIndex(node, String.class, 1, JsonRpcModels.optString(nodeArgs, "username", ""));
        }
        if (ControlSupport.has(nodeArgs, "password")) {
            String pwd = JsonRpcModels.optString(nodeArgs, "password", "");
            // 优先调用 EKMc 的 public final void setPassword(String)（按声明顺序第 0 个 public final void (String) 方法，自动处理加密与明文缓存）
            boolean setViaMethod = false;
            List<Method> strSetters = ReflectUtil.findPublicDeclaredMethods(node.getClass(), false, void.class, String.class);
            if (!strSetters.isEmpty()) {
                try {
                    ReflectUtil.invokeMethod(node, strSetters.get(0), pwd);
                    setViaMethod = true;
                } catch (Throwable ignored) {
                }
            }
            if (!setViaMethod) {
                ReflectUtil.setFieldByTypeIndex(node, String.class, 3, pwd);
            }
        }
        if (ControlSupport.has(nodeArgs, "domain")) {
            ReflectUtil.setFieldByTypeIndex(node, String.class, 4, JsonRpcModels.optString(nodeArgs, "domain", ""));
        }
    }

    private JsonObject serializeExternalProxyNode(Object node) {
        JsonObject obj = new JsonObject();
        if (node == null) return obj;
        obj.addProperty("enabled", Boolean.TRUE.equals(ReflectUtil.getFieldByTypeIndex(node, boolean.class, 0)));
        obj.addProperty("requiresAuth", Boolean.TRUE.equals(ReflectUtil.getFieldByTypeIndex(node, boolean.class, 1)));
        Object host = ReflectUtil.getFieldByTypeIndex(node, String.class, 0);
        if (host != null) obj.addProperty("host", String.valueOf(host));
        Object port = ReflectUtil.getFieldByTypeIndex(node, int.class, 0);
        if (port instanceof Number) obj.addProperty("port", ((Number) port).intValue());
        Object user = ReflectUtil.getFieldByTypeIndex(node, String.class, 1);
        if (user != null) obj.addProperty("username", String.valueOf(user));
        Object domain = ReflectUtil.getFieldByTypeIndex(node, String.class, 4);
        if (domain != null) obj.addProperty("domain", String.valueOf(domain));
        return obj;
    }

    private void replaceWmbiEntries(Object wmbiOrContainer, JsonArray arr) {
        List<Object> list = handles.getWmbIList(wmbiOrContainer);
        list.clear();
        for (JsonElement el : arr) {
            if (!el.isJsonObject()) continue;
            JsonObject obj = el.getAsJsonObject();
            boolean en = JsonRpcModels.optBool(obj, "enabled", true);
            list.add(handles.newLocationEntry(handles.newLocationFromJson(obj), en));
        }
    }

    private static int[] toIntArray(List<Integer> list) {
        int[] arr = new int[list.size()];
        for (int i = 0; i < list.size(); i++) arr[i] = list.get(i);
        return arr;
    }

    private static JsonArray intArrayToJson(Object arrObj) {
        JsonArray ja = new JsonArray();
        if (arrObj instanceof int[]) {
            for (int v : (int[]) arrObj) ja.add(v);
        }
        return ja;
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
        obj.addProperty("includeDefaultHttpPorts", Boolean.TRUE.equals(ReflectUtil.getLombokField(proxyCfg, "defaultSOCKSTransparentHTTPProxyPorts")));
        obj.add("httpPorts", intArrayToJson(ReflectUtil.getLombokField(proxyCfg, "socksTransparentHTTPProxyPorts")));
        obj.add("httpPortRanges", intArrayToJson(ReflectUtil.getLombokField(proxyCfg, "socksTransparentHTTPProxyPortRanges")));
        return obj;
    }

    private JsonObject readRecordingSettings() {
        Object recCfg = handles.getRecordingConfiguration();
        JsonObject obj = new JsonObject();
        obj.addProperty("memoryLimitMb", ((Number) ReflectUtil.getLombokField(recCfg, "limit")).intValue());
        obj.addProperty("maxTransactions", ((Number) ReflectUtil.getLombokField(recCfg, "maxTransactions")).intValue());
        obj.addProperty("maxWebSocketMessages", ((Number) ReflectUtil.getLombokField(recCfg, "maxWebSocketMessages")).intValue());
        obj.add("recordHosts", handles.wmbiToJsonArray(ReflectUtil.getLombokField(recCfg, "recordHosts")));
        obj.add("ignoreHosts", handles.wmbiToJsonArray(ReflectUtil.getLombokField(recCfg, "ignoreHosts")));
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
        obj.addProperty("reliabilityBlocksize", ((Number) ReflectUtil.getLombokField(thrCfg, "reliabilityBlocksize")).intValue());
        obj.addProperty("mtu", ((Number) ReflectUtil.getLombokField(thrCfg, "mtu")).intValue());
        obj.addProperty("lowQuality", ((Number) ReflectUtil.getLombokField(thrCfg, "lowQuality")).intValue());
        obj.addProperty("highQuality", ((Number) ReflectUtil.getLombokField(thrCfg, "highQuality")).intValue());
        obj.addProperty("stability", ((Number) ReflectUtil.getLombokField(thrCfg, "stability")).intValue());
        obj.addProperty("selectedHostsOnly", Boolean.TRUE.equals(ReflectUtil.getLombokField(thrCfg, "selectedHosts")));
        Object hostsContainer = ReflectUtil.getLombokField(thrCfg, "hosts");
        if (hostsContainer != null) {
            obj.add("hosts", handles.wmbiToJsonArray(hostsContainer));
        }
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
                proxies.add(String.valueOf(e.getKey()), serializeExternalProxyNode(e.getValue()));
            }
            obj.add("proxies", proxies);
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
