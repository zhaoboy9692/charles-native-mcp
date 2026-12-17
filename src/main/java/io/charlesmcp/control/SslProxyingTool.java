package io.charlesmcp.control;

import com.google.gson.JsonObject;
import io.charlesmcp.mcp.JsonRpcModels;
import io.charlesmcp.mcp.McpTool;
import io.charlesmcp.reflect.CharlesHandles;
import io.charlesmcp.reflect.ReflectUtil;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.cert.X509Certificate;
import java.util.Base64;
import java.util.Collections;
import java.util.List;

/**
 * ssl_proxying 工具：管理 SSL Proxying Include/Exclude Locations、一键全域名解密 (*:*)、全局开关及 CA 根证书查询/导出。
 */
public class SslProxyingTool implements McpTool {

    private final CharlesHandles handles;

    public SslProxyingTool(CharlesHandles handles) {
        this.handles = handles;
    }

    @Override
    public String name() {
        return "ssl_proxying";
    }

    @Override
    public String description() {
        return "Manage SSL Proxying locations (include/exclude), toggle global SSL Proxying, one-click add *:* wildcard decryption, and inspect/export Charles Root CA certificate.";
    }

    @Override
    public JsonObject inputSchema() {
        return JsonRpcModels.schema()
                .strEnum("action", "Action to perform",
                        "list", "add", "add_wildcard", "toggle", "remove", "clear", "set_enabled", "get_ca_cert", "export_ca_cert")
                .strEnum("list_type", "Target list: include (default) or exclude", "include", "exclude")
                .str("host", "Hostname or wildcard pattern (e.g. *, *.example.com, api.foo.com)")
                .str("port", "Port or wildcard (e.g. *, 443, 8443)")
                .bool("enabled", "Whether the rule or global SSL Proxying is enabled (default true)")
                .integer("index", "0-based rule index for remove")
                .bool("interrupt_existing", "Interrupt existing connections matching the new location (default true)")
                .str("export_path", "Destination file path for export_ca_cert (.pem/.crt/.p12)")
                .str("format", "Certificate export format: pem (default) or p12")
                .str("password", "PKCS12 password when format=p12")
                .bool("save", "Persist changes via saveConfig() (default false)")
                .required("action")
                .build();
    }

