package io.charlesmcp.reflect;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import java.io.File;
import java.io.OutputStream;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Charles 4.x / 5.x (含 5.2.2 / 5.2.3 / 未来 5.x) 零硬编码混淆名反射句柄。
 * 全部混淆类与方法均通过：
 *   1. JPMS ModuleLayer / JAR 包扫描 + 方法签名特征；
 *   2. Lombok @ToString 真实字段名映射；
 *   3. 字节码声明顺序 + 字段类型 + 泛型 List<T> 参数类型；
 * 动态自发现并缓存，彻底免疫 Charles 小版本 ZKM 混淆名重随机化。
 *
 * 【红线约束】
 * 绝不调用 configuration.setProxyConfiguration(...) 触发 "proxyConfiguration" 属性事件（会误开 macOS/Windows 系统代理）。
 * 修改代理或 SSL 配置后，直接原地修改 ProxyConfiguration 字段并调用 ProxyManager.reloadProxyConfig() 热生效。
 */
public class CharlesHandles {

    private final Object context;
    private final ClassLoader charlesLoader;
    private final String rootPkg;
    private final String osFamily;
    private volatile Object lastRecordingSession;
    private volatile boolean systemProxyExplicitlyConfirmed = false;

    // 缓存动态解析结果
    private volatile Class<?> cachedSessionClass;
    private volatile Class<?> cachedWindowsProxyMgrClass;
    private volatile boolean windowsProxyMgrSearched;
    private volatile Class<?> cachedMacOsProxyMgrClass;
    private volatile boolean macOsProxyMgrSearched;
    private volatile Class<?> cachedConfigPersistenceClass;
    private volatile boolean configPersistenceSearched;
    private volatile Class<?> cachedWmbiClass;
    private volatile Class<?> cachedLocationEntryClass;
    private volatile Method cachedHttpPortMethod;
    private volatile Method cachedSocksPortMethod;
    private volatile Method cachedAddProxyListenerMethod;
    private volatile Method cachedRemoveProxyListenerMethod;
    private final ConcurrentHashMap<String, Method> subConfigGetters = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, Class<?>> exporterClasses = new ConcurrentHashMap<>();
    private volatile boolean exportersScanned;

    public CharlesHandles(Object charlesContext) {
        if (charlesContext == null) {
            throw new IllegalArgumentException("CharlesContext must not be null");
        }
        this.context = charlesContext;
        this.charlesLoader = charlesContext.getClass().getClassLoader();
        this.rootPkg = detectRootPackage(charlesContext.getClass());
        this.osFamily = detectOsFamily();
    }

    private static String detectRootPackage(Class<?> ctxClass) {
        Class<?> cur = ctxClass;
        while (cur != null && cur != Object.class) {
            if ("CharlesContext".equals(cur.getSimpleName()) && cur.getPackage() != null) {
                return cur.getPackage().getName();
            }
            cur = cur.getSuperclass();
        }
        String name = ctxClass.getName();
        if (name.startsWith("com.charlesproxy.")) return "com.charlesproxy";
        if (name.startsWith("com.xk72.charles.")) return "com.xk72.charles";
        return "com.charlesproxy";
    }

    public static CharlesHandles fromContext(Object charlesContext) {
        return new CharlesHandles(charlesContext);
    }

    public static CharlesHandles locate() {
        String[] candidates = new String[]{
                "com.charlesproxy.CharlesContext",
                "com.xk72.charles.CharlesContext"
        };
        for (String name : candidates) {
            Class<?> ctxClass = ReflectUtil.loadClass(name);
            if (ctxClass != null) {
                Object ctx = ReflectUtil.invokeStatic(ctxClass, "getInstance");
                if (ctx != null) {
                    return new CharlesHandles(ctx);
                }
            }
        }
        throw new IllegalStateException("CharlesContext.getInstance() not found for Charles 5.x or 4.x");
    }

    private static String detectOsFamily() {
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        if (os.contains("mac") || os.contains("darwin")) return "macos";
        if (os.contains("win")) return "windows";
        if (os.contains("nux") || os.contains("nix") || os.contains("aix")) return "linux";
        return "other";
    }

    public Object getContext() { return context; }
    public ClassLoader getCharlesLoader() { return charlesLoader; }
    public String getRootPackage() { return rootPkg; }
    public String getOsFamily() { return osFamily; }
    public boolean isMacOs() { return "macos".equals(osFamily); }
    public boolean isWindows() { return "windows".equals(osFamily); }
    public boolean isLinux() { return "linux".equals(osFamily); }

    public Class<?> loadCharlesClass(String name) {
        if (name == null) return null;
        if (!"com.charlesproxy".equals(rootPkg) && name.startsWith("com.charlesproxy.")) {
            String adapted = rootPkg + name.substring("com.charlesproxy".length());
            Class<?> c = ReflectUtil.loadClass(adapted, charlesLoader);
            if (c != null) return c;
        }
        return ReflectUtil.loadClass(name, charlesLoader);
    }

    public Class<?> requireCharlesClass(String name) {
        Class<?> c = loadCharlesClass(name);
        if (c == null) {
            throw new IllegalStateException("Charles class not found: " + name + " (rootPkg=" + rootPkg + ")");
        }
        return c;
    }

    // ==================== 核心管理器（未混淆） ====================

    public Object getProxyManager() { return ReflectUtil.invoke(context, "getProxyManager"); }
    public Object getConfiguration() { return ReflectUtil.invoke(context, "getConfiguration"); }
    public Object getSslManager() { return ReflectUtil.invoke(context, "getSslManager"); }
    public Object getFileManager() { return ReflectUtil.invoke(context, "getFileManager"); }

    public String getVersionName() {
        try {
            Object v = ReflectUtil.invoke(context, "getVersionName");
            return v != null ? String.valueOf(v) : "unknown";
        } catch (Throwable t) {
            return "unknown";
        }
    }

    /**
     * 无 GUI 弹窗持久化配置：动态发现配置持久化类（5.2.2=JovI）并直调写盘，
     * 避免 CharlesContext.saveConfig() 在异常时弹出 Swing 模态框卡死 MCP 线程。
     */
    public void saveConfig() {
        Object cfg = getConfiguration();
        if (cfg == null) {
            throw new IllegalStateException("Configuration is null");
        }
        if (!systemProxyExplicitlyConfirmed) {
            try { setMacOsProxyEnableAtStartup(false); } catch (Throwable ignored) {}
            try { setWindowsProxyEnableAtStartup(false); } catch (Throwable ignored) {}
        }
        Class<?> persistClass = discoverConfigPersistenceClass(cfg.getClass());
        if (persistClass != null) {
            Class<?> cfgClass = cfg.getClass();
            Method saveMain = findStaticMethodByParams(persistClass, void.class, cfgClass);
            if (saveMain != null) {
                ReflectUtil.invokeMethod(null, saveMain, cfg);
                Method saveProfile = findStaticMethodByParams(persistClass, void.class, cfgClass, String.class, boolean.class);
                if (saveProfile != null) {
                    try {
                        ReflectUtil.invokeMethod(null, saveProfile, cfg, getCurrentProfile(), true);
                    } catch (Throwable ignored) {
                    }
                }
                return;
            }
        }
        ReflectUtil.invoke(context, "saveConfig");
    }

