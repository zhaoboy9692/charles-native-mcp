package io.charlesmcp.reflect;

import java.awt.EventQueue;
import java.io.File;
import java.lang.module.ModuleFinder;
import java.lang.module.ModuleReader;
import java.lang.module.ModuleReference;
import java.lang.module.ResolvedModule;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.net.URI;
import java.net.URL;
import java.security.CodeSource;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.stream.Stream;

/**
 * 安全的反射工具类：支持精确签名查找、继承链向上遍历、基于类型特征的混淆兼容查找、
 * 包装类型/基本类型兼容匹配，以及 Swing EDT 安全调用。
 */
public final class ReflectUtil {

    private static final Map<Class<?>, Class<?>> PRIMITIVE_TO_WRAPPER = new HashMap<>();
    private static final Map<Class<?>, Class<?>> WRAPPER_TO_PRIMITIVE = new HashMap<>();

    private static final ConcurrentHashMap<String, Field> FIELD_CACHE = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<String, Method> METHOD_CACHE = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<String, List<Class<?>>> PACKAGE_CLASS_CACHE = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<Class<?>, Map<String, Field>> LOMBOK_FIELD_CACHE = new ConcurrentHashMap<>();

    static {
        PRIMITIVE_TO_WRAPPER.put(boolean.class, Boolean.class);
        PRIMITIVE_TO_WRAPPER.put(byte.class, Byte.class);
        PRIMITIVE_TO_WRAPPER.put(char.class, Character.class);
        PRIMITIVE_TO_WRAPPER.put(short.class, Short.class);
        PRIMITIVE_TO_WRAPPER.put(int.class, Integer.class);
        PRIMITIVE_TO_WRAPPER.put(long.class, Long.class);
        PRIMITIVE_TO_WRAPPER.put(float.class, Float.class);
        PRIMITIVE_TO_WRAPPER.put(double.class, Double.class);
        PRIMITIVE_TO_WRAPPER.put(void.class, Void.class);

        for (Map.Entry<Class<?>, Class<?>> entry : PRIMITIVE_TO_WRAPPER.entrySet()) {
            WRAPPER_TO_PRIMITIVE.put(entry.getValue(), entry.getKey());
        }
    }

    private ReflectUtil() {
    }

    // ==================== 类加载 ====================

    public static Class<?> loadClass(String className, ClassLoader... loaders) {
        if (className == null || className.isEmpty()) {
            return null;
        }
        if (loaders != null) {
            for (ClassLoader loader : loaders) {
                if (loader == null) {
                    continue;
                }
                try {
                    return Class.forName(className, false, loader);
                } catch (ClassNotFoundException ignored) {
                }
            }
        }
        ClassLoader tccl = Thread.currentThread().getContextClassLoader();
        if (tccl != null) {
            try {
                return Class.forName(className, false, tccl);
            } catch (ClassNotFoundException ignored) {
            }
        }
        try {
            return Class.forName(className, false, ClassLoader.getSystemClassLoader());
        } catch (ClassNotFoundException ignored) {
        }
        try {
            return Class.forName(className);
        } catch (ClassNotFoundException ignored) {
            return null;
        }
    }

    public static Class<?> requireClass(String className, ClassLoader... loaders) {
        Class<?> clazz = loadClass(className, loaders);
        if (clazz == null) {
            throw new IllegalStateException("Class not found: " + className);
        }
        return clazz;
    }

    // ==================== 字段查找与读写 ====================

    public static Field findField(Class<?> clazz, String fieldName) {
        if (clazz == null || fieldName == null) {
            return null;
        }
        String key = clazz.getName() + "#" + fieldName;
        Field cached = FIELD_CACHE.get(key);
        if (cached != null) {
            return cached;
        }
        Class<?> cur = clazz;
        while (cur != null && cur != Object.class) {
            try {
                Field f = cur.getDeclaredField(fieldName);
                f.setAccessible(true);
                FIELD_CACHE.put(key, f);
                return f;
            } catch (NoSuchFieldException ignored) {
                cur = cur.getSuperclass();
            }
        }
        return null;
    }