    @Override
    public Object execute(JsonObject args) throws Exception {
        String action = JsonRpcModels.optString(args, "action", "list").toLowerCase();
        String listType = JsonRpcModels.optString(args, "list_type", "include").toLowerCase();
        boolean save = JsonRpcModels.optBool(args, "save", false);

        Object proxyCfg = handles.getProxyConfiguration();
        Object includeWmbi = ReflectUtil.getLombokField(proxyCfg, "sslLocations");
        Object excludeWmbi = ReflectUtil.getLombokField(proxyCfg, "sslExcludeLocations");
        Object targetWmbi = "exclude".equals(listType) ? excludeWmbi : includeWmbi;

        switch (action) {
            case "list":
                return ControlSupport.ok("SSL Proxying configuration", buildSslSummary(proxyCfg, includeWmbi, excludeWmbi));

            case "set_enabled": {
                Boolean enabled = ControlSupport.optBooleanObj(args, "enabled");
                if (enabled == null) return ControlSupport.error("Missing required boolean parameter: enabled");
                ReflectUtil.setLombokField(proxyCfg, "decryptSSL", enabled);
                handles.reloadProxyConfigSafe();
                if (save) handles.saveConfig();
                return ControlSupport.ok("Global SSL Proxying set to " + enabled, buildSslSummary(proxyCfg, includeWmbi, excludeWmbi));
            }

            case "add_wildcard": {
                addOrEnableLocation(includeWmbi, "*", "*", true, JsonRpcModels.optBool(args, "interrupt_existing", true));
                ReflectUtil.setLombokField(proxyCfg, "decryptSSL", true);
                handles.reloadProxyConfigSafe();
                if (save) handles.saveConfig();
                return ControlSupport.ok("Added *:* wildcard SSL Proxying and enabled global SSL Proxying",
                        buildSslSummary(proxyCfg, includeWmbi, excludeWmbi));
            }

            case "add": {
                String host = JsonRpcModels.optString(args, "host", "*");
                String port = JsonRpcModels.optString(args, "port", "*");
                boolean enabled = JsonRpcModels.optBool(args, "enabled", true);
                boolean interrupt = JsonRpcModels.optBool(args, "interrupt_existing", true);
                addOrEnableLocation(targetWmbi, host, port, enabled, interrupt);
                handles.reloadProxyConfigSafe();
                if (save) handles.saveConfig();
                return ControlSupport.ok("Added SSL location " + host + ":" + port + " to " + listType,
                        buildSslSummary(proxyCfg, includeWmbi, excludeWmbi));
            }

            case "toggle": {
                List<Object> list = handles.getWmbIList(targetWmbi);
                Integer idx = ControlSupport.optIntObj(args, "index");
                Boolean explicitEnabled = ControlSupport.optBooleanObj(args, "enabled");
                int toggled = 0;
                if (idx != null) {
                    if (idx < 0 || idx >= list.size()) {
                        return ControlSupport.error("Index out of range: " + idx + " (size=" + list.size() + ")");
                    }
                    Object entry = list.get(idx);
                    boolean next = explicitEnabled != null ? explicitEnabled : !handles.isEntryEnabled(entry);
                    handles.setEntryEnabled(entry, next);
                    toggled = 1;
                } else {
                    String host = JsonRpcModels.optString(args, "host", null);
                    String port = JsonRpcModels.optString(args, "port", null);
                    if (host == null) {
                        return ControlSupport.error("Provide either index or host (and optional port) to toggle");
                    }
                    for (Object entry : list) {
                        Object loc = handles.getLocationFromEntry(entry);
                        String lh = loc != null ? String.valueOf(ReflectUtil.invoke(loc, "getHost")) : "";
                        Object lpObj = loc != null ? ReflectUtil.invoke(loc, "getPort") : null;
                        String lp = lpObj != null ? String.valueOf(lpObj) : "";
                        if (host.equals(lh) && (port == null || port.equals(lp))) {
                            boolean next = explicitEnabled != null ? explicitEnabled : !handles.isEntryEnabled(entry);
                            handles.setEntryEnabled(entry, next);
                            toggled++;
                        }
                    }
                }
                if (toggled == 0) {
                    return ControlSupport.error("No matching SSL location found to toggle");
                }
                handles.reloadProxyConfigSafe();
                if (save) handles.saveConfig();
                return ControlSupport.ok("Toggled " + toggled + " SSL location(s) in " + listType,
                        buildSslSummary(proxyCfg, includeWmbi, excludeWmbi));
            }

            case "remove": {
                List<Object> list = handles.getWmbIList(targetWmbi);
                Integer idx = ControlSupport.optIntObj(args, "index");
                boolean removed = false;
                if (idx != null) {
                    if (idx < 0 || idx >= list.size()) {
                        return ControlSupport.error("Index out of range: " + idx + " (size=" + list.size() + ")");
                    }
                    list.remove((int) idx);
                    removed = true;
                } else {
                    String host = JsonRpcModels.optString(args, "host", null);
                    String port = JsonRpcModels.optString(args, "port", null);
                    if (host == null) {
                        return ControlSupport.error("Provide either index or host (and optional port) to remove");
                    }
                    for (int i = list.size() - 1; i >= 0; i--) {
                        Object loc = handles.getLocationFromEntry(list.get(i));
                        String lh = loc != null ? String.valueOf(ReflectUtil.invoke(loc, "getHost")) : "";
                        Object lpObj = loc != null ? ReflectUtil.invoke(loc, "getPort") : null;
                        String lp = lpObj != null ? String.valueOf(lpObj) : "";
                        if (host.equals(lh) && (port == null || port.equals(lp))) {
                            list.remove(i);
                            removed = true;
                        }
                    }
                }
                if (!removed) {
                    return ControlSupport.error("No matching SSL location found");
                }
                handles.reloadProxyConfigSafe();
                if (save) handles.saveConfig();
                return ControlSupport.ok("Removed SSL location from " + listType, buildSslSummary(proxyCfg, includeWmbi, excludeWmbi));
            }

            case "clear": {
                List<Object> list = handles.getWmbIList(targetWmbi);
                int count = list.size();
                list.clear();
                handles.reloadProxyConfigSafe();
                if (save) handles.saveConfig();
                return ControlSupport.ok("Cleared " + count + " SSL locations from " + listType,
                        buildSslSummary(proxyCfg, includeWmbi, excludeWmbi));
            }

            case "get_ca_cert": {
                return ControlSupport.ok("Charles Root CA certificate info", buildCaInfo());
            }

            case "export_ca_cert": {
                String exportPath = ControlSupport.requireString(args, "export_path");
                String format = JsonRpcModels.optString(args, "format", "pem").toLowerCase();
                File dest = new File(exportPath);
                if (dest.getParentFile() != null) {
                    dest.getParentFile().mkdirs();
                }
                if ("p12".equals(format) || "pkcs12".equals(format)) {
                    String pwd = JsonRpcModels.optString(args, "password", "charles");
                    boolean ok = handles.exportPkcs12(pwd.toCharArray(), dest);
                    if (!ok) {
                        return ControlSupport.error("Failed to export PKCS12 certificate to " + exportPath);
                    }
                } else {
                    X509Certificate cert = handles.getRootCaCertificate();
                    if (cert == null) {
                        return ControlSupport.error("Root CA certificate not available");
                    }
                    String pem = "-----BEGIN CERTIFICATE-----\n"
                            + Base64.getMimeEncoder(64, "\n".getBytes(StandardCharsets.US_ASCII)).encodeToString(cert.getEncoded())
                            + "\n-----END CERTIFICATE-----\n";
                    try (FileOutputStream fos = new FileOutputStream(dest)) {
                        fos.write(pem.getBytes(StandardCharsets.UTF_8));
                    }
                }
                JsonObject res = buildCaInfo();
                res.addProperty("exportedPath", dest.getAbsolutePath());
                res.addProperty("format", format);
                return ControlSupport.ok("Exported Charles Root CA certificate", res);
            }

            default:
                return ControlSupport.error("Unknown action: " + action);
        }
    }

