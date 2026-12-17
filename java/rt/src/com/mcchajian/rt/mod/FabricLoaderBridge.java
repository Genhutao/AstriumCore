package com.mcchajian.rt.mod;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * {@link FabricLoaderApiClassLoader} 合成类的运行时后端：把 {@code FabricLoader} /
 * {@code ModContainer} / {@code ModMetadata} / {@code Version} 等调用映射到本运行时真实的模组元数据
 * 与版本比较器（{@link VersionRange}），不返回伪造的"已加载"结果。
 *
 * <p>由 {@link ModLoader} 在发现/排序完成后调用 {@link #configure} 注入当前模组集合与目录。</p>
 */
public final class FabricLoaderBridge {

    private static FabricLoaderApiClassLoader apiLoader;
    private static Path gameDir = Path.of(".").toAbsolutePath().normalize();
    private static Path configDir = gameDir.resolve("config");
    private static String rawGameVersion = "1.21.11";
    private static String runtimeNamespace = "intermediary";
    private static final Map<String, ModMetadata> BY_ID = new LinkedHashMap<String, ModMetadata>();
    private static final Map<String, String> ALIASES = new LinkedHashMap<String, String>();

    private FabricLoaderBridge() {
    }

    public static synchronized void configure(final FabricLoaderApiClassLoader loader, final Path game,
                                       final Path config, final String mcVersion,
                                       final String namespace, final List<ModMetadata> mods) {
        apiLoader = loader;
        gameDir = game == null ? Path.of(".").toAbsolutePath().normalize() : game;
        configDir = config == null ? gameDir.resolve("config") : config;
        rawGameVersion = mcVersion == null || mcVersion.isEmpty() ? "1.21.11" : mcVersion;
        runtimeNamespace = namespace == null || namespace.isEmpty() ? "intermediary" : namespace;
        BY_ID.clear();
        ALIASES.clear();
        for (ModMetadata mod : mods) {
            BY_ID.put(mod.id, mod);
            for (String alias : mod.provides) {
                ALIASES.putIfAbsent(alias, mod.id);
            }
        }
    }

    public static synchronized void reset() {
        BY_ID.clear();
        ALIASES.clear();
        apiLoader = null;
    }

    private static ModMetadata lookup(final String id) {
        if (id == null) {
            return null;
        }
        ModMetadata direct = BY_ID.get(id);
        if (direct != null) {
            return direct;
        }
        String alias = ALIASES.get(id);
        return alias == null ? null : BY_ID.get(alias);
    }

    // ------------------------------------------------------------------ FabricLoader methods

    public static synchronized boolean isModLoaded(final String id) {
        return lookup(id) != null;
    }

    public static synchronized Optional<Object> getModContainer(final String id) {
        ModMetadata mod = lookup(id);
        return mod == null ? Optional.empty() : Optional.of(containerProxy(mod));
    }

    public static synchronized Collection<Object> getAllMods() {
        List<Object> out = new ArrayList<Object>();
        for (ModMetadata mod : BY_ID.values()) {
            out.add(containerProxy(mod));
        }
        return out;
    }

    public static List<Object> getEntrypointContainers(final String key, final Class<?> type) {
        return Collections.emptyList();
    }

    public static List<Object> getEntrypoints(final String key, final Class<?> type) {
        return Collections.emptyList();
    }

    public static Object getMappingResolver() {
        return Proxy.newProxyInstance(apiLoader, api("net.fabricmc.loader.api.MappingResolver"),
                new InvocationHandler() {
                    @Override
                    public Object invoke(Object proxy, Method method, Object[] args) {
                        switch (method.getName()) {
                            case "getCurrentRuntimeNamespace":
                                return runtimeNamespace;
                            case "mapClassName":
                            case "unmapClassName":
                                // (namespace, className)
                                return args != null && args.length > 1 ? args[1] : null;
                            case "mapMethodName":
                            case "mapFieldName":
                                // (namespace, owner, name, descriptor): the MEMBER name is args[2].
                                // Returning args[1] (the owner class name) made callers do
                                // getDeclaredMethod("net.minecraft.class_4970") -> NoSuchMethodException.
                                return args != null && args.length > 2 ? args[2] : null;
                            case "toString":
                                return "MappingResolver[" + runtimeNamespace + "]";
                            case "hashCode":
                                return System.identityHashCode(proxy);
                            case "equals":
                                return proxy == args[0];
                            default:
                                throw new UnsupportedOperationException("MappingResolver." + method.getName());
                        }
                    }
                });
    }

    public static Path getGameDir() {
        return gameDir;
    }

    public static Path getConfigDir() {
        // Fabric provides an existing directory on first access. Some mods open
        // their JSON file directly, and never populate their settings if that fails.
        final Path dir = configDir;
        try {
            return Files.isDirectory(dir) ? dir : Files.createDirectories(dir);
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot create Fabric config directory: " + dir, e);
        }
    }

    public static String getRawGameVersion() {
        return rawGameVersion;
    }

    public static Object parseVersion(final String text) {
        final String value = text == null ? "" : text.trim();
        return Proxy.newProxyInstance(apiLoader, api("net.fabricmc.loader.api.Version"),
                new InvocationHandler() {
                    @Override
                    public Object invoke(Object proxy, Method method, Object[] args) {
                        switch (method.getName()) {
                            case "getFriendlyString":
                            case "toString":
                                return value;
                            case "compareTo":
                                return Integer.valueOf(VersionRange.compare(value, friendlyVersion(args[0])));
                            case "hashCode":
                                return Integer.valueOf(value.hashCode());
                            case "equals":
                                return args != null && args.length == 1
                                        && value.equals(friendlyVersion(args[0]));
                            default:
                                throw new UnsupportedOperationException("Version." + method.getName());
                        }
                    }
                });
    }

    public static Object parsePredicate(final String pattern) {
        final String text = pattern == null ? "" : pattern.trim();
        return Proxy.newProxyInstance(apiLoader,
                api("net.fabricmc.loader.api.metadata.version.VersionPredicate"),
                new InvocationHandler() {
                    @Override
                    public Object invoke(Object proxy, Method method, Object[] args) {
                        switch (method.getName()) {
                            case "test":
                                try {
                                    return Boolean.valueOf(VersionRange.matches(text,
                                            friendlyVersion(args == null || args.length == 0 ? null : args[0])));
                                } catch (RuntimeException e) {
                                    return Boolean.FALSE;
                                }
                            case "toString":
                                return text;
                            case "hashCode":
                                return Integer.valueOf(text.hashCode());
                            case "equals":
                                return args != null && args.length == 1 && text.equals(String.valueOf(args[0]));
                            default:
                                throw new UnsupportedOperationException("VersionPredicate." + method.getName());
                        }
                    }
                });
    }

    private static String friendlyVersion(final Object value) {
        if (value == null) {
            return "";
        }
        if (value instanceof String) {
            return (String) value;
        }
        try {
            Method friendly = value.getClass().getMethod("getFriendlyString");
            Object result = friendly.invoke(value);
            return result == null ? "" : result.toString();
        } catch (ReflectiveOperationException e) {
            return value.toString();
        }
    }

    // ------------------------------------------------------------------ container / metadata proxies

    private static Object containerProxy(final ModMetadata mod) {
        return Proxy.newProxyInstance(apiLoader, api("net.fabricmc.loader.api.ModContainer"),
                new InvocationHandler() {
                    @Override
                    public Object invoke(Object proxy, Method method, Object[] args) {
                        switch (method.getName()) {
                            case "getMetadata":
                                return metadataProxy(mod);
                            case "getRootPath":
                                return mod.jar;
                            case "getRootPaths":
                                return Collections.singletonList(mod.jar);
                            case "findPath":
                                return Optional.empty();
                            case "getContainedMods":
                                return Collections.singletonList(proxy);
                            case "toString":
                                return "ModContainer[" + mod.id + "]";
                            case "hashCode":
                                return Integer.valueOf(mod.id.hashCode());
                            case "equals":
                                return proxy == (args == null ? null : args[0]);
                            default:
                                throw new UnsupportedOperationException("ModContainer." + method.getName());
                        }
                    }
                });
    }

    private static Object metadataProxy(final ModMetadata mod) {
        return Proxy.newProxyInstance(apiLoader, api("net.fabricmc.loader.api.metadata.ModMetadata"),
                new InvocationHandler() {
                    @Override
                    public Object invoke(Object proxy, Method method, Object[] args) {
                        switch (method.getName()) {
                            case "getId":
                                return mod.id;
                            case "getName":
                                return mod.name;
                            case "getVersion":
                                return parseVersion(mod.version);
                            case "getDescription":
                                return mod.description;
                            case "getAuthors":
                            case "getContributors":
                            case "getLicense":
                            case "getDependencies":
                                return Collections.emptyList();
                            case "getContact":
                                return contactProxy();
                            case "getCustomValue":
                                return null;
                            case "containsCustomValue":
                                return Boolean.FALSE;
                            case "getIconPath":
                                return Optional.empty();
                            case "toString":
                                return "ModMetadata[" + mod.id + "@" + mod.version + "]";
                            case "hashCode":
                                return Integer.valueOf(mod.id.hashCode());
                            case "equals":
                                return proxy == (args == null ? null : args[0]);
                            default:
                                throw new UnsupportedOperationException("ModMetadata." + method.getName());
                        }
                    }
                });
    }

    private static Object contactProxy() {
        return Proxy.newProxyInstance(apiLoader,
                api("net.fabricmc.loader.api.metadata.ContactInformation"),
                new InvocationHandler() {
                    @Override
                    public Object invoke(Object proxy, Method method, Object[] args) {
                        switch (method.getName()) {
                            case "get":
                                return Optional.empty();
                            case "asMap":
                                return Collections.emptyMap();
                            case "toString":
                                return "ContactInformation[]";
                            case "hashCode":
                                return Integer.valueOf(0);
                            case "equals":
                                return proxy == (args == null ? null : args[0]);
                            default:
                                throw new UnsupportedOperationException("ContactInformation." + method.getName());
                        }
                    }
                });
    }

    // ------------------------------------------------------------------ misc bridge hooks

    public static Object languageAdapterCreate(final Object container, final String className,
                                        final Class<?> type) {
        try {
            Class<?> cls = Class.forName(className, true,
                    type == null ? FabricLoaderBridge.class.getClassLoader() : type.getClassLoader());
            java.lang.reflect.Constructor<?> ctor = cls.getDeclaredConstructor();
            ctor.setAccessible(true);
            return ctor.newInstance();
        } catch (ReflectiveOperationException e) {
            throw new RuntimeException("language adapter cannot instantiate " + className + ": " + e, e);
        }
    }

    public static Object unsupportedMetadata() {
        throw new UnsupportedOperationException("ModContainerImpl.getMetadata is not backed by a real mod");
    }

    public static Path unsupportedPath() {
        throw new UnsupportedOperationException("ModContainerImpl.getRootPath is not backed by a real mod");
    }

    public static List<Object> emptyList() {
        return Collections.emptyList();
    }

    public static Optional<Object> emptyOptional(final String ignored) {
        return Optional.empty();
    }

    public static Collection<Object> emptyCollection() {
        return Collections.emptyList();
    }

    // ------------------------------------------------------------------ proxy interface loading

    private static Class<?>[] api(final String dotted) {
        return new Class<?>[] {apiClass(dotted)};
    }

    private static Class<?> apiClass(final String dotted) {
        try {
            return Class.forName(dotted, false, apiLoader);
        } catch (ClassNotFoundException e) {
            throw new IllegalStateException("Fabric Loader API class not generated: " + dotted, e);
        }
    }
}