    public static List<Field> findFieldsByType(Class<?> clazz, Class<?> targetType) {
        if (clazz == null || targetType == null) {
            return Collections.emptyList();
        }
        List<Field> result = new ArrayList<>();
        Class<?> cur = clazz;
        while (cur != null && cur != Object.class) {
            for (Field f : cur.getDeclaredFields()) {
                if (targetType.isAssignableFrom(f.getType())) {
                    f.setAccessible(true);
                    result.add(f);
                }
            }
            cur = cur.getSuperclass();
        }
        return result;
    }

    public static Field findFieldByType(Class<?> clazz, Class<?> targetType) {
        List<Field> fields = findFieldsByType(clazz, targetType);
        return fields.isEmpty() ? null : fields.get(0);
    }

    public static Field findFieldByTypeName(Class<?> clazz, String typeName) {
        if (clazz == null || typeName == null) {
            return null;
        }
        Class<?> cur = clazz;
        while (cur != null && cur != Object.class) {
            for (Field f : cur.getDeclaredFields()) {
                Class<?> ft = f.getType();
                if (ft.getName().equals(typeName) || ft.getSimpleName().equals(typeName)) {
                    f.setAccessible(true);
                    return f;
                }
            }
            cur = cur.getSuperclass();
        }
        return null;
    }

    public static Object getField(Object target, String fieldName) {
        if (target == null) {
            throw new IllegalArgumentException("Target is null when reading field: " + fieldName);
        }
        Field f = findField(target.getClass(), fieldName);
        if (f == null) {
            throw new IllegalStateException("Field not found: " + target.getClass().getName() + "." + fieldName);
        }
        try {
            return f.get(target);
        } catch (IllegalAccessException e) {
            throw new IllegalStateException("Cannot read field " + fieldName, e);
        }
    }

    public static Object getFieldOrNull(Object target, String fieldName) {
        if (target == null || fieldName == null) {
            return null;
        }
        Field f = findField(target.getClass(), fieldName);
        if (f == null) {
            return null;
        }
        try {
            return f.get(target);
        } catch (IllegalAccessException e) {
            return null;
        }
    }

    public static Object getStaticField(Class<?> clazz, String fieldName) {
        Field f = findField(clazz, fieldName);
        if (f == null) {
            throw new IllegalStateException("Static field not found: " + clazz.getName() + "." + fieldName);
        }
        try {
            return f.get(null);
        } catch (IllegalAccessException e) {
            throw new IllegalStateException("Cannot read static field " + fieldName, e);
        }
    }

    public static void setField(Object target, String fieldName, Object value) {
        if (target == null) {
            throw new IllegalArgumentException("Target is null when setting field: " + fieldName);
        }
        Field f = findField(target.getClass(), fieldName);
        if (f == null) {
            throw new IllegalStateException("Field not found: " + target.getClass().getName() + "." + fieldName);
        }
        try {
            f.set(target, coerceValue(f.getType(), value));
        } catch (IllegalAccessException e) {
            throw new IllegalStateException("Cannot write field " + fieldName, e);
        }
    }

    public static void setStaticField(Class<?> clazz, String fieldName, Object value) {
        Field f = findField(clazz, fieldName);
        if (f == null) {
            throw new IllegalStateException("Static field not found: " + clazz.getName() + "." + fieldName);
        }
        try {
            f.set(null, coerceValue(f.getType(), value));
        } catch (IllegalAccessException e) {
            throw new IllegalStateException("Cannot write static field " + fieldName, e);
        }
    }

    public static Object getFieldByType(Object target, Class<?> fieldType) {
        if (target == null) {
            return null;
        }
        Field f = findFieldByType(target.getClass(), fieldType);
        if (f == null) {
            return null;
        }
        try {
            return f.get(target);
        } catch (IllegalAccessException e) {
            return null;
        }
    }

    public static Object getFieldByTypeName(Object target, String typeName) {
        if (target == null) {
            return null;
        }
        Field f = findFieldByTypeName(target.getClass(), typeName);
        if (f == null) {
            return null;
        }
        try {
            return f.get(target);
        } catch (IllegalAccessException e) {
            return null;
        }
    }

    // ==================== 方法查找与调用 ====================