    private void addOrEnableLocation(Object wmbi, String host, String port, boolean enabled, boolean interrupt) {
        List<Object> list = handles.getWmbIList(wmbi);
        for (Object entry : list) {
            Object loc = handles.getLocationFromEntry(entry);
            if (loc == null) continue;
            Object lh = ReflectUtil.invoke(loc, "getHost");
            Object lp = ReflectUtil.invoke(loc, "getPort");
            boolean hostMatch = (host == null && lh == null) || (host != null && host.equals(String.valueOf(lh)));
            boolean portMatch = (port == null && lp == null) || (port != null && port.equals(String.valueOf(lp)));
            if (hostMatch && portMatch) {
                handles.setEntryEnabled(entry, enabled);
                if (interrupt) handles.interruptLocations(Collections.singletonList(entry));
                return;
            }
        }
        Object loc = handles.newLocation(null, host, port, null, null);
        Object entry = handles.newLocationEntry(loc, enabled);
        list.add(entry);
        if (interrupt) {
            handles.interruptLocations(Collections.singletonList(entry));
        }
    }

    private JsonObject buildSslSummary(Object proxyCfg, Object includeWmbi, Object excludeWmbi) {
        JsonObject data = new JsonObject();
        boolean sslEnabled = Boolean.TRUE.equals(ReflectUtil.getLombokField(proxyCfg, "decryptSSL"));
        data.addProperty("enabled", sslEnabled);
        data.add("include", handles.wmbiToJsonArray(includeWmbi));
        data.add("exclude", handles.wmbiToJsonArray(excludeWmbi));
        return data;
    }

    private JsonObject buildCaInfo() {
        JsonObject data = new JsonObject();
        File caFile = handles.getRootCaFile();
        File pemFile = handles.getRootCaPemFile();
        if (caFile != null) {
            data.addProperty("caFilePath", caFile.getAbsolutePath());
            data.addProperty("caFileExists", caFile.exists());
        }
        if (pemFile != null) {
            data.addProperty("pemFilePath", pemFile.getAbsolutePath());
            data.addProperty("pemFileExists", pemFile.exists());
        }
        X509Certificate cert = handles.getRootCaCertificate();
        if (cert != null) {
            data.addProperty("subject", cert.getSubjectX500Principal().getName());
            data.addProperty("issuer", cert.getIssuerX500Principal().getName());
            data.addProperty("serialNumber", cert.getSerialNumber().toString(16));
            data.addProperty("notBefore", cert.getNotBefore().toString());
            data.addProperty("notAfter", cert.getNotAfter().toString());
        }
        return data;
    }
}
