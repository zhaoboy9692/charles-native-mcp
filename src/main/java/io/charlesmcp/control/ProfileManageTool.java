package io.charlesmcp.control;

import com.google.gson.JsonObject;
import io.charlesmcp.mcp.JsonRpcModels;
import io.charlesmcp.mcp.McpTool;
import io.charlesmcp.reflect.CharlesHandles;
import io.charlesmcp.reflect.ReflectUtil;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;

/**
 * profile_manage 工具：列出/创建/切换/删除/重命名 Profiles，以及 Export/Import Settings。
 */
public class ProfileManageTool implements McpTool {

    private final CharlesHandles handles;

    public ProfileManageTool(CharlesHandles handles) {
        this.handles = handles;
    }

    @Override
    public String name() {
        return "profile_manage";
    }

    @Override
    public String description() {
        return "Manage Charles Profiles (list/create/switch/delete/rename) and export/import Charles configuration XML files.";
    }

    @Override
    public JsonObject inputSchema() {
        return JsonRpcModels.schema()
                .strEnum("action", "Profile/Settings action",
                        "list", "create", "switch", "delete", "rename", "export_settings", "import_settings")
                .str("name", "Profile name (for create/switch/delete)")
                .str("old_name", "Existing profile name (for rename)")
                .str("new_name", "New profile name (for rename)")
                .str("path", "Config XML file path (for export_settings / import_settings)")
                .required("action")
                .build();
    }

    @Override
    public Object execute(JsonObject args) throws Exception {
        String action = ControlSupport.requireString(args, "action").toLowerCase();
        Object ctx = handles.getContext();

        switch (action) {
            case "list":
                return ControlSupport.ok("Charles profiles", buildProfilesInfo());

            case "create": {
                String name = ControlSupport.requireString(args, "name");
                ReflectUtil.invokeExact(ctx, "createProfile", new Class<?>[]{String.class}, name);
                return ControlSupport.ok("Created profile: " + name, buildProfilesInfo());
            }

            case "switch": {
                String name = ControlSupport.requireString(args, "name");
                ReflectUtil.invokeExact(ctx, "restoreProfile", new Class<?>[]{String.class}, name);
                return ControlSupport.ok("Switched to profile: " + name, buildProfilesInfo());
            }

            case "delete": {
                String name = ControlSupport.requireString(args, "name");
                ReflectUtil.invokeExact(ctx, "deleteProfile", new Class<?>[]{String.class}, name);
                return ControlSupport.ok("Deleted profile: " + name, buildProfilesInfo());
            }

            case "rename": {
                String oldName = ControlSupport.requireString(args, "old_name");
                String newName = ControlSupport.requireString(args, "new_name");
                ReflectUtil.invokeExact(ctx, "renameProfile", new Class<?>[]{String.class, String.class}, oldName, newName);
                return ControlSupport.ok("Renamed profile " + oldName + " -> " + newName, buildProfilesInfo());
            }

            case "export_settings": {
                String path = ControlSupport.requireString(args, "path");
                handles.saveConfig();
                File src = locateCharlesConfigFile();
                if (src == null || !src.exists()) {
                    return ControlSupport.error("Cannot locate Charles configuration file on disk");
                }
                File dest = new File(path);
                if (dest.getParentFile() != null) dest.getParentFile().mkdirs();
                Files.copy(src.toPath(), dest.toPath(), StandardCopyOption.REPLACE_EXISTING);
                JsonObject res = new JsonObject();
                res.addProperty("sourceConfig", src.getAbsolutePath());
                res.addProperty("exportedPath", dest.getAbsolutePath());
                res.addProperty("bytes", dest.length());
                return ControlSupport.ok("Exported Charles settings XML", res);
            }

            case "import_settings": {
                String path = ControlSupport.requireString(args, "path");
                File src = new File(path);
                if (!src.exists() || !src.isFile()) {
                    return ControlSupport.error("Settings file does not exist: " + path);
                }
                File target = locateCharlesConfigFile();
                if (target == null) {
                    return ControlSupport.error("Cannot locate target Charles configuration path");
                }
                File backup = new File(target.getAbsolutePath() + ".bak");
                if (target.exists()) {
                    Files.copy(target.toPath(), backup.toPath(), StandardCopyOption.REPLACE_EXISTING);
                }
                Files.copy(src.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING);
                JsonObject res = new JsonObject();
                res.addProperty("importedFrom", src.getAbsolutePath());
                res.addProperty("targetConfig", target.getAbsolutePath());
                res.addProperty("backupPath", backup.getAbsolutePath());
                res.addProperty("note", "Restart Charles or switch profile to reload full XML settings without touching macOS Proxy.");
                return ControlSupport.ok("Imported Charles settings XML (backup created)", res);
            }

            default:
                return ControlSupport.error("Unknown action: " + action);
        }
    }

    private JsonObject buildProfilesInfo() {
        JsonObject data = new JsonObject();
        data.addProperty("currentProfile", handles.getCurrentProfile());
        data.add("profiles", ControlSupport.toStringArray(handles.getProfiles()));
        File cfgFile = locateCharlesConfigFile();
        if (cfgFile != null) {
            data.addProperty("configFilePath", cfgFile.getAbsolutePath());
        }
        return data;
    }

    private File locateCharlesConfigFile() {
        if (handles.isWindows()) {
            String appData = System.getenv("APPDATA");
            if (appData != null && !appData.isEmpty()) {
                File winCfg = new File(appData, "Charles/charles.config");
                if (winCfg.exists()) return winCfg;
                return winCfg;
            }
        }
        String home = System.getProperty("user.home", "");
        File macCfg = new File(home, "Library/Preferences/com.xk72.charles.config");
        if (macCfg.exists()) return macCfg;
        File dotCfg = new File(home, ".charles.config");
        if (dotCfg.exists()) return dotCfg;
        return macCfg;
    }
}