    public static Method findMethod(Class<?> clazz, String methodName, Class<?>... paramTypes) {
        if (clazz == null || methodName == null) {
            return null;
        }
        Class<?>[] pts = paramTypes == null ? new Class<?>[0] : paramTypes;
        String key = buildMethodCacheKey(clazz, methodName, pts);
        Method cached = METHOD_CACHE.get(key);
        if (cached != null) {
            return cached;
        }

        // 1. 精确匹配（沿继承链）
        Class<?> cur = clazz;
        while (cur != null) {
            try {
                Method m = cur.getDeclaredMethod(methodName, pts);
                m.setAccessible(true);
                METHOD_CACHE.put(key, m);
                return m;
            } catch (NoSuchMethodException ignored) {
                cur = cur.getSuperclass();
            }
        }

        // 2. 兼容匹配（含装箱/拆箱与子类型）
        Method best = findCompatibleMethod(clazz, methodName, pts);
        if (best != null) {
            best.setAccessible(true);
            METHOD_CACHE.put(key, best);
        }
        return best;
    }

    public static Method findNoArgMethodReturning(Class<?> clazz, Class<?> returnType) {
        if (clazz == null || returnType == null) {
            return null;
        }
        Class<?> cur = clazz;
        while (cur != null && cur != Object.class) {
            for (Method m : cur.getDeclaredMethods()) {
                if (m.getParameterCount() == 0 && returnType.isAssignableFrom(m.getReturnType())) {
                    m.setAccessible(true);
                    return m;
                }
            }
            cur = cur.getSuperclass();
        }
        return null;
    }

    public static Method findNoArgMethodReturningTypeName(Class<?> clazz, String typeName) {
        if (clazz == null || typeName == null) {
            return null;
        }
        Class<?> cur = clazz;
        while (cur != null && cur != Object.class) {
            for (Method m : cur.getDeclaredMethods()) {
                if (m.getParameterCount() == 0) {
                    Class<?> rt = m.getReturnType();
                    if (rt.getName().equals(typeName) || rt.getSimpleName().equals(typeName)) {
                        m.setAccessible(true);
                        return m;
                    }
                }
            }
            cur = cur.getSuperclass();
        }
        return null;
    }

    public static List<Method> findMethodsBySignature(Class<?> clazz, Class<?> returnType, Class<?>... paramTypes) {
        if (clazz == null) {
            return Collections.emptyList();
        }
        Class<?>[] pts = paramTypes == null ? new Class<?>[0] : paramTypes;
        List<Method> result = new ArrayList<>();
        Class<?> cur = clazz;
        while (cur != null && cur != Object.class) {
            for (Method m : cur.getDeclaredMethods()) {
                if (returnType != null && !returnType.isAssignableFrom(m.getReturnType())) {
                    continue;
                }
                if (paramsMatch(m.getParameterTypes(), pts)) {
                    m.setAccessible(true);
                    result.add(m);
                }
            }
            cur = cur.getSuperclass();
        }
        return result;
    }

    public static Object invoke(Object target, String methodName, Object... args) {
        if (target == null) {
            throw new IllegalArgumentException("Target is null when invoking: " + methodName);
        }
        Object[] actualArgs = args == null ? new Object[0] : args;
        Class<?>[] argTypes = extractArgTypes(actualArgs);
        Method m = findMethod(target.getClass(), methodName, argTypes);
        if (m == null) {
            throw new IllegalStateException("Method not found: " + target.getClass().getName()
                    + "." + methodName + Arrays.toString(argTypes));
        }
        return invokeMethod(target, m, actualArgs);
    }

    public static Object invokeExact(Object target, String methodName, Class<?>[] paramTypes, Object... args) {
        if (target == null) {
            throw new IllegalArgumentException("Target is null when invoking: " + methodName);
        }
        Method m = findMethod(target.getClass(), methodName, paramTypes);
        if (m == null) {
            throw new IllegalStateException("Method not found: " + target.getClass().getName()
                    + "." + methodName + Arrays.toString(paramTypes));
        }
        return invokeMethod(target, m, args == null ? new Object[0] : args);
    }

    public static Object invokeStatic(Class<?> clazz, String methodName, Object... args) {
        if (clazz == null) {
            throw new IllegalArgumentException("Class is null when invoking static: " + methodName);
        }
        Object[] actualArgs = args == null ? new Object[0] : args;
        Class<?>[] argTypes = extractArgTypes(actualArgs);
        Method m = findMethod(clazz, methodName, argTypes);
        if (m == null) {
            throw new IllegalStateException("Static method not found: " + clazz.getName()
                    + "." + methodName + Arrays.toString(argTypes));
        }
        return invokeMethod(null, m, actualArgs);
    }