    private Class<?> discoverConfigPersistenceClass(Class<?> cfgClass) {
        if (configPersistenceSearched) return cachedConfigPersistenceClass;
        configPersistenceSearched = true;
        for (Class<?> c : ReflectUtil.scanPackageClasses(context.getClass(), rootPkg)) {
            try {
                Method m1 = findStaticMethodByParams(c, void.class, cfgClass);
                Method m2 = findStaticMethodByParams(c, void.class, cfgClass, String.class, boolean.class);
                if (m1 != null && m2 != null) {
                    cachedConfigPersistenceClass = c;
                    return c;
                }
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    private static Method findStaticMethodByParams(Class<?> c, Class<?> ret, Class<?>... params) {
        for (Method m : c.getDeclaredMethods()) {
            if (!Modifier.isStatic(m.getModifiers())) continue;
            if (ret != null && m.getReturnType() != ret) continue;
            Class<?>[] pts = m.getParameterTypes();
            if (pts.length != params.length) continue;
            boolean ok = true;
            for (int i = 0; i < pts.length; i++) {
                if (pts[i] != params[i]) {
                    ok = false;
                    break;
                }
            }
            if (ok) {
                m.setAccessible(true);
                return m;
            }
        }
        return null;
    }

    // ==================== Tools 访问（未混淆 SPI + 泛型自发现） ====================

    public Object getToolByClassName(String toolClassName) {
        Class<?> toolClass = requireCharlesClass(toolClassName);
        return ReflectUtil.invokeExact(context, "getTool", new Class<?>[]{Class.class}, toolClass);
    }

    @SuppressWarnings("unchecked")
    public List<Object> getAllTools() {
        Object res = ReflectUtil.invoke(context, "getAllTools");
        return res instanceof List ? (List<Object>) res : Collections.emptyList();
    }

    public boolean isToolActive(Object tool) {
        return Boolean.TRUE.equals(ReflectUtil.invoke(tool, "isActive"));
    }

    public Object getToolConfiguration(Object tool) {
        return ReflectUtil.invoke(tool, "getConfiguration");
    }

    public void updateTool(Object tool) {
        ReflectUtil.invoke(tool, "update");
    }

    /**
     * 无弹窗热切换工具启用状态（零硬编码混淆名）。
     */
    public void setToolActive(Object tool, boolean active) {
        Object cfg = getToolConfiguration(tool);
        if (cfg != null) {
            if (ReflectUtil.hasMethod(cfg.getClass(), "setToolEnabled", boolean.class)) {
                ReflectUtil.invokeExact(cfg, "setToolEnabled", new Class<?>[]{boolean.class}, active);
                updateTool(tool);
                return;
            }
            // PortForwardingTool / ReverseProxiesTool 等无 EnabledToolConfiguration 接口的工具：第 0 个 boolean 字段即 active
            Field activeField = ReflectUtil.findInstanceFieldByTypeIndex(cfg.getClass(), boolean.class, 0);
            if (activeField != null) {
                try {
                    activeField.set(cfg, active);
                    updateTool(tool);
                    return;
                } catch (IllegalAccessException ignored) {
                }
            }
        }
        ReflectUtil.invokeExact(tool, "activate", new Class<?>[]{boolean.class}, active);
    }

    /**
     * 读取工具配置对象中的规则 List 字段（零硬编码）。
     */
    @SuppressWarnings("unchecked")
    public List<Object> getToolRuleList(Object toolCfg) {
        Field listField = ReflectUtil.findFirstListField(toolCfg.getClass());
        if (listField == null) {
            throw new IllegalStateException("No List field found in tool config: " + toolCfg.getClass().getName());
        }
        try {
            Object val = listField.get(toolCfg);
            if (val == null) {
                List<Object> created = new ArrayList<>();
                listField.set(toolCfg, created);
                return created;
            }
            return (List<Object>) val;
        } catch (IllegalAccessException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * 通过 List<T> 泛型签名自动提取规则条目类 T（零硬编码）。
     */
    public Class<?> getToolRuleElementClass(Object toolCfg) {
        Field listField = ReflectUtil.findFirstListField(toolCfg.getClass());
        Class<?> elem = ReflectUtil.getListElementClass(listField);
        if (elem == null) {
            throw new IllegalStateException("Cannot resolve List<T> element class on " + toolCfg.getClass().getName());
        }
        return elem;
    }

    // ==================== ProxyManager 操作（零硬编码混淆名） ====================

    public int getHttpProxyPort() {
        Object pm = getProxyManager();
        if (pm == null) return -1;
        resolvePortMethods(pm);
        if (cachedHttpPortMethod != null) {
            try {
                Object v = ReflectUtil.invokeMethod(pm, cachedHttpPortMethod);
                if (v instanceof Number) return ((Number) v).intValue();
            } catch (Throwable ignored) {
            }
        }
        try {
            Object v = ReflectUtil.getLombokField(getProxyConfiguration(), "port");
            if (v instanceof Number) return ((Number) v).intValue();
        } catch (Throwable ignored) {
        }
        return -1;
    }

    public int getSocksProxyPort() {
        Object pm = getProxyManager();
        if (pm == null) return -1;
        resolvePortMethods(pm);
        if (cachedSocksPortMethod != null) {
            try {
                Object v = ReflectUtil.invokeMethod(pm, cachedSocksPortMethod);
                if (v instanceof Number) return ((Number) v).intValue();
            } catch (Throwable ignored) {
            }
        }
        return -1;
    }

    /**
     * 按值特征动态区分 ProxyManager 的 HTTP 端口 getter 与 SOCKS 端口 getter（免疫 5.2.2 vs 5.2.3 方法顺序变化）。
     */
    private synchronized void resolvePortMethods(Object pm) {
        if (cachedHttpPortMethod != null && cachedSocksPortMethod != null) return;
        List<Method> intMethods = ReflectUtil.findPublicDeclaredMethods(pm.getClass(), false, int.class);
        if (intMethods.isEmpty()) return;
        if (intMethods.size() == 1) {
            cachedHttpPortMethod = intMethods.get(0);
            return;
        }

        Method m0 = intMethods.get(0);
        Method m1 = intMethods.get(1);
        int v0 = -1;
        int v1 = -1;
        try { v0 = ((Number) ReflectUtil.invokeMethod(pm, m0)).intValue(); } catch (Throwable ignored) {}
        try { v1 = ((Number) ReflectUtil.invokeMethod(pm, m1)).intValue(); } catch (Throwable ignored) {}

        int cfgHttpPort = -1;
        int cfgSocksPort = -1;
        boolean socksEnabled = false;
        try {
            Object proxyCfg = getProxyConfiguration();
            Object hp = ReflectUtil.getLombokField(proxyCfg, "port");
            if (hp instanceof Number) cfgHttpPort = ((Number) hp).intValue();
            Object sp = ReflectUtil.getLombokField(proxyCfg, "SOCKSPort");
            if (sp instanceof Number) cfgSocksPort = ((Number) sp).intValue();
            socksEnabled = Boolean.TRUE.equals(ReflectUtil.getLombokField(proxyCfg, "enableSOCKSProxy"));
        } catch (Throwable ignored) {
        }

        boolean swap = false;
        if (!socksEnabled && v0 <= 0 && v1 > 0) {
            swap = true;
        } else if (!socksEnabled && v0 > 0 && v1 <= 0) {
            swap = false;
        } else if (cfgHttpPort > 0 && v1 == cfgHttpPort && v0 != cfgHttpPort) {
            swap = true;
        } else if (cfgHttpPort > 0 && v0 == cfgHttpPort && v1 != cfgHttpPort) {
            swap = false;
        } else if (cfgSocksPort > 0 && v0 == cfgSocksPort && v1 != cfgSocksPort) {
            swap = true;
        }

        cachedHttpPortMethod = swap ? m1 : m0;
        cachedSocksPortMethod = swap ? m0 : m1;
    }

    public boolean isProxyRunning() {
        Object pm = getProxyManager();
        if (pm == null) return false;
        Object val = ReflectUtil.getFieldByTypeIndex(pm, boolean.class, 0);
        return Boolean.TRUE.equals(val);
    }

    public boolean isThrottling() {
        Object pm = getProxyManager();
        if (pm == null) return false;
        Object val = ReflectUtil.getFieldByTypeIndex(pm, boolean.class, 1);
        return Boolean.TRUE.equals(val);
    }

    public void setThrottling(boolean enable) {
        Object pm = getProxyManager();
        List<Method> ms = ReflectUtil.findPublicDeclaredMethods(pm.getClass(), false, void.class, boolean.class);
        if (ms.isEmpty()) {
            throw new IllegalStateException("Cannot locate setThrottling(boolean) on " + pm.getClass().getName());
        }
        ReflectUtil.invokeMethod(pm, ms.get(0), enable);
    }

    public Class<?> getSessionClass() {
        if (cachedSessionClass != null) return cachedSessionClass;
        Object pm = getProxyManager();
        if (pm != null) {
            for (Field f : ReflectUtil.getDeclaredInstanceFields(pm.getClass())) {
                if (f.getType().getName().contains(".model.")) {
                    cachedSessionClass = f.getType();
                    return cachedSessionClass;
                }
            }
        }
        Object fm = getFileManager();
        if (fm != null) {
            for (Method m : fm.getClass().getMethods()) {
                if (m.getParameterCount() == 0 && m.getReturnType().getName().contains(".model.")) {
                    cachedSessionClass = m.getReturnType();
                    return cachedSessionClass;
                }
            }
        }
        throw new IllegalStateException("Cannot locate Charles Session class");
    }

    public boolean isRecording() {
        return getRecordingSession() != null;
    }

    public Object getRecordingSession() {
        Object pm = getProxyManager();
        if (pm == null) return null;
        Class<?> sessionClass = getSessionClass();
        Field f = ReflectUtil.findInstanceFieldByTypeIndex(pm.getClass(), sessionClass, 0);
        if (f != null) {
            try {
                return f.get(pm);
            } catch (IllegalAccessException ignored) {
            }
        }
        Method m = ReflectUtil.findNoArgMethodReturning(pm.getClass(), sessionClass);
        return m != null ? ReflectUtil.invokeMethod(pm, m) : null;
    }

    public void setRecordingSession(Object session) {
        Object pm = getProxyManager();
        Class<?> sessionClass = session != null ? session.getClass() : getSessionClass();
        List<Method> ms = ReflectUtil.findPublicDeclaredMethods(pm.getClass(), false, void.class, sessionClass);
        if (ms.isEmpty()) {
            throw new IllegalStateException("Cannot locate setRecordingSession on " + pm.getClass().getName());
        }
        ReflectUtil.invokeMethod(pm, ms.get(0), session);
    }

    public boolean setRecording(boolean enable) {
        Object current = getRecordingSession();
        if (enable) {
            if (current != null) {
                this.lastRecordingSession = current;
                return true;
            }
            Object targetSession = this.lastRecordingSession;
            if (targetSession == null) {
                targetSession = createSessionSafe();
            }
            this.lastRecordingSession = targetSession;
            setRecordingSession(targetSession);
            return getRecordingSession() != null;
        } else {
            if (current != null) {
                this.lastRecordingSession = current;
            }
            setRecordingSession(null);
            return getRecordingSession() == null;
        }
    }

    private Object createSessionSafe() {
        try {
            Object fm = getFileManager();
            Class<?> sessionClass = getSessionClass();
            Method newSessionMethod = ReflectUtil.findNoArgMethodReturning(fm.getClass(), sessionClass);
            if (newSessionMethod != null) {
                Object s = ReflectUtil.runOnEdtIfNeeded(() -> ReflectUtil.invokeMethod(fm, newSessionMethod));
                if (s != null) return s;
            }
        } catch (Throwable ignored) {
        }
        return ReflectUtil.newInstance(getSessionClass());
    }

    /**
     * 安全重载 Proxy / HTTP / SOCKS / SSL 配置，绝对不触碰 macOS / Windows 系统代理。
     * ProxyManager 仅有的 3 个 public 无参 boolean 方法为 reloadProxyConfig、isRunning（纯读）、isThrottling（纯读）；
     * 因 Class.getDeclaredMethods() 不保证声明顺序，逐一调用即可 100% 保证 reloadProxyConfig 执行且两个纯 getter 零副作用。
     */
    public boolean reloadProxyConfigSafe() {
        Object pm = getProxyManager();
        List<Method> boolMethods = ReflectUtil.findPublicDeclaredMethods(pm.getClass(), false, boolean.class);
        if (boolMethods.isEmpty()) {
            throw new IllegalStateException("Cannot locate reloadProxyConfig() on " + pm.getClass().getName());
        }
        boolean anyTrue = false;
        for (Method m : boolMethods) {
            Object res = ReflectUtil.invokeMethod(pm, m);
            if (Boolean.TRUE.equals(res)) {
                anyTrue = true;
            }
        }
        return anyTrue;
    }

    /**
     * 安全触发非 proxyConfiguration 子配置（AccessControl / Throttling / ExternalProxy / DNS / ExternalDNS）的原生重载：
     * 直接调用 Configuration 上唯一参数类型匹配的 public void setter(SubConfig)，
     * 触发 Charles 原生 PropertyChangeListener(name, null, subCfg)，零硬编码、零 getDeclaredMethods 顺序依赖、绝不触发 iNAU 系统代理。
     */
    private void fireSafeSubConfigReload(Object subCfg) {
        if (subCfg == null) return;
        Object cfg = getConfiguration();
        if (cfg == null) return;
        // 严禁对 ProxyConfiguration 调用 setter（会触发 iNAU 自动开启系统代理）
        if (subCfg.toString().startsWith("ProxyConfiguration(")) {
            throw new IllegalStateException("Refused to call Configuration setter for ProxyConfiguration (safety guard)");
        }
        List<Method> setters = ReflectUtil.findPublicDeclaredMethods(cfg.getClass(), false, void.class, subCfg.getClass());
        if (!setters.isEmpty()) {
            ReflectUtil.invokeMethod(cfg, setters.get(0), subCfg);
        }
    }

    public void reloadAccessControlConfig() { fireSafeSubConfigReload(getAccessControlConfiguration()); }
    public void reloadThrottlingConfig()    { fireSafeSubConfigReload(getThrottlingConfiguration()); }
    public void reloadExternalProxyConfig() { fireSafeSubConfigReload(getExternalProxyConfiguration()); }
    public void reloadDnsConfig()           { fireSafeSubConfigReload(getDnsConfiguration()); }
    public void reloadExternalDnsConfig()   { fireSafeSubConfigReload(getExternalDnsConfiguration()); }

    public void interruptLocations(Collection<?> locations) {
        if (locations == null || locations.isEmpty()) return;
        try {
            Object pm = getProxyManager();
            List<Method> ms = ReflectUtil.findPublicDeclaredMethods(pm.getClass(), false, void.class, Collection.class);
            if (!ms.isEmpty()) {
                ReflectUtil.invokeMethod(pm, ms.get(0), locations);
            }
        } catch (Throwable ignored) {
        }
    }

    public void addProxyListener(Object listener) {
        Object pm = getProxyManager();
        if (cachedAddProxyListenerMethod != null) {
            ReflectUtil.invokeMethod(pm, cachedAddProxyListenerMethod, listener);
            return;
        }
        Class<?> plClass = requireCharlesClass("com.xk72.proxy.ProxyListener");
        List<Method> ms = ReflectUtil.findPublicDeclaredMethods(pm.getClass(), false, void.class, plClass);
        if (ms.isEmpty()) {
            throw new IllegalStateException("Cannot locate addProxyListener on ProxyManager");
        }
        if (ms.size() == 1) {
            cachedAddProxyListenerMethod = ms.get(0);
            ReflectUtil.invokeMethod(pm, cachedAddProxyListenerMethod, listener);
            return;
        }
        // Class.getDeclaredMethods() 顺序不保证固定：通过检查底层 ProxyListener 广播列表是否包含 listener 100% 精准识别 add vs remove
        for (int i = 0; i < ms.size(); i++) {
            Method candidate = ms.get(i);
            ReflectUtil.invokeMethod(pm, candidate, listener);
            if (isListenerPresentInProxyManager(pm, listener)) {
                cachedAddProxyListenerMethod = candidate;
                cachedRemoveProxyListenerMethod = ms.get(i == 0 ? 1 : 0);
                System.err.println("[CharlesMCP] Registered ProxyListener via " + pm.getClass().getName()
                        + "." + candidate.getName() + " (verified in backing list)");
                return;
            }
        }
        // 兜底：若底层列表未命中（例如某版本结构不同），至少确保重新调用第 0 个方法而不会被第 2 个 remove 抵消
        cachedAddProxyListenerMethod = ms.get(0);
        cachedRemoveProxyListenerMethod = ms.get(1);
        ReflectUtil.invokeMethod(pm, cachedAddProxyListenerMethod, listener);
    }

    public void removeProxyListener(Object listener) {
        Object pm = getProxyManager();
        if (cachedRemoveProxyListenerMethod != null) {
            ReflectUtil.invokeMethod(pm, cachedRemoveProxyListenerMethod, listener);
            return;
        }
        Class<?> plClass = requireCharlesClass("com.xk72.proxy.ProxyListener");
        List<Method> ms = ReflectUtil.findPublicDeclaredMethods(pm.getClass(), false, void.class, plClass);
        if (ms.size() < 2) {
            throw new IllegalStateException("Cannot locate removeProxyListener on ProxyManager");
        }
        for (Method m : ms) {
            boolean had = isListenerPresentInProxyManager(pm, listener);
            if (had) {
                ReflectUtil.invokeMethod(pm, m, listener);
                if (!isListenerPresentInProxyManager(pm, listener)) {
                    cachedRemoveProxyListenerMethod = m;
                    return;
                }
            }
        }
        ReflectUtil.invokeMethod(pm, ms.get(1), listener);
    }

    private boolean isListenerPresentInProxyManager(Object pm, Object listener) {
        try {
            Class<?> plClass = requireCharlesClass("com.xk72.proxy.ProxyListener");
            for (Field f : ReflectUtil.getDeclaredInstanceFields(pm.getClass())) {
                Object val = f.get(pm);
                if (val == null || !plClass.isInstance(val)) continue;
                Field listField = ReflectUtil.findFirstListField(val.getClass());
                if (listField != null) {
                    Object list = listField.get(val);
                    if (list instanceof List && ((List<?>) list).contains(listener)) {
                        return true;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    // ==================== 跨平台系统代理（零硬编码扫描，macOS + Windows） ====================

    private Class<?> discoverMacOsProxyManagerClass() {
        if (macOsProxyMgrSearched) return cachedMacOsProxyMgrClass;
        macOsProxyMgrSearched = true;
        for (Class<?> c : ReflectUtil.scanPackageClasses(context.getClass(), rootPkg + ".macos")) {
            try {
                List<Method> singletons = ReflectUtil.findPublicDeclaredMethods(c, true, c);
                List<Method> disables = ReflectUtil.findPublicDeclaredMethods(c, false, void.class);
                List<Method> checks = ReflectUtil.findPublicDeclaredMethods(c, false, boolean.class);
                if (!singletons.isEmpty() && !disables.isEmpty() && !checks.isEmpty()) {
                    cachedMacOsProxyMgrClass = c;
                    return c;
                }
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    private Object getMacOsProxyManagerInstance() {
        Class<?> c = discoverMacOsProxyManagerClass();
        if (c == null) return null;
        List<Method> singletons = ReflectUtil.findPublicDeclaredMethods(c, true, c);
        return singletons.isEmpty() ? null : ReflectUtil.invokeMethod(null, singletons.get(0));
    }

    public boolean isMacOsProxyEnabled() {
        try {
            Object inst = getMacOsProxyManagerInstance();
            if (inst == null) return false;
            List<Method> checks = ReflectUtil.findPublicDeclaredMethods(inst.getClass(), false, boolean.class);
            if (checks.isEmpty()) return false;
            return Boolean.TRUE.equals(ReflectUtil.invokeMethod(inst, checks.get(0)));
        } catch (Throwable t) {
            return false;
        }
    }

    public void disableMacOsProxy() {
        Object inst = getMacOsProxyManagerInstance();
        if (inst == null) {
            throw new IllegalStateException("macOS Proxy manager class not found in " + rootPkg + ".macos");
        }
        List<Method> disables = ReflectUtil.findPublicDeclaredMethods(inst.getClass(), false, void.class);
        if (disables.isEmpty()) {
            throw new IllegalStateException("Cannot locate disable() on macOS Proxy manager");
        }
        ReflectUtil.invokeMethod(inst, disables.get(0));
    }

    private Class<?> discoverWindowsProxyManagerClass() {
        if (windowsProxyMgrSearched) return cachedWindowsProxyMgrClass;
        windowsProxyMgrSearched = true;
        for (Class<?> c : ReflectUtil.scanPackageClasses(context.getClass(), rootPkg + ".windows")) {
            try {
                List<Method> enables = ReflectUtil.findPublicDeclaredMethods(c, true, void.class, int.class, int.class, List.class);
                List<Method> disables = ReflectUtil.findPublicDeclaredMethods(c, true, void.class);
                List<Method> bools = ReflectUtil.findPublicDeclaredMethods(c, true, boolean.class);
                if (!enables.isEmpty() && !disables.isEmpty() && !bools.isEmpty()) {
                    cachedWindowsProxyMgrClass = c;
                    return c;
                }
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    public boolean isWindowsProxyEnabled() {
        try {
            Class<?> c = discoverWindowsProxyManagerClass();
            if (c == null) return false;
            // WindowsProxyManager 有唯一一个 static boolean enabled 字段
            for (Field f : c.getDeclaredFields()) {
                if (Modifier.isStatic(f.getModifiers()) && f.getType() == boolean.class) {
                    f.setAccessible(true);
                    return Boolean.TRUE.equals(f.get(null));
                }
            }
            List<Method> bools = ReflectUtil.findPublicDeclaredMethods(c, true, boolean.class);
            if (bools.size() >= 2) {
                return Boolean.TRUE.equals(ReflectUtil.invokeMethod(null, bools.get(1)));
            }
            return false;
        } catch (Throwable t) {
            return false;
        }
    }

    public void disableWindowsProxy() {
        Class<?> c = discoverWindowsProxyManagerClass();
        if (c == null) {
            throw new IllegalStateException("Windows Proxy manager class not found in " + rootPkg + ".windows");
        }
        List<Method> disables = ReflectUtil.findPublicDeclaredMethods(c, true, void.class);
        if (disables.isEmpty()) {
            throw new IllegalStateException("Cannot locate disable() on Windows Proxy manager");
        }
        ReflectUtil.invokeMethod(null, disables.get(0));
    }

    public boolean isMacOsProxyEnableAtStartup() {
        return readIntegrationEnableAtStartup("macOSXConfiguration", 1);
    }

    public void setMacOsProxyEnableAtStartup(boolean enable) {
        writeIntegrationEnableAtStartup("macOSXConfiguration", 1, enable);
    }

    public boolean isWindowsProxyEnableAtStartup() {
        return readIntegrationEnableAtStartup("windowsConfiguration", 0);
    }

    public void setWindowsProxyEnableAtStartup(boolean enable) {
        writeIntegrationEnableAtStartup("windowsConfiguration", 0, enable);
    }

    private Object getIntegrationConfig(String lombokFieldName, int fallbackNaZfIndex) {
        Object proxyCfg = getProxyConfiguration();
        try {
            Object v = ReflectUtil.getLombokField(proxyCfg, lombokFieldName);
            if (v != null) return v;
        } catch (Throwable ignored) {
        }
        // 降级：ProxyConfiguration 末尾有 3 个相同类型的 IntegrationConfiguration 字段（[0]=windows, [1]=macOS, [2]=firefox）
        List<Object> integList = new ArrayList<>();
        for (Field f : ReflectUtil.getDeclaredInstanceFields(proxyCfg.getClass())) {
            List<Field> subFields = ReflectUtil.getDeclaredInstanceFields(f.getType());
            if (subFields.size() == 3
                    && subFields.get(0).getType() == boolean.class
                    && subFields.get(1).getType() == boolean.class
                    && subFields.get(2).getType() == boolean.class) {
                try {
                    Object v = f.get(proxyCfg);
                    if (v != null) integList.add(v);
                } catch (IllegalAccessException ignored) {
                }
            }
        }
        return (fallbackNaZfIndex >= 0 && fallbackNaZfIndex < integList.size()) ? integList.get(fallbackNaZfIndex) : null;
    }

    private boolean readIntegrationEnableAtStartup(String lombokFieldName, int fallbackIndex) {
        try {
            Object integ = getIntegrationConfig(lombokFieldName, fallbackIndex);
            if (integ == null) return false;
            try {
                return Boolean.TRUE.equals(ReflectUtil.getLombokField(integ, "enableAtStartup"));
            } catch (Throwable ignored) {
                return Boolean.TRUE.equals(ReflectUtil.getFieldByTypeIndex(integ, boolean.class, 2));
            }
        } catch (Throwable t) {
            return false;
        }
    }

    private void writeIntegrationEnableAtStartup(String lombokFieldName, int fallbackIndex, boolean enable) {
        Object integ = getIntegrationConfig(lombokFieldName, fallbackIndex);
        if (integ == null) return;
        try {
            ReflectUtil.setLombokField(integ, "enableAtStartup", enable);
        } catch (Throwable ignored) {
            ReflectUtil.setFieldByTypeIndex(integ, boolean.class, 2, enable);
        }
    }

    public boolean isSystemProxyEnabled() {
        if (isMacOs()) return isMacOsProxyEnabled();
        if (isWindows()) return isWindowsProxyEnabled();
        return false;
    }

    public boolean isSystemProxyEnableAtStartup() {
        if (isMacOs()) return isMacOsProxyEnableAtStartup();
        if (isWindows()) return isWindowsProxyEnableAtStartup();
        return false;
    }

    public void disableSystemProxy() {
        if (isMacOs()) disableMacOsProxy();
        else if (isWindows()) disableWindowsProxy();
    }

    public boolean enforceSystemProxyDisabledOnStartup() {
        if (systemProxyExplicitlyConfirmed) return false;
        boolean changed = false;
        try {
            if (isMacOsProxyEnableAtStartup()) {
                setMacOsProxyEnableAtStartup(false);
                changed = true;
            }
        } catch (Throwable ignored) {}
        try {
            if (isWindowsProxyEnableAtStartup()) {
                setWindowsProxyEnableAtStartup(false);
                changed = true;
            }
        } catch (Throwable ignored) {}
        try {
            if (isMacOs() && isMacOsProxyEnabled()) {
                disableMacOsProxy();
                changed = true;
            } else if (isWindows() && isWindowsProxyEnabled()) {
                disableWindowsProxy();
                changed = true;
            }
        } catch (Throwable ignored) {}
        return changed;
    }

    public boolean enforceMacOsProxyDisabledOnStartup() {
        return enforceSystemProxyDisabledOnStartup();
    }

    public boolean isSystemProxyExplicitlyConfirmed() { return systemProxyExplicitlyConfirmed; }
    public boolean isMacOsProxyExplicitlyConfirmed() { return systemProxyExplicitlyConfirmed; }

    public void enableMacOsProxyExplicitlyConfirmed() {
        this.systemProxyExplicitlyConfirmed = true;
        Object inst = getMacOsProxyManagerInstance();
        if (inst == null) {
            throw new IllegalStateException("macOS Proxy manager class not found");
        }
        int httpPort = getHttpProxyPort();
        int socksPort = getSocksProxyPort();
        List<Method> enableStr = ReflectUtil.findPublicDeclaredMethods(inst.getClass(), false, void.class, int.class, int.class, String.class);
        if (!enableStr.isEmpty()) {
            ReflectUtil.invokeMethod(inst, enableStr.get(0), httpPort, socksPort, "");
            return;
        }
        List<Method> enableList = ReflectUtil.findPublicDeclaredMethods(inst.getClass(), false, void.class, int.class, int.class, List.class);
        if (!enableList.isEmpty()) {
            Object bypass = ReflectUtil.getLombokField(getProxyConfiguration(), "bypassDomains");
            ReflectUtil.invokeMethod(inst, enableList.get(0), httpPort, socksPort, bypass instanceof List ? bypass : Collections.emptyList());
            return;
        }
        throw new IllegalStateException("Cannot locate enable method on macOS Proxy manager");
    }

    public void enableWindowsProxyExplicitlyConfirmed() {
        this.systemProxyExplicitlyConfirmed = true;
        Class<?> c = discoverWindowsProxyManagerClass();
        if (c == null) {
            throw new IllegalStateException("Windows Proxy manager class not found in " + rootPkg + ".windows");
        }
        List<Method> enables = ReflectUtil.findPublicDeclaredMethods(c, true, void.class, int.class, int.class, List.class);
        if (enables.isEmpty()) {
            throw new IllegalStateException("Cannot locate enable(int, int, List) on Windows Proxy manager");
        }
        int httpPort = getHttpProxyPort();
        int socksPort = getSocksProxyPort();
        Object bypass = null;
        try { bypass = ReflectUtil.getLombokField(getProxyConfiguration(), "bypassDomains"); } catch (Throwable ignored) {}
        ReflectUtil.invokeMethod(null, enables.get(0), httpPort, socksPort, bypass instanceof List ? bypass : Collections.emptyList());
    }

    public void enableSystemProxyExplicitlyConfirmed() {
        if (isMacOs()) enableMacOsProxyExplicitlyConfirmed();
        else if (isWindows()) enableWindowsProxyExplicitlyConfirmed();
        else throw new UnsupportedOperationException("System proxy control is not supported on OS: " + osFamily);
    }

    // ==================== Configuration 子配置定位（Lombok toString 自发现） ====================

    public Object getProxyConfiguration()          { return getSubConfig("ProxyConfiguration("); }
    public Object getDnsConfiguration()            { return getSubConfig("DNSConfiguration("); }
    public Object getRecordingConfiguration()      { return getSubConfig("RecordingConfiguration("); }
    public Object getAccessControlConfiguration()  { return getSubConfig("AccessControlConfiguration("); }
    public Object getExternalProxyConfiguration()  { return getSubConfig("ExternalProxyConfiguration("); }
    public Object getExternalDnsConfiguration()    { return getSubConfig("ExternalDNSResolverConfiguration("); }
    public Object getThrottlingConfiguration()     { return getSubConfig("ThrottlingConfiguration("); }
    public Object getRemoteControlConfiguration()  { return getSubConfig("RemoteControlConfiguration("); }

    private Object getSubConfig(String toStringPrefix) {
        Object cfg = getConfiguration();
        if (cfg == null) {
            throw new IllegalStateException("Configuration is null");
        }
        Method cached = subConfigGetters.get(toStringPrefix);
        if (cached != null) {
            return ReflectUtil.invokeMethod(cfg, cached);
        }
        for (Method m : cfg.getClass().getDeclaredMethods()) {
            if (Modifier.isPublic(m.getModifiers()) && m.getParameterCount() == 0
                    && !m.getReturnType().isPrimitive() && m.getReturnType() != void.class) {
                try {
                    m.setAccessible(true);
                    Object val = ReflectUtil.invokeMethod(cfg, m);
                    if (val != null && val.toString().startsWith(toStringPrefix)) {
                        subConfigGetters.put(toStringPrefix, m);
                        return val;
                    }
                } catch (Throwable ignored) {
                }
            }
        }
        throw new IllegalStateException("Cannot locate sub-configuration: " + toStringPrefix);
    }

    // ==================== SSL / Location / WmbI 通用构造与转换（零硬编码） ====================

    public Object newLocation(String protocol, String host, String port, String path, String query) {
        Class<?> locClass = requireCharlesClass("com.xk72.common.net.Location");
        return ReflectUtil.newInstanceExact(
                locClass,
                new Class<?>[]{String.class, String.class, String.class, String.class, String.class},
                emptyToNull(protocol), emptyToNull(host), emptyToNull(port), emptyToNull(path), emptyToNull(query)
        );
    }

    public Object newLocationFromJson(JsonObject obj) {
        if (obj == null) return newLocation(null, "*", "*", null, null);
        String protocol = obj.has("protocol") && !obj.get("protocol").isJsonNull() ? obj.get("protocol").getAsString() : null;
        String host = obj.has("host") && !obj.get("host").isJsonNull() ? obj.get("host").getAsString() : null;
        String port = obj.has("port") && !obj.get("port").isJsonNull() ? obj.get("port").getAsString() : null;
        String path = obj.has("path") && !obj.get("path").isJsonNull() ? obj.get("path").getAsString() : null;
        String query = obj.has("query") && !obj.get("query").isJsonNull() ? obj.get("query").getAsString() : null;
        return newLocation(protocol, host, port, path, query);
    }

    public JsonObject locationToJson(Object loc) {
        JsonObject obj = new JsonObject();
        if (loc == null) return obj;
        putIfNotNull(obj, "protocol", ReflectUtil.invoke(loc, "getProtocol"));
        putIfNotNull(obj, "host", ReflectUtil.invoke(loc, "getHost"));
        putIfNotNull(obj, "port", ReflectUtil.invoke(loc, "getPort"));
        putIfNotNull(obj, "path", ReflectUtil.invoke(loc, "getPath"));
        putIfNotNull(obj, "query", ReflectUtil.invoke(loc, "getQuery"));
        return obj;
    }

    public Class<?> getWmbiClass() {
        if (cachedWmbiClass != null) return cachedWmbiClass;
        Object sslLocs = ReflectUtil.getLombokField(getProxyConfiguration(), "sslLocations");
        if (sslLocs != null) {
            cachedWmbiClass = sslLocs.getClass();
            return cachedWmbiClass;
        }
        throw new IllegalStateException("Cannot locate LocationPatternConfiguration (WmbI) class");
    }

    public Object newWmbI() {
        return ReflectUtil.newInstance(getWmbiClass());
    }

    public Object newLocationEntry(Object location, boolean enabled) {
        Class<?> locClass = requireCharlesClass("com.xk72.common.net.Location");
        Class<?> entryClass = discoverLocationEntryClass(locClass);
        return ReflectUtil.newInstanceExact(entryClass, new Class<?>[]{locClass, boolean.class}, location, enabled);
    }

    private Class<?> discoverLocationEntryClass(Class<?> locClass) {
        if (cachedLocationEntryClass != null) return cachedLocationEntryClass;
        // 1. 先检查已有 sslLocations 列表中的元素类
        try {
            Object sslLocs = ReflectUtil.getLombokField(getProxyConfiguration(), "sslLocations");
            List<Object> list = getWmbIList(sslLocs);
            if (!list.isEmpty()) {
                Class<?> c = list.get(0).getClass();
                if (hasCtor(c, locClass, boolean.class)) {
                    cachedLocationEntryClass = c;
                    return c;
                }
            }
        } catch (Throwable ignored) {
        }
        // 2. 扫描 <rootPkg>.config 包中带 (Location, boolean) 构造器的类
        for (Class<?> c : ReflectUtil.scanPackageClasses(context.getClass(), rootPkg + ".config")) {
            if (!Modifier.isAbstract(c.getModifiers()) && hasCtor(c, locClass, boolean.class)) {
                cachedLocationEntryClass = c;
                return c;
            }
        }
        // 3. 扫描 com.xk72.common.net 包中带 (Location, boolean) 构造器的类
        for (Class<?> c : ReflectUtil.scanPackageClasses(locClass, "com.xk72.common.net")) {
            if (!Modifier.isAbstract(c.getModifiers()) && hasCtor(c, locClass, boolean.class)) {
                cachedLocationEntryClass = c;
                return c;
            }
        }
        throw new IllegalStateException("Cannot locate LocationEntry class with (Location, boolean) constructor");
    }

    private static boolean hasCtor(Class<?> c, Class<?>... params) {
        try {
            c.getDeclaredConstructor(params);
            return true;
        } catch (NoSuchMethodException e) {
            return false;
        }
    }

    @SuppressWarnings("unchecked")
    public List<Object> getWmbIList(Object wmbi) {
        if (wmbi == null) return new ArrayList<>();
        Field listField = ReflectUtil.findFirstListField(wmbi.getClass());
        if (listField != null) {
            try {
                Object val = listField.get(wmbi);
                if (val instanceof List) return (List<Object>) val;
            } catch (IllegalAccessException ignored) {
            }
        }
        Method m = ReflectUtil.findNoArgMethodReturning(wmbi.getClass(), List.class);
        if (m != null) {
            Object list = ReflectUtil.invokeMethod(wmbi, m);
            if (list instanceof List) return (List<Object>) list;
        }
        throw new IllegalStateException("Cannot extract List from WmbI: " + wmbi.getClass().getName());
    }

    public Object getLocationFromEntry(Object entry) {
        if (entry == null) return null;
        Class<?> locClass = requireCharlesClass("com.xk72.common.net.Location");
        Field f = ReflectUtil.findInstanceFieldByTypeIndex(entry.getClass(), locClass, 0);
        if (f != null) {
            try { return f.get(entry); } catch (IllegalAccessException ignored) {}
        }
        Method m = ReflectUtil.findNoArgMethodReturning(entry.getClass(), locClass);
        return m != null ? ReflectUtil.invokeMethod(entry, m) : null;
    }

    public boolean isEntryEnabled(Object entry) {
        if (entry == null) return false;
        Field f = ReflectUtil.findInstanceFieldByTypeIndex(entry.getClass(), boolean.class, 0);
        if (f != null) {
            try { return Boolean.TRUE.equals(f.get(entry)); } catch (IllegalAccessException ignored) {}
        }
        Method m = ReflectUtil.findNoArgMethodReturning(entry.getClass(), boolean.class);
        return m != null && Boolean.TRUE.equals(ReflectUtil.invokeMethod(entry, m));
    }

    public void setEntryEnabled(Object entry, boolean enabled) {
        if (entry == null) return;
        Field f = ReflectUtil.findInstanceFieldByTypeIndex(entry.getClass(), boolean.class, 0);
        if (f != null) {
            try {
                f.set(entry, enabled);
                return;
            } catch (IllegalAccessException ignored) {
            }
        }
        List<Method> ms = ReflectUtil.findPublicDeclaredMethods(entry.getClass(), false, void.class, boolean.class);
        if (!ms.isEmpty()) {
            ReflectUtil.invokeMethod(entry, ms.get(0), enabled);
        }
    }

    public JsonArray wmbiToJsonArray(Object wmbi) {
        JsonArray arr = new JsonArray();
        List<Object> list = getWmbIList(wmbi);
        for (int i = 0; i < list.size(); i++) {
            Object entry = list.get(i);
            JsonObject item = locationToJson(getLocationFromEntry(entry));
            item.addProperty("index", i);
            item.addProperty("enabled", isEntryEnabled(entry));
            arr.add(item);
        }
        return arr;
    }

    // ==================== SSL Manager 证书（零硬编码） ====================

    public File getRootCaFile() {
        Object sm = getSslManager();
        if (sm == null) return null;
        List<Method> ms = ReflectUtil.findPublicDeclaredMethods(sm.getClass(), false, File.class);
        if (ms.isEmpty()) return null;
        Object f = ReflectUtil.invokeMethod(sm, ms.get(0));
        return f instanceof File ? (File) f : null;
    }

    public File getRootCaPemFile() {
        Object sm = getSslManager();
        if (sm == null) return null;
        List<Method> ms = ReflectUtil.findPublicDeclaredMethods(sm.getClass(), false, File.class);
        if (ms.size() < 2) return null;
        Object f = ReflectUtil.invokeMethod(sm, ms.get(1));
        return f instanceof File ? (File) f : null;
    }

    public X509Certificate getRootCaCertificate() {
        Object sm = getSslManager();
        if (sm == null) return null;
        Method m = ReflectUtil.findNoArgMethodReturning(sm.getClass(), X509Certificate.class);
        if (m == null) return null;
        Object cert = ReflectUtil.invokeMethod(sm, m);
        return cert instanceof X509Certificate ? (X509Certificate) cert : null;
    }

    public boolean exportPkcs12(char[] password, File dest) {
        Object sm = getSslManager();
        List<Method> ms = ReflectUtil.findPublicDeclaredMethods(sm.getClass(), false, boolean.class, char[].class, File.class);
        if (ms.isEmpty()) {
            throw new IllegalStateException("Cannot locate exportPkcs12(char[], File) on SslManager");
        }
        Object res = ReflectUtil.invokeMethod(sm, ms.get(0), password, dest);
        return Boolean.TRUE.equals(res);
    }

    // ==================== Session / Exporter / Profiles（零硬编码） ====================

    public Object newSession() {
        return createSessionSafe();
    }

    public Object openSessionFile(File file) {
        Object fm = getFileManager();
        Class<?> sessionClass = getSessionClass();
        for (Method m : fm.getClass().getMethods()) {
            if (m.getParameterCount() == 1 && m.getParameterTypes()[0] == File.class
                    && sessionClass.isAssignableFrom(m.getReturnType())) {
                final Method targetMethod = m;
                // 必须在 Swing EDT 上执行，避免 FileManager.open -> CharlesFrame.addFrame 触发 AWTTreeLock 双向死锁
                return ReflectUtil.runOnEdtIfNeeded(() -> ReflectUtil.invokeMethod(fm, targetMethod, file));
            }
        }
        throw new IllegalStateException("Cannot locate openSession(File) on FileManager");
    }

    public boolean saveSessionFile(Object session, File file) {
        Object fm = getFileManager();
        Class<?> sessionClass = session.getClass();
        for (Method m : fm.getClass().getMethods()) {
            if (m.getParameterCount() == 2 && m.getParameterTypes()[0].isAssignableFrom(sessionClass)
                    && m.getParameterTypes()[1] == File.class && m.getReturnType() == boolean.class) {
                final Method targetMethod = m;
                Object res = ReflectUtil.runOnEdtIfNeeded(() -> ReflectUtil.invokeMethod(fm, targetMethod, session, file));
                return Boolean.TRUE.equals(res);
            }
        }
        throw new IllegalStateException("Cannot locate saveSession(Session, File) on FileManager");
    }

    public void clearSession(Object session) {
        if (session == null) return;
        // Session.Lczu() 为 public final void 无参方法（清空调度）；在 vuof 中按顺序第 0 个 public final void 无参方法即 clear
        List<Method> ms = ReflectUtil.findPublicDeclaredMethods(session.getClass(), false, void.class);
        for (Method m : ms) {
            if (Modifier.isFinal(m.getModifiers())) {
                ReflectUtil.invokeMethod(session, m);
                return;
            }
        }
        if (!ms.isEmpty()) {
            ReflectUtil.invokeMethod(session, ms.get(0));
        }
    }

    public int getSessionRootNodeCount(Object session) {
        if (session == null) return 0;
        Class<?> cur = session.getClass();
        while (cur != null && cur != Object.class) {
            Method m = ReflectUtil.findNoArgMethodReturning(cur, List.class);
            if (m != null && Modifier.isPublic(m.getModifiers())) {
                try {
                    Object res = ReflectUtil.invokeMethod(session, m);
                    if (res instanceof List) return ((List<?>) res).size();
                } catch (Throwable ignored) {
                }
            }
            cur = cur.getSuperclass();
        }
        return 0;
    }

    /**
     * 按导出格式（chls / chlsj / har / chlsx）自动扫描并调用原生导出器（零硬编码）。
     */
    public void exportSession(Object session, String format, OutputStream out) {
        Class<?> sessionClass = session.getClass();
        Class<?> exporterClass = discoverExporterClass(format, sessionClass);
        if (exporterClass == null) {
            throw new IllegalArgumentException("Unsupported or unavailable export format: " + format);
        }
        Object exporter = ReflectUtil.newInstance(exporterClass);
        Method exportMethod = findExportMethod(exporterClass, sessionClass);
        if (exportMethod == null) {
            throw new IllegalStateException("Export method (Session, OutputStream) not found on " + exporterClass.getName());
        }
        ReflectUtil.invokeMethod(exporter, exportMethod, session, out);
    }

    private Class<?> discoverExporterClass(String format, Class<?> sessionClass) {
        String key = format.toLowerCase(Locale.ROOT);
        if (!exportersScanned) {
            exportersScanned = true;
            for (Class<?> c : ReflectUtil.scanPackageClasses(context.getClass(), rootPkg + ".export")) {
                if (Modifier.isAbstract(c.getModifiers()) || Modifier.isInterface(c.getModifiers())) continue;
                try {
                    Constructor<?> ctor = c.getDeclaredConstructor();
                    ctor.setAccessible(true);
                    if (findExportMethod(c, sessionClass) == null) continue;
                    Object inst = ctor.newInstance();
                    for (Method m : c.getMethods()) {
                        if (m.getParameterCount() == 0 && m.getReturnType() == String.class
                                && m.getDeclaringClass() != Object.class) {
                            try {
                                Object val = ReflectUtil.invokeMethod(inst, m);
                                if (val instanceof String) {
                                    String ext = ((String) val).trim().toLowerCase(Locale.ROOT);
                                    if ("chls".equals(ext) || "chlsj".equals(ext) || "har".equals(ext) || "chlsx".equals(ext)) {
                                        exporterClasses.putIfAbsent(ext, c);
                                    }
                                }
                            } catch (Throwable ignored) {
                            }
                        }
                    }
                } catch (Throwable ignored) {
                }
            }
        }
        return exporterClasses.get(key);
    }

    private static Method findExportMethod(Class<?> exporterClass, Class<?> sessionClass) {
        Class<?> cur = exporterClass;
        while (cur != null && cur != Object.class) {
            for (Method m : cur.getDeclaredMethods()) {
                if (m.getParameterCount() == 2
                        && m.getParameterTypes()[0].isAssignableFrom(sessionClass)
                        && m.getParameterTypes()[1] == OutputStream.class) {
                    m.setAccessible(true);
                    return m;
                }
            }
            cur = cur.getSuperclass();
        }
        return null;
    }

    @SuppressWarnings("unchecked")
    public List<String> getProfiles() {
        Object res = ReflectUtil.invoke(context, "getProfiles");
        return res instanceof List ? (List<String>) res : Collections.emptyList();
    }

    public String getCurrentProfile() {
        Object res = ReflectUtil.invoke(context, "getCurrentProfile");
        return res != null ? String.valueOf(res) : null;
    }

    private static String emptyToNull(String s) {
        return (s == null || s.trim().isEmpty()) ? null : s.trim();
    }

    private static void putIfNotNull(JsonObject obj, String key, Object val) {
        if (val != null) obj.addProperty(key, String.valueOf(val));
    }
}