    public static Object invokeStaticExact(Class<?> clazz, String methodName, Class<?>[] paramTypes, Object... args) {
        if (clazz == null) {
            throw new IllegalArgumentException("Class is null when invoking static: " + methodName);
        }
        Method m = findMethod(clazz, methodName, paramTypes);
        if (m == null) {
            throw new IllegalStateException("Static method not found: " + clazz.getName()
                    + "." + methodName + Arrays.toString(paramTypes));
        }
        return invokeMethod(null, m, args == null ? new Object[0] : args);
    }

    public static Object invokeMethod(Object target, Method method, Object... args) {
        if (method == null) {
            throw new IllegalArgumentException("Method is null");
        }
        try {
            method.setAccessible(true);
            Object[] actualArgs = args == null ? new Object[0] : args;
            Class<?>[] paramTypes = method.getParameterTypes();
            if (paramTypes.length == actualArgs.length) {
                Object[] coerced = new Object[actualArgs.length];
                for (int i = 0; i < actualArgs.length; i++) {
                    coerced[i] = coerceValue(paramTypes[i], actualArgs[i]);
                }
                return method.invoke(target, coerced);
            }
            return method.invoke(target, actualArgs);
        } catch (InvocationTargetException e) {
            Throwable cause = e.getTargetException();
            if (cause instanceof RuntimeException) {
                throw (RuntimeException) cause;
            }
            throw new RuntimeException("Invocation failed: " + method.getDeclaringClass().getName()
                    + "." + method.getName() + ": " + (cause != null ? cause.getMessage() : e.getMessage()),
                    cause != null ? cause : e);
        } catch (IllegalAccessException e) {
            throw new IllegalStateException("Cannot access method: " + method.getName(), e);
        }
    }

    /**
     * 依次尝试多个候选无参方法名，返回第一个存在的方法的调用结果。
     */
    public static Object tryInvokeAny(Object target, String... methodNames) {
        if (target == null || methodNames == null) {
            return null;
        }
        for (String name : methodNames) {
            Method m = findMethod(target.getClass(), name);
            if (m != null) {
                return invokeMethod(target, m);
            }
        }
        return null;
    }

    /**
     * 依次尝试多个候选单参 setter 方法名，返回是否成功调用。
     */
    public static boolean tryInvokeSetter(Object target, Object value, String... methodNames) {
        if (target == null || methodNames == null) {
            return false;
        }
        Class<?> argType = value == null ? null : value.getClass();
        for (String name : methodNames) {
            Method m = findMethod(target.getClass(), name, argType);
            if (m != null) {
                invokeMethod(target, m, value);
                return true;
            }
        }
        return false;
    }

    public static boolean hasMethod(Class<?> clazz, String methodName, Class<?>... paramTypes) {
        return findMethod(clazz, methodName, paramTypes) != null;
    }

    // ==================== 构造器 ====================

    public static Object newInstance(Class<?> clazz, Object... args) {
        if (clazz == null) {
            throw new IllegalArgumentException("Class is null");
        }
        Object[] actualArgs = args == null ? new Object[0] : args;
        Class<?>[] argTypes = extractArgTypes(actualArgs);
        Constructor<?> matched = findConstructor(clazz, argTypes);
        if (matched == null) {
            throw new IllegalStateException("Constructor not found: " + clazz.getName() + Arrays.toString(argTypes));
        }
        return invokeConstructor(matched, actualArgs);
    }

    public static Object newInstanceExact(Class<?> clazz, Class<?>[] paramTypes, Object... args) {
        if (clazz == null) {
            throw new IllegalArgumentException("Class is null");
        }
        try {
            Constructor<?> c = clazz.getDeclaredConstructor(paramTypes == null ? new Class<?>[0] : paramTypes);
            c.setAccessible(true);
            return invokeConstructor(c, args == null ? new Object[0] : args);
        } catch (NoSuchMethodException e) {
            throw new IllegalStateException("Constructor not found: " + clazz.getName() + Arrays.toString(paramTypes), e);
        }
    }

    private static Constructor<?> findConstructor(Class<?> clazz, Class<?>[] argTypes) {
        try {
            Constructor<?> c = clazz.getDeclaredConstructor(argTypes);
            c.setAccessible(true);
            return c;
        } catch (NoSuchMethodException ignored) {
        }
        for (Constructor<?> c : clazz.getDeclaredConstructors()) {
            if (paramsMatch(c.getParameterTypes(), argTypes)) {
                c.setAccessible(true);
                return c;
            }
        }
        return null;
    }

    private static Object invokeConstructor(Constructor<?> c, Object[] args) {
        try {
            Class<?>[] paramTypes = c.getParameterTypes();
            Object[] coerced = new Object[args.length];
            for (int i = 0; i < args.length; i++) {
                coerced[i] = coerceValue(paramTypes[i], args[i]);
            }
            return c.newInstance(coerced);
        } catch (InvocationTargetException e) {
            Throwable cause = e.getTargetException();
            if (cause instanceof RuntimeException) {
                throw (RuntimeException) cause;
            }
            throw new RuntimeException("Constructor failed: " + c.getDeclaringClass().getName(), cause != null ? cause : e);
        } catch (InstantiationException | IllegalAccessException e) {
            throw new IllegalStateException("Cannot instantiate: " + c.getDeclaringClass().getName(), e);
        }
    }

    // ==================== Swing EDT 安全调用 ====================

    public static <T> T runOnEdtIfNeeded(Callable<T> task) {
        try {
            if (EventQueue.isDispatchThread()) {
                return task.call();
            }
            AtomicReference<T> resultRef = new AtomicReference<>();
            AtomicReference<Throwable> errorRef = new AtomicReference<>();
            EventQueue.invokeAndWait(() -> {
                try {
                    resultRef.set(task.call());
                } catch (Throwable t) {
                    errorRef.set(t);
                }
            });
            if (errorRef.get() != null) {
                Throwable t = errorRef.get();
                if (t instanceof RuntimeException) {
                    throw (RuntimeException) t;
                }
                throw new RuntimeException(t);
            }
            return resultRef.get();
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new RuntimeException("EDT execution failed: " + e.getMessage(), e);
        }
    }

    // ==================== 调试与自省 ====================

    public static Map<String, Object> inspectFields(Object obj) {
        Map<String, Object> map = new LinkedHashMap<>();
        if (obj == null) {
            return map;
        }
        Class<?> cur = obj.getClass();
        while (cur != null && cur != Object.class) {
            for (Field f : cur.getDeclaredFields()) {
                if (Modifier.isStatic(f.getModifiers())) {
                    continue;
                }
                f.setAccessible(true);
                try {
                    Object val = f.get(obj);
                    map.putIfAbsent(f.getName(), val == null ? null : String.valueOf(val));
                } catch (IllegalAccessException ignored) {
                }
            }
            cur = cur.getSuperclass();
        }
        return map;
    }

    // ==================== 跨版本自发现：包扫描 / Lombok / 字段顺序 ====================

    /**
     * 扫描指定包下的直接顶层/内部类（不含子包）。
     * 同时支持 JPMS 命名模块（Charles 5.x）与普通 JAR/Classpath（Charles 4.x）。
     */
    public static List<Class<?>> scanPackageClasses(Class<?> anchorClass, String packageName) {
        if (anchorClass == null || packageName == null || packageName.isEmpty()) {
            return Collections.emptyList();
        }
        String cacheKey = anchorClass.getName() + "|" + packageName;
        List<Class<?>> cached = PACKAGE_CLASS_CACHE.get(cacheKey);
        if (cached != null) {
            return cached;
        }

        ClassLoader cl = anchorClass.getClassLoader();
        String prefix = packageName.replace('.', '/') + "/";
        Set<String> classNames = new LinkedHashSet<>();

        // 1. 优先从 JPMS ModuleLayer 扫描（Charles 5.x 模块化 JRE）
        try {
            Module mod = anchorClass.getModule();
            if (mod != null && mod.isNamed() && mod.getLayer() != null) {
                Optional<ResolvedModule> resolved = mod.getLayer().configuration().findModule(mod.getName());
                if (resolved.isPresent()) {
                    ModuleReference ref = resolved.get().reference();
                    try (ModuleReader reader = ref.open(); Stream<String> entries = reader.list()) {
                        entries.forEach(entry -> collectDirectClass(entry, prefix, classNames));
                    }
                }
            }
        } catch (Throwable ignored) {
        }

        // 2. 降级从 CodeSource JAR 文件扫描（Charles 4.x 或非模块化部署）
        if (classNames.isEmpty()) {
            try {
                CodeSource cs = anchorClass.getProtectionDomain() != null
                        ? anchorClass.getProtectionDomain().getCodeSource() : null;
                URL loc = cs != null ? cs.getLocation() : null;
                if (loc != null) {
                    URI uri = loc.toURI();
                    if ("file".equalsIgnoreCase(uri.getScheme())) {
                        File f = new File(uri);
                        if (f.isFile() && f.getName().endsWith(".jar")) {
                            try (JarFile jf = new JarFile(f)) {
                                Enumeration<JarEntry> en = jf.entries();
                                while (en.hasMoreElements()) {
                                    collectDirectClass(en.nextElement().getName(), prefix, classNames);
                                }
                            }
                        }
                    }
                }
            } catch (Throwable ignored) {
            }
        }

        List<Class<?>> classes = new ArrayList<>();
        for (String name : classNames) {
            Class<?> c = loadClass(name, cl);
            if (c != null) {
                classes.add(c);
            }
        }
        List<Class<?>> unmod = Collections.unmodifiableList(classes);
        PACKAGE_CLASS_CACHE.put(cacheKey, unmod);
        return unmod;
    }

    private static void collectDirectClass(String entry, String prefix, Set<String> out) {
        if (entry == null || !entry.startsWith(prefix) || !entry.endsWith(".class")) return;
        String rest = entry.substring(prefix.length());
        if (rest.contains("/")) return; // 仅限当前包，不进子包
        if ("package-info.class".equals(rest) || "module-info.class".equals(rest)) return;
        String clsName = entry.substring(0, entry.length() - 6).replace('/', '.');
        out.add(clsName);
    }

    /**
     * 获取类自身声明的所有非 static、非 synthetic 实例字段（严格保持字节码声明顺序）。
     */
    public static List<Field> getDeclaredInstanceFields(Class<?> clazz) {
        List<Field> list = new ArrayList<>();
        if (clazz == null) return list;
        for (Field f : clazz.getDeclaredFields()) {
            if (Modifier.isStatic(f.getModifiers()) || f.isSynthetic()) continue;
            f.setAccessible(true);
            list.add(f);
        }
        return list;
    }

    /**
     * 获取指定类型的第 index 个（0-based）非 static 声明字段。
     */
    public static Field findInstanceFieldByTypeIndex(Class<?> clazz, Class<?> type, int index) {
        int count = 0;
        for (Field f : getDeclaredInstanceFields(clazz)) {
            if (type.isAssignableFrom(f.getType()) || f.getType() == type) {
                if (count == index) return f;
                count++;
            }
        }
        return null;
    }

    public static Object getFieldByTypeIndex(Object target, Class<?> type, int index) {
        if (target == null) return null;
        Field f = findInstanceFieldByTypeIndex(target.getClass(), type, index);
        if (f == null) {
            throw new IllegalStateException("Field not found by type/index: "
                    + target.getClass().getName() + " type=" + type.getSimpleName() + " index=" + index);
        }
        try {
            return f.get(target);
        } catch (IllegalAccessException e) {
            throw new IllegalStateException(e);
        }
    }

    public static void setFieldByTypeIndex(Object target, Class<?> type, int index, Object value) {
        if (target == null) return;
        Field f = findInstanceFieldByTypeIndex(target.getClass(), type, index);
        if (f == null) {
            throw new IllegalStateException("Field not found by type/index: "
                    + target.getClass().getName() + " type=" + type.getSimpleName() + " index=" + index);
        }
        try {
            f.set(target, coerceValue(f.getType(), value));
        } catch (IllegalAccessException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * 从 List<T> 字段的泛型签名提取元素类 T。
     */
    public static Class<?> getListElementClass(Field listField) {
        if (listField == null) return null;
        Type generic = listField.getGenericType();
        if (generic instanceof ParameterizedType) {
            Type[] args = ((ParameterizedType) generic).getActualTypeArguments();
            if (args.length > 0 && args[0] instanceof Class<?>) {
                return (Class<?>) args[0];
            }
        }
        return null;
    }

    /**
     * 查找类中唯一或第一个 List 字段。
     */
    public static Field findFirstListField(Class<?> clazz) {
        Class<?> cur = clazz;
        while (cur != null && cur != Object.class) {
            for (Field f : getDeclaredInstanceFields(cur)) {
                if (List.class.isAssignableFrom(f.getType())) {
                    return f;
                }
            }
            cur = cur.getSuperclass();
        }
        return null;
    }

    /**
     * 解析 Lombok @ToString 生成的 "ClassName(field1=val1, field2=val2, ...)"，
     * 将真实未混淆字段名映射到类声明的非 static Field（缓存）。
     */
    public static Map<String, Field> getLombokFieldMap(Object instance) {
        if (instance == null) return Collections.emptyMap();
        Class<?> clazz = instance.getClass();
        Map<String, Field> cached = LOMBOK_FIELD_CACHE.get(clazz);
        if (cached != null) return cached;

        Map<String, Field> map = new LinkedHashMap<>();
        try {
            String str = instance.toString();
            List<String> names = parseLombokTopLevelFieldNames(str);
            List<Field> fields = getDeclaredInstanceFields(clazz);
            if (!names.isEmpty() && names.size() == fields.size()) {
                for (int i = 0; i < names.size(); i++) {
                    map.put(names.get(i), fields.get(i));
                }
            }
        } catch (Throwable ignored) {
        }
        if (!map.isEmpty()) {
            LOMBOK_FIELD_CACHE.put(clazz, Collections.unmodifiableMap(map));
        }
        return map;
    }

    public static Object getLombokField(Object target, String realFieldName) {
        if (target == null) return null;
        Field f = getLombokFieldMap(target).get(realFieldName);
        if (f == null) {
            f = findField(target.getClass(), realFieldName);
        }
        if (f == null) {
            throw new IllegalStateException("Lombok field not found: " + target.getClass().getName() + "." + realFieldName);
        }
        try {
            return f.get(target);
        } catch (IllegalAccessException e) {
            throw new IllegalStateException(e);
        }
    }

    public static void setLombokField(Object target, String realFieldName, Object value) {
        if (target == null) return;
        Field f = getLombokFieldMap(target).get(realFieldName);
        if (f == null) {
            f = findField(target.getClass(), realFieldName);
        }
        if (f == null) {
            throw new IllegalStateException("Lombok field not found: " + target.getClass().getName() + "." + realFieldName);
        }
        try {
            f.set(target, coerceValue(f.getType(), value));
        } catch (IllegalAccessException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * 解析 "SimpleName(a=..., b=[...], c=Sub(x=1, y=2), d=...)" 的顶层字段名列表。
     */
    private static List<String> parseLombokTopLevelFieldNames(String s) {
        if (s == null) return Collections.emptyList();
        int open = s.indexOf('(');
        int close = s.lastIndexOf(')');
        if (open <= 0 || close <= open) return Collections.emptyList();
        String inner = s.substring(open + 1, close);
        List<String> names = new ArrayList<>();
        int depth = 0;
        int segStart = 0;
        for (int i = 0; i <= inner.length(); i++) {
            char c = i < inner.length() ? inner.charAt(i) : ',';
            if (c == '(' || c == '[' || c == '{') {
                depth++;
            } else if (c == ')' || c == ']' || c == '}') {
                if (depth > 0) depth--;
            } else if (c == ',' && depth == 0) {
                String part = inner.substring(segStart, i).trim();
                int eq = part.indexOf('=');
                if (eq > 0) {
                    String fname = part.substring(0, eq).trim();
                    if (!fname.isEmpty() && !fname.contains(" ")) {
                        names.add(fname);
                    }
                }
                segStart = i + 1;
            }
        }
        return names;
    }

    /**
     * 按修饰符、返回类型、参数类型查找声明的 public 方法（严格保持字节码声明顺序）。
     */
    public static List<Method> findPublicDeclaredMethods(Class<?> clazz, boolean isStatic,
                                                         Class<?> returnType, Class<?>... paramTypes) {
        if (clazz == null) return Collections.emptyList();
        Class<?>[] pts = paramTypes == null ? new Class<?>[0] : paramTypes;
        List<Method> result = new ArrayList<>();
        for (Method m : clazz.getDeclaredMethods()) {
            if (!Modifier.isPublic(m.getModifiers())) continue;
            if (Modifier.isStatic(m.getModifiers()) != isStatic) continue;
            if (returnType != null && m.getReturnType() != returnType && !returnType.isAssignableFrom(m.getReturnType())) {
                continue;
            }
            if (paramsMatch(m.getParameterTypes(), pts)) {
                m.setAccessible(true);
                result.add(m);
            }
        }
        return result;
    }

    // ==================== 内部类型匹配工具 ====================

    private static Class<?>[] extractArgTypes(Object[] args) {
        Class<?>[] types = new Class<?>[args.length];
        for (int i = 0; i < args.length; i++) {
            types[i] = args[i] == null ? null : args[i].getClass();
        }
        return types;
    }

    private static Method findCompatibleMethod(Class<?> clazz, String methodName, Class<?>[] argTypes) {
        Class<?> cur = clazz;
        while (cur != null) {
            for (Method m : cur.getDeclaredMethods()) {
                if (m.getName().equals(methodName) && paramsMatch(m.getParameterTypes(), argTypes)) {
                    return m;
                }
            }
            cur = cur.getSuperclass();
        }
        // 也搜索接口的默认方法或公共方法
        for (Method m : clazz.getMethods()) {
            if (m.getName().equals(methodName) && paramsMatch(m.getParameterTypes(), argTypes)) {
                return m;
            }
        }
        return null;
    }

    private static boolean paramsMatch(Class<?>[] paramTypes, Class<?>[] argTypes) {
        if (paramTypes.length != argTypes.length) {
            return false;
        }
        for (int i = 0; i < paramTypes.length; i++) {
            if (!isAssignable(paramTypes[i], argTypes[i])) {
                return false;
            }
        }
        return true;
    }

    public static boolean isAssignable(Class<?> paramType, Class<?> argType) {
        if (argType == null) {
            return !paramType.isPrimitive();
        }
        if (paramType.isAssignableFrom(argType)) {
            return true;
        }
        if (paramType.isPrimitive()) {
            Class<?> wrapper = PRIMITIVE_TO_WRAPPER.get(paramType);
            if (wrapper != null && wrapper.isAssignableFrom(argType)) {
                return true;
            }
            // 允许数字类型宽化或 Number 传入基本数字类型
            if (Number.class.isAssignableFrom(argType) && paramType != boolean.class && paramType != char.class) {
                return true;
            }
        } else if (argType.isPrimitive()) {
            Class<?> wrapper = PRIMITIVE_TO_WRAPPER.get(argType);
            if (wrapper != null && paramType.isAssignableFrom(wrapper)) {
                return true;
            }
        }
        return false;
    }

    private static Object coerceValue(Class<?> targetType, Object value) {
        if (value == null) {
            return null;
        }
        if (targetType.isInstance(value)) {
            return value;
        }
        if (value instanceof Number) {
            Number num = (Number) value;
            if (targetType == int.class || targetType == Integer.class) {
                return num.intValue();
            }
            if (targetType == long.class || targetType == Long.class) {
                return num.longValue();
            }
            if (targetType == double.class || targetType == Double.class) {
                return num.doubleValue();
            }
            if (targetType == float.class || targetType == Float.class) {
                return num.floatValue();
            }
            if (targetType == short.class || targetType == Short.class) {
                return num.shortValue();
            }
            if (targetType == byte.class || targetType == Byte.class) {
                return num.byteValue();
            }
        }
        return value;
    }

    private static String buildMethodCacheKey(Class<?> clazz, String name, Class<?>[] paramTypes) {
        StringBuilder sb = new StringBuilder(clazz.getName()).append('#').append(name).append('(');
        for (int i = 0; i < paramTypes.length; i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append(paramTypes[i] == null ? "null" : paramTypes[i].getName());
        }
        sb.append(')');
        return sb.toString();
    }
}
