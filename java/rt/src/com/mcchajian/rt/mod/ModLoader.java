package com.mcchajian.rt.mod;

import java.io.File;
import java.io.IOException;
import java.lang.reflect.Constructor;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import com.mcchajian.rt.mod.forge.ForgeModContext;
import com.mcchajian.rt.mod.forge.ForgeRuntime;

/**
 * <b>Fabric / Forge / NeoForge 模组加载器</b>（宿主入口）。
 *
 * <p>职责：发现 mods 目录里的 jar → 解析元数据（{@code fabric.mod.json} /
 * {@code META-INF/mods.toml} / {@code META-INF/neoforge.mods.toml}）→ 依赖校验与拓扑排序 →
 * 先注册全部 mixin 配置 → 再加载模组类并执行入口点 → 关闭时逆序卸载。</p>
 *
 * <h2>加载流程</h2>
 * <pre>
 *   discover(modsDir)   扫描 *.jar，解析元数据，environment=client 的 mod 跳过
 *   loadAll()           依赖解析（缺依赖/版本/环 → 明确失败）→ 生成 load order
 *                       → ModMixinBinder 注册全部 mixin 配置 → 预加载并变换影子类
 *                       → 为模组或 Fabric 嵌套组建 URLClassLoader（按命名空间使用影子树）
 *   initializeAll()     Fabric：main(ModInitializer.onInitialize) + server(onInitializeServer)
 *                       Forge/NeoForge：阶段 A 扫 @Mod → 构造（构造器注入）→ 注册 @EventBusSubscriber；
 *                       阶段 B 派发 RegisterEvent → FMLCommonSetupEvent →
 *                       FMLDedicatedServerSetupEvent → FMLLoadCompleteEvent
 *   shutdownAll()       逆序关闭 class loader / 关闭 mixin binder
 * </pre>
 *
 * <p><b>零输出契约</b>：未设置 {@code MCCHAJIAN_MODS_DIR}（且没有
 * {@code -Dmcchajian.mods.dir}）时 {@link #start()} 立刻返回 0，<b>不打印任何一行</b>，
 * 既有门禁输出逐字不变。目录存在但为空时打印 discovered=0 一行汇总。</p>
 *
 * <p><b>失败不静默、不崩服务端</b>：坏 jar、坏元数据、缺依赖、循环依赖、mixin 变换失败、
 * 入口点异常都转成 {@code [mod] ERROR}/{@code [mod] FAILED} 行并继续处理其它模组；最后
 * {@code [mod] summary ...} 汇总。</p>
 *
 * <p><b>Forge/NeoForge 运行时等价层</b>：本实现手搓了最小 FML 事件总线与 API 面
 * （{@code net.minecraftforge.**} / {@code net.neoforged.**}，见 {@code ForgeRuntime}），
 * 依赖 Forge 类的模组可以真正构造并收到生命周期事件。仍然缺失的 Forge/NeoForge API 类会明确报
 * "缺 xxx（本实现未覆盖）"；缺失的 Minecraft/NMS 类会明确报"缺 xxx（未生成 NMS 影子类）"，
 * 不会以裸 {@code ClassNotFoundException} 形式失败。</p>
 */
public final class ModLoader {

    /** 模组目录环境变量（宿主 main.cpp 在 JVM 创建前设置）。 */
    public static final String ENV_MODS_DIR = "MCCHAJIAN_MODS_DIR";
    /** 单测/调试覆盖：模组目录。 */
    public static final String PROP_MODS_DIR = "mcchajian.mods.dir";
    /** 影子树根目录环境变量（目录或 jar）。 */
    public static final String ENV_SHADOW_DIR = "MCCHAJIAN_SHADOW_DIR";
    /** 单测/调试覆盖：影子树根目录。 */
    public static final String PROP_SHADOW_DIR = "mcchajian.shadow.dir";
    /** 宿主声明的 MC 版本（供 depends.minecraft 校验）。 */
    public static final String ENV_MC_VERSION = "MCCHAJIAN_MC_VERSION";
    /** 单测/调试覆盖：MC 版本。 */
    public static final String PROP_MC_VERSION = "mcchajian.mc.version";

    /** 本实现提供的 Fabric Loader 版本（depends.fabricloader 校验用）。 */
    public static final String FABRIC_LOADER_VERSION = "0.16.9";
    /** 本实现提供的 Forge 版本（mods.toml loaderVersion / depends.forge 校验用）。 */
    public static final String FORGE_LOADER_VERSION = "61.0.0";
    /** 本实现提供的 NeoForge 版本。 */
    public static final String NEOFORGE_LOADER_VERSION = "21.11.0";

    private static final String PREFIX = "[mod] ";

    /** 全部已解析 mod（含被 environment 跳过的）。 */
    private static final List<ModMetadata> ALL_MODS = new ArrayList<ModMetadata>();
    /** 服务端需要加载的 mod（environment != client）。 */
    private static final List<ModMetadata> ACTIVE_MODS = new ArrayList<ModMetadata>();
    /** 发现到的 jar（含无 mod 的失败 jar 不在此列）。 */
    private static final List<ModDiscoverer.JarUnit> JARS = new ArrayList<ModDiscoverer.JarUnit>();
    /** 依赖解析后的加载顺序（modId）。 */
    private static final List<String> ORDER = new ArrayList<String>();
    /** 已建 class loader 的 mod。 */
    private static final Map<String, LoadedMod> LOADED = new LinkedHashMap<String, LoadedMod>();
    /** modId -> 失败原因（不加载）。 */
    private static final Map<String, String> FAILURES = new LinkedHashMap<String, String>();
    /** jar 级失败数（坏 jar / 坏元数据 / 未识别格式）。 */
    private static int jarFailures;

    private static ModMixinBinder mixinBinder;
    /**
     * P2-03：三命名空间影子树的懒加载层。只有出现对应命名空间的模组 jar 时才打开该树；
     * 默认（无模组）启动时连实例都不会创建。 */
    private static NamespaceShadowLayers shadowLayers;
    /** 已打开的命名空间 -> mixin 接线（named 永远在这张表里，intermediary/SRG 按需加入）。 */
    private static final Map<ShadowNamespace.Kind, ModMixinBinder> BINDERS =
            new LinkedHashMap<ShadowNamespace.Kind, ModMixinBinder>();
    /** modId -> 命名空间（构建期映射决定，由 jar 常量池探测）。 */
    private static final Map<String, ShadowNamespace.Kind> NS_BY_MOD =
            new LinkedHashMap<String, ShadowNamespace.Kind>();
    /** 命名空间 -> Fabric API 最小面类加载器（P2-02；按需创建，仅在该命名空间有模组时）。 */
    private static final Map<ShadowNamespace.Kind, FabricApiClassLoader> API_LOADERS =
            new LinkedHashMap<ShadowNamespace.Kind, FabricApiClassLoader>();
    private static Path modsDir;
    private static ModDiscoverer.Discovery discovery;
    private static int parsedMods;
    private static int skippedMods;
    private static boolean started;
    private static boolean loadAttempted;
    private static final Map<Path, Boolean> JAR_MIXIN_CACHE = new LinkedHashMap<Path, Boolean>();
    private static final Map<Path, List<AnnotationScanner.ModClass>> MOD_CLASS_CACHE =
            new LinkedHashMap<Path, List<AnnotationScanner.ModClass>>();
    /** 已构造的 Forge/NeoForge 运行时上下文（modId -> 上下文；阶段 B 派发生命周期用）。 */
    private static final Map<String, ForgeModContext> FORGE_CONTEXTS =
            new LinkedHashMap<String, ForgeModContext>();
    /** 已选中的 @Mod 类（modId -> 扫描结果；init 日志用）。 */
    private static final Map<String, AnnotationScanner.ModClass> FORGE_MOD_CLASSES =
            new LinkedHashMap<String, AnnotationScanner.ModClass>();

    private ModLoader() {
    }

    /** 一个已加载 mod：元数据 + 独立 class loader。 */
    private static final class LoadedMod {
        final ModMetadata meta;
        final ModClassLoader classLoader;
        boolean initialized;

        LoadedMod(final ModMetadata meta, final ModClassLoader classLoader) {
            this.meta = meta;
            this.classLoader = classLoader;
        }
    }

    /** 入口点调用描述（Fabric）。 */
    private static final class Entrypoint {
        final String className;
        final String methodName;

        Entrypoint(final String className, final String methodName) {
            this.className = className;
            this.methodName = methodName;
        }
    }

    // ------------------------------------------------------------------ 配置解析

    /** 模组目录：系统属性优先，其次环境变量；都没有返回 null（= 未启用）。 */
    public static File resolveModsDir() {
        final String prop = System.getProperty(PROP_MODS_DIR);
        if (prop != null && !prop.trim().isEmpty()) {
            return new File(prop.trim());
        }
        final String env = System.getenv(ENV_MODS_DIR);
        if (env != null && !env.trim().isEmpty()) {
            return new File(env.trim());
        }
        return null;
    }

    /** 影子树根目录：系统属性 > 环境变量 > classpath 探测 > 仓库默认路径；找不到返回 null。 */
    public static Path resolveShadowRoot() {
        final String prop = System.getProperty(PROP_SHADOW_DIR);
        if (prop != null && !prop.trim().isEmpty()) {
            Path path = Path.of(prop.trim());
            if (Files.exists(path)) {
                return path;
            }
            System.out.println(PREFIX + "ERROR " + PROP_SHADOW_DIR + " 指向的影子树不存在: " + path);
            return null;
        }
        final String env = System.getenv(ENV_SHADOW_DIR);
        if (env != null && !env.trim().isEmpty()) {
            Path path = Path.of(env.trim());
            if (Files.exists(path)) {
                return path;
            }
            System.out.println(PREFIX + "ERROR " + ENV_SHADOW_DIR + " 指向的影子树不存在: " + path);
            return null;
        }
        Path fromClasspath = shadowRootFromClasspath();
        if (fromClasspath != null) {
            return fromClasspath;
        }
        for (String candidate : new String[] {
                "tools/codegen/gen-nms/classes-real-named",
                "tools/codegen/gen-nms/build/tmp/compile-real",
                "tools/codegen/gen-nms/classes-real"}) {
            Path path = Path.of(candidate);
            if (Files.isRegularFile(path.resolve("gen_nms/shadow/ShadowMemory.class"))) {
                return path.toAbsolutePath().normalize();
            }
        }
        return null;
    }

    private static Path shadowRootFromClasspath() {
        String classpath = System.getProperty("java.class.path");
        if (classpath == null || classpath.isEmpty()) {
            return null;
        }
        for (String entry : classpath.split(java.util.regex.Pattern.quote(File.pathSeparator))) {
            if (entry.isEmpty()) {
                continue;
            }
            Path path = Path.of(entry);
            if (Files.isDirectory(path)) {
                if (Files.isRegularFile(path.resolve("gen_nms/shadow/ShadowMemory.class"))
                        && Files.isDirectory(path.resolve("net/minecraft"))) {
                    return path.toAbsolutePath().normalize();
                }
            } else if (Files.isRegularFile(path) && path.getFileName().toString().endsWith(".jar")) {
                if (jarHasShadowMemory(path)) {
                    return path.toAbsolutePath().normalize();
                }
            }
        }
        return null;
    }

    private static boolean jarHasShadowMemory(final Path jar) {
        try (ZipFile zip = new ZipFile(jar.toFile())) {
            return zip.getEntry("gen_nms/shadow/ShadowMemory.class") != null;
        } catch (IOException e) {
            return false;
        }
    }

    // ------------------------------------------------------------------ 生命周期入口

    /**
     * 宿主启动入口：未配置 mods 目录时<b>静默返回 0</b>；否则发现 → 加载 → 初始化。
     *
     * @return 成功初始化的 mod 数
     */
    public static synchronized int start() {
        if (started) {
            shutdownAll();
        }
        final File dir = resolveModsDir();
        if (dir == null) {
            return 0;
        }
        reset();
        modsDir = dir.toPath().toAbsolutePath().normalize();
        started = true;
        try {
            if (!Files.isDirectory(modsDir)) {
                System.out.println(PREFIX + "ERROR mods 目录不存在或不是目录: " + modsDir);
                reset();
                started = false;
                return 0;
            }
            discoverDir(modsDir);
            final int loaded = loadAll();
            final int initialized = initializeAll();
            printSummary(loaded, initialized);
            return initialized;
        } catch (Throwable t) {
            System.out.println(PREFIX + "ERROR 加载 mods 失败: " + describe(t));
            shutdownAll();
            return 0;
        }
    }

    /**
     * 事务①：扫描 mods 目录并解析元数据（不建 class loader、不注册 mixin）。
     *
     * @return 服务端需要加载的 mod 数
     */
    public static synchronized int discover(final File dir) {
        if (dir == null) {
            return 0;
        }
        if (started) {
            shutdownAll();
        }
        reset();
        modsDir = dir.toPath().toAbsolutePath().normalize();
        started = true;
        try {
            if (!Files.isDirectory(modsDir)) {
                System.out.println(PREFIX + "ERROR mods 目录不存在或不是目录: " + modsDir);
                reset();
                started = false;
                return 0;
            }
            discoverDir(modsDir);
            return ACTIVE_MODS.size();
        } catch (Throwable t) {
            System.out.println(PREFIX + "ERROR 发现 mods 失败: " + describe(t));
            shutdownAll();
            return 0;
        }
    }

    /**
     * 事务②：依赖排序 → 注册全部 mixin 配置 → 预加载/变换影子类 → 建 per-mod class loader。
     *
     * <p>mixin 注册必须早于任何模组类加载：第一次加载影子类时注入必须已经就位。</p>
     *
     * @return 成功建好 class loader 的 mod 数
     */
    public static synchronized int loadAll() {
        if (ACTIVE_MODS.isEmpty()) {
            return 0;
        }
        if (loadAttempted) {
            return LOADED.size();
        }
        loadAttempted = true;
        final Map<String, String> provided = providedVersions();
        ModDependencyResolver.Resolution resolution =
                ModDependencyResolver.resolve(ACTIVE_MODS, provided);
        for (String note : resolution.notes) {
            System.out.println(PREFIX + "note " + note);
        }
        for (Map.Entry<String, String> failure : resolution.failures.entrySet()) {
            failMod(failure.getKey(), failure.getValue());
        }
        ORDER.addAll(resolution.order);
        if (ORDER.isEmpty()) {
            System.out.println(PREFIX + "no loadable mods after dependency resolution");
            return 0;
        }
        System.out.println(PREFIX + "load-order=" + String.join(",", ORDER));

        // P2-03：先把每个 mod 的命名空间判定出来（只读 jar 常量池，不建 loader）；非 named 的
        // 命名空间树在这一步<b>才</b>被打开（懒加载），named 树仍按老的 mixin 路径处理。
        for (String id : ORDER) {
            final ModMetadata meta = byId(id);
            if (meta != null) {
                NS_BY_MOD.put(id, namespaceOfJar(meta.jar));
            }
        }
        final Map<String, List<String>> fabricGroups = fabricLoaderGroups();
        ensureExtraNamespaceLayers();
        createFabricApiLoaders();

        if (anyMixinConfigs()) {
            loadMixins();
        }
        propagateFailures();

        int loaded = 0;
        final Map<List<String>, ModClassLoader> groupLoaders = new IdentityHashMap<>();
        for (String id : ORDER) {
            if (FAILURES.containsKey(id)) {
                continue;
            }
            final ModMetadata meta = byId(id);
            if (meta == null) {
                continue;
            }
            try {
                final ShadowNamespace.Kind ns = namespaceOf(id);
                final ClassLoader parent;
                if (ns == ShadowNamespace.Kind.NAMED) {
                    parent = mixinBinder != null
                            ? mixinBinder.shadowLoader() : ModLoader.class.getClassLoader();
                } else {
                    parent = shadowLayers != null && shadowLayers.rootOf(ns) != null
                            && BINDERS.containsKey(ns)
                            ? BINDERS.get(ns).shadowLoader()
                            : ModLoader.class.getClassLoader();
                }
                final FabricApiClassLoader apiLoader = API_LOADERS.get(ns);
                final ClassLoader effectiveParent = apiLoader != null ? apiLoader : parent;
                final List<String> group = fabricGroups.get(id);
                ModClassLoader loader = group == null ? null : groupLoaders.get(group);
                if (loader == null) {
                    final List<URL> urls = new ArrayList<URL>();
                    for (String member : group == null ? List.of(id) : group) {
                        if (!FAILURES.containsKey(member)) {
                            urls.add(byId(member).jar.toUri().toURL());
                        }
                    }
                    loader = new ModClassLoader(urls.toArray(URL[]::new), effectiveParent, id);
                    if (group != null) {
                        groupLoaders.put(group, loader);
                    }
                }
                final LoadedMod loadedMod = new LoadedMod(meta, loader);
                LOADED.put(id, loadedMod);
                loaded++;
                System.out.println(PREFIX + "load " + meta.describe() + " jar=" + jarOf(meta).origin
                        + " mixins=" + meta.mixinConfigs.size()
                        + " deps=" + meta.depends.keySet());
            } catch (Throwable t) {
                failMod(id, "创建 class loader 失败: " + describe(t));
            }
        }
        propagateFailures();
        return loaded;
    }

    /**
     * 事务③：执行入口点 / 生命周期。
     *
     * <p>Forge/NeoForge 分两阶段（与真实 FML 顺序一致）：</p>
     * <ol>
     *   <li>阶段 A：构造全部 mod（Fabric 入口点也在此阶段按原顺序执行，行为不变）；</li>
     *   <li>阶段 B：对每个 Forge 家族 mod 依次派发 RegisterEvent → FMLCommonSetupEvent →
     *       FMLDedicatedServerSetupEvent → FMLLoadCompleteEvent（客户端阶段在专用服务端不派发）。</li>
     * </ol>
     *
     * @return 成功完成初始化的 mod 数
     */
    public static synchronized int initializeAll() {
        int initialized = 0;
        // ---- 阶段 A：构造（Forge 家族只构造；Fabric 入口点在这里执行，保持原有顺序/输出）----
        for (String id : ORDER) {
            if (FAILURES.containsKey(id)) {
                continue;
            }
            final LoadedMod loadedMod = LOADED.get(id);
            if (loadedMod == null || loadedMod.initialized) {
                continue;
            }
            try {
                if (loadedMod.meta.loaderType == ModLoaderType.FABRIC) {
                    initializeFabric(loadedMod);
                    if (FAILURES.containsKey(id)) {
                        propagateFailures();
                    } else {
                        loadedMod.initialized = true;
                        initialized++;
                    }
                } else {
                    forgeConstruct(loadedMod);
                }
            } catch (Throwable t) {
                failMod(id, describe(t));
            }
        }
        propagateFailures();
        // ---- 阶段 B：Forge/NeoForge 生命周期派发（全部 mod 构造完成之后）----
        for (String id : ORDER) {
            if (FAILURES.containsKey(id)) {
                continue;
            }
            final LoadedMod loadedMod = LOADED.get(id);
            final ForgeModContext context = FORGE_CONTEXTS.get(id);
            if (loadedMod == null || context == null || loadedMod.initialized) {
                continue;
            }
            try {
                ForgeRuntime.fireRegistration(context);
                ForgeRuntime.fireCommonSetup(context);
                ForgeRuntime.fireDedicatedServerSetup(context);
                ForgeRuntime.fireLoadComplete(context);
                loadedMod.initialized = true;
                initialized++;
                final AnnotationScanner.ModClass modClass = FORGE_MOD_CLASSES.get(id);
                final String entry = modClass == null
                        ? context.instance().getClass().getName() : modClass.className;
                final String annotation = modClass == null
                        ? (context.neoforge() ? "neoforge" : "forge") : modClass.loaderName();
                final String method = context.legacyInitMethod() == null
                        ? "forge-lifecycle" : context.legacyInitMethod();
                System.out.println(PREFIX + "init id=" + id + " entry=" + entry
                        + " method=" + method + " annotation=@" + annotation
                        + " file=" + loadedMod.meta.jar.getFileName());
            } catch (Throwable t) {
                failMod(id, describe(t));
            } finally {
                ForgeRuntime.end(context);
            }
        }
        propagateFailures();
        // P2-02：Fabric API 生命周期事件真的派发（SERVER_STARTING -> SERVER_STARTED）。
        // 本运行时还没有 MinecraftServer 影子实例，参数传 null（见交付记录里的已知限制）。
        int lifecycleFired = 0;
        lifecycleFired += fireFabricLifecycle(
                "net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents", "SERVER_STARTING");
        lifecycleFired += fireFabricLifecycle(
                "net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents", "SERVER_STARTED");
        printFabricApiSurface(lifecycleFired);
        // C-2：把"可派发清单"里的游戏事件（tick / join / quit / chat / 伤害 / 破块）解析成
        // 直接调用句柄，供宿主派发点（Bootstrap.onTick / PlayerEventDispatcher.pump /
        // ChatBridge / 伤害·破块派发）使用。只有真的加载了 Fabric 模组才解析（默认零开销）。
        FabricEventHooks.refresh();
        printFabricHooks();
        return initialized;
    }

    /** Fabric 事件面接线证据行（只有真的加载了 Fabric 模组时才打印）。 */
    private static void printFabricHooks() {
        if (!hasFabricMod()) {
            return;
        }
        System.out.println(PREFIX + "fabric-hooks bound=" + FabricEventHooks.boundEventCount()
                + " state=" + FabricEventHooks.describe());
    }

    /** 生命周期的收尾：逆序关闭 class loader 与 mixin binder；从未启动时零输出。 */
    public static synchronized void shutdownAll() {
        if (!started) {
            return;
        }
        // P2-02：Fabric API 的服务器停止生命周期（在卸载模组类之前派发）。
        fireFabricLifecycle("net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents",
                "SERVER_STOPPING");
        fireFabricLifecycle("net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents",
                "SERVER_STOPPED");
        final List<String> ids = new ArrayList<String>(LOADED.keySet());
        Collections.reverse(ids);
        final Set<ModClassLoader> closed = Collections.newSetFromMap(new IdentityHashMap<>());
        for (String id : ids) {
            LoadedMod loadedMod = LOADED.get(id);
            if (loadedMod == null || !closed.add(loadedMod.classLoader)) {
                continue;
            }
            try {
                loadedMod.classLoader.close();
            } catch (IOException ignored) {
                // best effort
            }
        }
        try {
            if (mixinBinder != null) {
                mixinBinder.close();
            }
            if (shadowLayers != null) {
                shadowLayers.close();
            }
            // C-2：卸载后事件面回到默认零开销路径（sets = 空数组，bound = false）。
            FabricEventHooks.reset();
            if (!ids.isEmpty() || !BINDERS.isEmpty()) {
                System.out.println(PREFIX + "shutdown mods=" + ids.size()
                        + " order=" + String.join(",", ids));
            }
        } finally {
            closeDiscovery();
            started = false;
            reset();
        }
    }

    // ------------------------------------------------------------------ discovery

    private static void closeDiscovery() {
        if (discovery == null) {
            return;
        }
        try {
            discovery.close();
        } catch (IOException e) {
            System.out.println(PREFIX + "ERROR 清理嵌套 jar 缓存失败: " + e);
        } finally {
            discovery = null;
        }
    }

    private static void discoverDir(final Path dir) {
        discovery = ModDiscoverer.discover(dir);
        JARS.addAll(discovery.jars);
        for (ModDiscoverer.Failure failure : discovery.failures) {
            jarFailures++;
            System.out.println(PREFIX + "ERROR " + failure.jar.getFileName() + ": " + failure.reason);
        }
        for (ModDiscoverer.JarUnit jar : JARS) {
            ALL_MODS.addAll(jar.mods);
        }
        parsedMods = ALL_MODS.size();
        final Map<String, ModDiscoverer.JarUnit> candidates = fabricCandidates();
        final Set<ModDiscoverer.JarUnit> reachable = reachableJars(candidates);
        for (ModDiscoverer.JarUnit jar : JARS) {
            for (ModMetadata mod : jar.mods) {
                if (!mod.serverSide()) {
                    skippedMods++;
                    System.out.println(PREFIX + "skip id=" + mod.id + " environment=" + mod.environment
                            + "（服务端只加载 server 侧）jar=" + jar.origin);
                    continue;
                }
                if (jar.depth != 0 && (candidates.get(mod.id) != jar || !reachable.contains(jar))) {
                    skippedMods++;
                    System.out.println(PREFIX + "skip id=" + mod.id + " nested candidate=" + jar.origin);
                    continue;
                }
                ACTIVE_MODS.add(mod);
                System.out.println(PREFIX + "found " + mod.describe() + " jar=" + jar.origin);
            }
        }
        System.out.println(PREFIX + "discovered jars=" + JARS.size() + " mods=" + parsedMods
                + " active=" + ACTIVE_MODS.size() + " dir=" + dir);
        for (ModMetadata mod : ACTIVE_MODS) {
            for (String note : mod.notes) {
                System.out.println(PREFIX + "note id=" + mod.id + ": " + note);
            }
        }
    }

    private static Map<String, ModDiscoverer.JarUnit> fabricCandidates() {
        final Map<String, ModDiscoverer.JarUnit> selected = new LinkedHashMap<>();
        for (ModDiscoverer.JarUnit jar : JARS) {
            if (jar.loaderType != ModLoaderType.FABRIC || !jar.mods.getFirst().serverSide()) {
                continue;
            }
            final ModMetadata mod = jar.mods.getFirst();
            final ModDiscoverer.JarUnit previous = selected.get(mod.id);
            if (previous == null || (previous.depth != 0 && (jar.depth == 0
                    || preferNested(jar, previous)))) {
                selected.put(mod.id, jar);
            }
        }
        return selected;
    }

    private static boolean preferNested(final ModDiscoverer.JarUnit jar,
                                        final ModDiscoverer.JarUnit previous) {
        final int version = VersionRange.compare(jar.mods.getFirst().version, previous.mods.getFirst().version);
        return version > 0 || (version == 0 && jar.depth < previous.depth);
    }

    private static Set<ModDiscoverer.JarUnit> reachableJars(
            final Map<String, ModDiscoverer.JarUnit> candidates) {
        final Set<ModDiscoverer.JarUnit> seen = new LinkedHashSet<>();
        final ArrayDeque<ModDiscoverer.JarUnit> pending = new ArrayDeque<>();
        for (ModDiscoverer.JarUnit jar : JARS) {
            if (jar.depth == 0 && jar.loaderType == ModLoaderType.FABRIC && jar.mods.getFirst().serverSide()) {
                pending.add(jar);
            }
        }
        while (!pending.isEmpty()) {
            final ModDiscoverer.JarUnit jar = pending.removeFirst();
            if (!seen.add(jar)) {
                continue;
            }
            for (ModDiscoverer.JarUnit child : jar.children) {
                if (candidates.get(child.mods.getFirst().id) == child) {
                    pending.add(child);
                }
            }
        }
        return seen;
    }

    /** Preserve existing per-mod isolation outside groups that use declared nested archives. */
    private static Map<String, List<String>> fabricLoaderGroups() {
        final Map<String, Set<String>> edges = new LinkedHashMap<>();
        for (String id : ORDER) {
            if (byId(id).loaderType == ModLoaderType.FABRIC) {
                edges.put(id, new LinkedHashSet<>());
            }
        }
        final Set<String> nestedParents = new LinkedHashSet<>();
        for (String id : edges.keySet()) {
            final ModMetadata mod = byId(id);
            for (ModDiscoverer.JarUnit child : jarOf(mod).children) {
                final String childId = child.mods.getFirst().id;
                if (edges.containsKey(childId)) {
                    connectFabricMods(edges, id, childId);
                    nestedParents.add(id);
                }
            }
            for (String requested : mod.depends.keySet()) {
                String dep = mod.dependencyId(requested);
                if (edges.containsKey(dep)) {
                    connectFabricMods(edges, id, dep);
                }
            }
        }
        final Map<String, List<String>> groups = new LinkedHashMap<>();
        for (String root : nestedParents) {
            if (groups.containsKey(root)) {
                continue;
            }
            final Set<String> members = new LinkedHashSet<>();
            final ArrayDeque<String> pending = new ArrayDeque<>();
            pending.add(root);
            while (!pending.isEmpty()) {
                final String member = pending.removeFirst();
                if (members.add(member)) {
                    pending.addAll(edges.get(member));
                }
            }
            final List<String> group = List.copyOf(ORDER.stream().filter(members::contains).toList());
            final ShadowNamespace.Kind mapped = group.stream().map(ModLoader::namespaceOf)
                    .filter(ns -> ns != ShadowNamespace.Kind.NAMED).findFirst().orElse(ShadowNamespace.Kind.NAMED);
            for (String id : group) {
                final ShadowNamespace.Kind kind = namespaceOf(id);
                if (kind != ShadowNamespace.Kind.NAMED && kind != mapped) {
                    for (String member : group) {
                        failMod(member, "嵌套 Fabric 模组组包含不兼容的影子命名空间: " + mapped + " / " + kind);
                    }
                    break;
                }
            }
            for (String id : group) {
                NS_BY_MOD.put(id, mapped);
                groups.put(id, group);
            }
        }
        return groups;
    }

    private static void connectFabricMods(final Map<String, Set<String>> edges,
                                          final String left, final String right) {
        if (!left.equals(right)) {
            edges.get(left).add(right);
            edges.get(right).add(left);
        }
    }

    // ------------------------------------------------------------------ mixins

    private static boolean anyMixinConfigs() {
        for (ModDiscoverer.JarUnit jar : jarLoadOrder()) {
            if (jarHasMixins(jar.path)) {
                return true;
            }
        }
        return false;
    }

    /** 该 mod jar 是否含有可识别的 mixin 配置（{@code *.mixins.json}）。 */
    static boolean jarHasMixins(final Path jar) {
        Boolean cached = JAR_MIXIN_CACHE.get(jar);
        if (cached != null) {
            return cached.booleanValue();
        }
        boolean found = false;
        try (ZipFile zip = new ZipFile(jar.toFile(), StandardCharsets.UTF_8)) {
            java.util.Enumeration<? extends ZipEntry> entries = zip.entries();
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                if (!entry.isDirectory()
                        && com.mcchajian.rt.mixin.MixinConfigParser.isMixinConfigName(entry.getName())) {
                    found = true;
                    break;
                }
            }
        } catch (IOException ignored) {
            found = false;
        }
        JAR_MIXIN_CACHE.put(jar, Boolean.valueOf(found));
        return found;
    }

    private static void loadMixins() {
        if (shadowLayers == null) {
            shadowLayers = new NamespaceShadowLayers(resolveShadowRoot());
        }
        // named 树只在真有 named 模组带 mixin 时才打开（intermediary/SRG 模组不该为它付开销，
        // 更不该让 named 树出现在只有其它命名空间的运行里）。
        if (hasMixinJar(ShadowNamespace.Kind.NAMED)) {
            final Path shadowRoot = shadowLayers.namedRoot();
            if (shadowRoot == null) {
                failMixinMods("未找到影子树（" + PROP_SHADOW_DIR + " / " + ENV_SHADOW_DIR
                        + " / classpath 中的 gen-nms 影子树均不可用），mixin 无法应用");
                return;
            }
            try {
                mixinBinder = ModMixinBinder.open(shadowRoot);
            } catch (Throwable t) {
                mixinBinder = null;
                failMixinMods("打开影子树失败: " + describe(t));
                return;
            }
            BINDERS.put(ShadowNamespace.Kind.NAMED, mixinBinder);
            System.out.println(PREFIX + "mixin shadow=" + mixinBinder.sourceDescription()
                    + " root=" + shadowRoot);
        }

        for (ModDiscoverer.JarUnit jar : jarLoadOrder()) {
            if (!jarHasMixins(jar.path)) {
                continue;
            }
            final List<ModMetadata> active = activeModsOf(jar);
            if (active.isEmpty()) {
                continue;
            }
            final ModMixinBinder binder = BINDERS.get(namespaceOf(active.getFirst().id));
            if (binder == null) {
                continue;
            }
            try {
                binder.registerJar(jar.path, active);
            } catch (Throwable t) {
                for (ModMetadata mod : active) {
                    failMod(mod.id, "mixin 注册失败: " + describe(t));
                }
            }
        }
        for (ModMixinBinder binder : BINDERS.values()) {
            for (String note : binder.registryNotes()) {
                System.out.println(PREFIX + "mixin " + note);
            }
        }
        for (ModMixinBinder binder : BINDERS.values()) {
            binder.finishRegistration();
        }
        for (ModMixinBinder binder : BINDERS.values()) {
            for (String target : binder.appliedTargets()) {
                System.out.println(PREFIX + "mixin applied target=" + target);
            }
            for (String line : binder.transformLog()) {
                System.out.println(PREFIX + "mixin " + line);
            }
            for (ModMixinBinder.MixinFailure failure : binder.failures()) {
                if (failure.modIds.isEmpty()) {
                    System.out.println(PREFIX + "ERROR " + failure.message);
                    continue;
                }
                for (String id : failure.modIds) {
                    failMod(id, failure.message);
                }
            }
        }
        System.out.println(PREFIX + "mixin handlers=" + handlerCount()
                + " targets=" + appliedTargetCount());
    }

    /** 某个命名空间是否有激活的模组带着 mixin 配置。 */
    private static boolean hasMixinJar(final ShadowNamespace.Kind kind) {
        for (ModDiscoverer.JarUnit jar : jarLoadOrder()) {
            if (jarHasMixins(jar.path) && activeModsOf(jar).stream()
                    .anyMatch(mod -> namespaceOf(mod.id) == kind)) {
                return true;
            }
        }
        return false;
    }

    /**
     * {@code MixinDispatch} 的 handler 计数是进程级静态值（不是 per-binder），所以取最大值而不是
     * 求和；named-only 运行与改动前逐字一致。
     */
    private static int handlerCount() {
        int total = 0;
        for (ModMixinBinder binder : BINDERS.values()) {
            total = Math.max(total, binder.handlerCount());
        }
        return total;
    }

    /** 所有命名空间 binder 已成功变换的目标数。 */
    private static int appliedTargetCount() {
        int total = 0;
        for (ModMixinBinder binder : BINDERS.values()) {
            total += binder.appliedTargets().size();
        }
        return total;
    }

    // ------------------------------------------------------------------ namespaces (P2-03)

    /** jar 的构建期命名空间（ShadowNamespace 内部按 jar 缓存，重复调用不重扫）。 */
    private static ShadowNamespace.Kind namespaceOfJar(final Path jar) {
        return ShadowNamespace.detect(jar);
    }

    /** modId 的命名空间；未判定过的按 named 兜底（与改动前行为一致）。 */
    private static ShadowNamespace.Kind namespaceOf(final String modId) {
        final ShadowNamespace.Kind kind = NS_BY_MOD.get(modId);
        return kind == null ? ShadowNamespace.Kind.NAMED : kind;
    }

    /**
     * 为<b>确实出现</b>的非 named 模组 jar 打开对应影子树（P2-03 懒加载）。
     *
     * <p>没有 intermediary/SRG 模组时本方法立刻返回：不解析影子树路径、不打开目录、不建 loader，
     * 默认启动与改动前完全一致。目录缺失时只把该命名空间的 mod 标失败，不影响 named 模组。</p>
     */
    private static void ensureExtraNamespaceLayers() {
        final Set<ShadowNamespace.Kind> needed = new LinkedHashSet<ShadowNamespace.Kind>();
        for (String id : ORDER) {
            final ShadowNamespace.Kind kind = namespaceOf(id);
            if (kind != ShadowNamespace.Kind.NAMED) {
                needed.add(kind);
            }
        }
        if (needed.isEmpty()) {
            return;
        }
        if (shadowLayers == null) {
            shadowLayers = new NamespaceShadowLayers(resolveShadowRoot());
        }
        for (ShadowNamespace.Kind kind : needed) {
            if (BINDERS.containsKey(kind)) {
                continue;
            }
            final ModMixinBinder binder = shadowLayers.ensure(kind);
            if (binder == null) {
                failNamespaceMods(kind, shadowLayers.errorOf(kind));
                continue;
            }
            BINDERS.put(kind, binder);
            System.out.println(PREFIX + "shadow-ns=" + kind.suffix()
                    + " source=" + binder.sourceDescription()
                    + " root=" + shadowLayers.rootOf(kind));
        }
    }

    /** 只把某个命名空间的 mod 标记失败（其它命名空间的模组继续加载）。 */
    private static void failNamespaceMods(final ShadowNamespace.Kind kind, final String reason) {
        boolean any = false;
        for (String id : ORDER) {
            if (namespaceOf(id) == kind) {
                failMod(id, "命名空间 " + kind.suffix() + " 的影子树不可用: " + reason);
                any = true;
            }
        }
        if (!any) {
            System.out.println(PREFIX + "ERROR 命名空间 " + kind.suffix() + " 影子树不可用: " + reason);
        }
    }

    /**
     * 为每个"有模组"的命名空间建一个 Fabric API 最小面类加载器（P2-02）。
     *
     * <p>父链 = 该命名空间的影子 loader（没有就退回宿主 classloader），这样合成出来的 API 类
     * 的方法描述符里的 Minecraft 类型能按该命名空间解析。加载器本身是空的，只有模组真的引用
     * {@code net.fabricmc.fabric.api.*} 时才生成类（懒加载）。</p>
     */
    private static void createFabricApiLoaders() {
        final Set<ShadowNamespace.Kind> namespaces = new LinkedHashSet<ShadowNamespace.Kind>();
        for (String id : ORDER) {
            namespaces.add(namespaceOf(id));
        }
        for (ShadowNamespace.Kind kind : namespaces) {
            if (API_LOADERS.containsKey(kind)) {
                continue;
            }
            final ClassLoader parent;
            final ModMixinBinder binder = BINDERS.get(kind);
            if (binder == null && kind == ShadowNamespace.Kind.NAMED && mixinBinder != null) {
                parent = mixinBinder.shadowLoader();
            } else if (binder != null) {
                parent = binder.shadowLoader();
            } else {
                parent = ModLoader.class.getClassLoader();
            }
            API_LOADERS.put(kind, new FabricApiClassLoader(parent, kind.suffix()));
        }
    }

    /** 每个命名空间的 Fabric API 最小面类加载器（{@link FabricEventHooks} 装配用）。 */
    static Map<ShadowNamespace.Kind, FabricApiClassLoader> apiLoaders() {
        return API_LOADERS;
    }

    /** 对每个命名空间的 API 加载器派发一次生命周期事件；返回真正调用到的监听器总数。 */
    private static int fireFabricLifecycle(final String eventClass, final String field) {
        int fired = 0;
        for (FabricApiClassLoader apiLoader : API_LOADERS.values()) {
            try {
                // 生命周期事件签名都是 (Lnet/minecraft/server/MinecraftServer;)V；宿主暂无
                // MinecraftServer 影子实例，传 null（已知限制，见交付记录）。
                fired += FabricApiEvents.fire(apiLoader, eventClass, field, new Object[] {null});
            } catch (Throwable t) {
                System.out.println(PREFIX + "ERROR fabric-api event " + field + " 派发失败: "
                        + describe(t));
            }
        }
        return fired;
    }

    /** Fabric API 最小面证据行（只有真的加载了 Fabric 模组时才打印）。 */
    private static void printFabricApiSurface(final int lifecycleFired) {
        if (!hasFabricMod()) {
            return;
        }
        int defined = 0;
        for (FabricApiClassLoader apiLoader : API_LOADERS.values()) {
            defined += apiLoader.definedCount();
        }
        System.out.println(PREFIX + "fabric-api surface=" + FabricApiSurface.classCount()
                + " classes events=" + FabricApiSurface.eventCount()
                + " generated=" + defined + " lifecycle-fired=" + lifecycleFired
                + " loaders=" + describeApiLoaders());
    }

    private static String describeApiLoaders() {
        final StringBuilder sb = new StringBuilder();
        for (Map.Entry<ShadowNamespace.Kind, FabricApiClassLoader> e : API_LOADERS.entrySet()) {
            if (sb.length() > 0) {
                sb.append(',');
            }
            sb.append(e.getKey().suffix()).append("(").append(e.getValue().definedCount()).append(")");
        }
        return sb.length() == 0 ? "none" : sb.toString();
    }

    private static boolean hasFabricMod() {
        for (ModMetadata mod : ACTIVE_MODS) {
            if (mod.loaderType == ModLoaderType.FABRIC) {
                return true;
            }
        }
        return false;
    }

    private static void failMixinMods(final String reason) {
        boolean any = false;
        for (ModMetadata mod : ACTIVE_MODS) {
            if (!mod.mixinConfigs.isEmpty()) {
                failMod(mod.id, reason);
                any = true;
            }
        }
        if (!any) {
            System.out.println(PREFIX + "ERROR " + reason);
        }
    }

    // ------------------------------------------------------------------ Fabric entrypoints

    private static void initializeFabric(final LoadedMod loadedMod) {
        final ModMetadata meta = loadedMod.meta;
        final List<Entrypoint> entrypoints = new ArrayList<Entrypoint>();
        for (String className : meta.entrypointsMain) {
            entrypoints.add(new Entrypoint(className, "onInitialize"));
        }
        for (String className : meta.entrypointsServer) {
            entrypoints.add(new Entrypoint(className, "onInitializeServer"));
        }
        if (entrypoints.isEmpty()) {
            System.out.println(PREFIX + "init id=" + meta.id + " entry=- method=- (无 main/server entrypoints)");
            return;
        }
        boolean loadedAny = false;
        for (Entrypoint entrypoint : entrypoints) {
            try {
                final Class<?> type = loadEntrypointClass(loadedMod, entrypoint.className);
                final Object instance = instantiate(type, entrypoint.className, meta.id);
                invokeEntrypoint(type, instance, entrypoint.methodName, entrypoint.className);
                loadedAny = true;
                System.out.println(PREFIX + "init id=" + meta.id + " entry=" + entrypoint.className
                        + " method=" + entrypoint.methodName + "()");
            } catch (Throwable t) {
                failMod(meta.id, "entrypoint " + entrypoint.className + "." + entrypoint.methodName
                        + "() 失败: " + describe(t));
                return;
            }
        }
        if (!loadedAny) {
            failMod(meta.id, "没有任何 entrypoint 成功执行");
        }
    }

    private static Class<?> loadEntrypointClass(final LoadedMod loadedMod, final String className) {
        try {
            return Class.forName(className, true, loadedMod.classLoader);
        } catch (ClassNotFoundException e) {
            throw new ModException("入口点类 " + className + " 不在 jar " + loadedMod.meta.jar.getFileName()
                    + " 中（fabric.mod.json entrypoints 与 jar 内容不一致）", e);
        } catch (LinkageError e) {
            throw new ModException("加载入口点类 " + className + " 失败: " + describe(e)
                    + "（需要 Fabric API/Loader 运行时；本实现只合成 "
                    + FabricApiStubs.describeStubs() + " 接口）", e);
        }
    }

    private static Object instantiate(final Class<?> type, final String className, final String modId) {
        if (type.isInterface() || Modifier.isAbstract(type.getModifiers())) {
            throw new ModException("入口点类 " + className + " 是抽象类/接口，无法实例化");
        }
        try {
            final Constructor<?> constructor = type.getDeclaredConstructor();
            constructor.setAccessible(true);
            return constructor.newInstance();
        } catch (NoSuchMethodException e) {
            throw new ModException("入口点类 " + className + " 没有无参构造器（mod " + modId
                    + "；Fabric 入口点必须有 public 无参构造器）", e);
        } catch (InvocationTargetException e) {
            throw new ModException("入口点类 " + className + " 构造器抛异常: " + describe(e.getCause()), e);
        } catch (ReflectiveOperationException e) {
            throw new ModException("无法实例化入口点类 " + className + ": " + describe(e), e);
        }
    }

    private static void invokeEntrypoint(final Class<?> type, final Object instance,
                                         final String methodName, final String className) {
        Method method = findNoArgVoid(type, methodName);
        if (method == null) {
            throw new ModException("入口点类 " + className + " 未实现 " + methodName
                    + "()V（期望 net.fabricmc.api.ModInitializer / DedicatedServerModInitializer）");
        }
        try {
            method.setAccessible(true);
            method.invoke(instance);
        } catch (InvocationTargetException e) {
            throw new ModException("入口点 " + className + "." + methodName + "() 抛异常: "
                    + describe(e.getCause()), e.getCause());
        } catch (ReflectiveOperationException e) {
            throw new ModException("调用入口点 " + className + "." + methodName + "() 失败: "
                    + describe(e), e);
        }
    }

    private static Method findNoArgVoid(final Class<?> type, final String methodName) {
        Class<?> current = type;
        while (current != null && current != Object.class) {
            for (Method method : current.getDeclaredMethods()) {
                if (method.getName().equals(methodName)
                        && method.getParameterCount() == 0
                        && method.getReturnType() == Void.TYPE) {
                    return method;
                }
            }
            current = current.getSuperclass();
        }
        try {
            return type.getMethod(methodName);
        } catch (NoSuchMethodException e) {
            return null;
        }
    }

    // ------------------------------------------------------------------ Forge / NeoForge entrypoints

    /**
     * 阶段 A：选 {@code @Mod} 类 → 建运行时上下文（ModContainer + mod 事件总线）→ 构造
     * （构造器注入）→ 注册 {@code @EventBusSubscriber}。生命周期事件在
     * {@link #initializeAll()} 的阶段 B 派发（必须等全部 mod 构造完成）。
     */
    private static void forgeConstruct(final LoadedMod loadedMod) {
        final ModMetadata meta = loadedMod.meta;
        final AnnotationScanner.ModClass selected = selectModClass(meta);
        final Class<?> type;
        try {
            type = Class.forName(selected.className, true, loadedMod.classLoader);
        } catch (ClassNotFoundException e) {
            throw new ModException("@Mod 类 " + selected.className + " 不在 jar 中", e);
        } catch (LinkageError e) {
            throw new ModException("加载 @Mod 类 " + selected.className + " 失败: " + describe(e), e);
        }
        final String flavor = meta.loaderType == ModLoaderType.NEOFORGE ? "neoforge" : "forge";
        final ForgeModContext context;
        try {
            context = ForgeRuntime.begin(meta.id, meta.name, meta.version, flavor, meta.jar,
                    loadedMod.classLoader);
        } catch (Throwable t) {
            throw new ModException(describe(t), t);
        }
        try {
            ForgeRuntime.construct(context, type);
            ForgeRuntime.scanSubscribers(context);
        } catch (Throwable t) {
            ForgeRuntime.end(context);
            throw new ModException(describe(t), t);
        }
        FORGE_CONTEXTS.put(meta.id, context);
        FORGE_MOD_CLASSES.put(meta.id, selected);
    }

    /** 从 jar 里挑出与元数据 modId 对应的 {@code @Mod} 类（原逻辑，抽出来给阶段 A 复用）。 */
    private static AnnotationScanner.ModClass selectModClass(final ModMetadata meta) {
        final List<AnnotationScanner.ModClass> modClasses = modClasses(meta.jar);
        if (modClasses.isEmpty()) {
            throw new ModException("未找到 @Mod 注解类（net.minecraftforge.fml.common.Mod / "
                    + "net.neoforged.fml.common.Mod）；该类模组需要 Forge/NeoForge 运行时入口注解");
        }
        final List<AnnotationScanner.ModClass> matching = new ArrayList<AnnotationScanner.ModClass>();
        for (AnnotationScanner.ModClass modClass : modClasses) {
            if (modClass.modId != null && modClass.modId.equals(meta.id)) {
                matching.add(modClass);
            }
        }
        if (matching.size() == 1) {
            return matching.get(0);
        }
        if (matching.size() > 1) {
            throw new ModException("jar " + meta.jar.getFileName() + " 中有多个 @Mod(modid=\""
                    + meta.id + "\") 类: " + classNames(matching));
        }
        if (modClasses.size() == 1 && activeModsOf(jarOf(meta)).size() == 1) {
            final AnnotationScanner.ModClass selected = modClasses.get(0);
            System.out.println(PREFIX + "note id=" + meta.id + ": @Mod 注解 value="
                    + selected.modId + " 与 modId 不匹配，但 jar 内只有一个 @Mod 类，按该唯一类处理");
            return selected;
        }
        throw new ModException("jar " + meta.jar.getFileName() + " 中 @Mod 类 ("
                + classNames(modClasses) + ") 没有 modid=\"" + meta.id + "\" 的注解实例");
    }

    private static List<AnnotationScanner.ModClass> modClasses(final Path jar) {
        List<AnnotationScanner.ModClass> cached = MOD_CLASS_CACHE.get(jar);
        if (cached != null) {
            return cached;
        }
        List<AnnotationScanner.ModClass> scanned = AnnotationScanner.scanModClasses(jar);
        MOD_CLASS_CACHE.put(jar, scanned);
        return scanned;
    }

    private static List<String> classNames(final List<AnnotationScanner.ModClass> classes) {
        List<String> names = new ArrayList<String>();
        for (AnnotationScanner.ModClass modClass : classes) {
            names.add(modClass.className + "(modid=" + modClass.modId + ")");
        }
        return names;
    }

    // ------------------------------------------------------------------ helpers

    private static Map<String, String> providedVersions() {
        final Map<String, String> provided = new LinkedHashMap<String, String>();
        provided.put("fabricloader", FABRIC_LOADER_VERSION);
        provided.put("forge", FORGE_LOADER_VERSION);
        provided.put("neoforge", NEOFORGE_LOADER_VERSION);
        provided.put("minecraft", minecraftVersion());
        provided.put("java", Runtime.version().toString());
        return provided;
    }

    private static String minecraftVersion() {
        final String prop = System.getProperty(PROP_MC_VERSION);
        if (prop != null && !prop.trim().isEmpty()) {
            return prop.trim();
        }
        final String env = System.getenv(ENV_MC_VERSION);
        if (env != null && !env.trim().isEmpty()) {
            return env.trim();
        }
        return "1.21.11";
    }

    private static ModMetadata byId(final String id) {
        for (ModMetadata mod : ACTIVE_MODS) {
            if (mod.id.equals(id)) {
                return mod;
            }
        }
        return null;
    }

    private static ModDiscoverer.JarUnit jarOf(final ModMetadata meta) {
        for (ModDiscoverer.JarUnit jar : JARS) {
            if (jar.path.equals(meta.jar)) {
                return jar;
            }
        }
        return null;
    }

    private static List<ModMetadata> activeModsOf(final ModDiscoverer.JarUnit jar) {
        List<ModMetadata> out = new ArrayList<ModMetadata>();
        if (jar == null) {
            return out;
        }
        for (ModMetadata mod : ACTIVE_MODS) {
            if (mod.jar.equals(jar.path)) {
                out.add(mod);
            }
        }
        return out;
    }

    /** 按依赖拓扑序给出 jar 顺序（同 jar 多 mod 只出现一次）。 */
    private static List<ModDiscoverer.JarUnit> jarLoadOrder() {
        final List<ModDiscoverer.JarUnit> ordered = new ArrayList<ModDiscoverer.JarUnit>();
        final Set<Path> seen = new LinkedHashSet<Path>();
        for (String id : ORDER) {
            final ModMetadata meta = byId(id);
            if (meta == null || !seen.add(meta.jar)) {
                continue;
            }
            final ModDiscoverer.JarUnit jar = jarOf(meta);
            if (jar != null) {
                ordered.add(jar);
            }
        }
        return ordered;
    }

    private static void failMod(final String id, final String reason) {
        if (FAILURES.containsKey(id)) {
            return;
        }
        FAILURES.put(id, reason);
        System.out.println(PREFIX + "FAILED id=" + id + " reason=" + reason);
    }

    /** 依赖了失败 mod 的 mod 也跟着失败（迭代到不动点）。 */
    private static void propagateFailures() {
        boolean changed = true;
        while (changed) {
            changed = false;
            for (String id : ORDER) {
                if (FAILURES.containsKey(id)) {
                    continue;
                }
                final ModMetadata meta = byId(id);
                if (meta == null) {
                    continue;
                }
                for (String requested : meta.depends.keySet()) {
                    String depId = meta.dependencyId(requested);
                    if (meta.optionalDeps.contains(requested)) {
                        continue;
                    }
                    if (FAILURES.containsKey(depId)) {
                        failMod(id, "依赖的 mod '" + depId + "' 加载失败: " + FAILURES.get(depId));
                        changed = true;
                        break;
                    }
                }
            }
        }
    }

    private static void printSummary(final int loaded, final int initialized) {
        int initializedCount = 0;
        for (LoadedMod loadedMod : LOADED.values()) {
            if (loadedMod.initialized) {
                initializedCount++;
            }
        }
        System.out.println(PREFIX + "summary discovered=" + parsedMods + " skipped=" + skippedMods
                + " loaded=" + loaded + " initialized=" + Math.max(initialized, initializedCount)
                + " failed=" + FAILURES.size() + " jar-errors=" + jarFailures
                + " mixin-targets=" + appliedTargetCount());
        final String forgeSummary = ForgeRuntime.summaryLine();
        if (forgeSummary != null) {
            System.out.println(forgeSummary);
        }
    }

    private static void reset() {
        ALL_MODS.clear();
        ACTIVE_MODS.clear();
        JARS.clear();
        ORDER.clear();
        LOADED.clear();
        FAILURES.clear();
        JAR_MIXIN_CACHE.clear();
        MOD_CLASS_CACHE.clear();
        FORGE_CONTEXTS.clear();
        FORGE_MOD_CLASSES.clear();
        ForgeRuntime.shutdown();
        mixinBinder = null;
        if (shadowLayers != null) {
            shadowLayers.close();
            shadowLayers = null;
        }
        BINDERS.clear();
        API_LOADERS.clear();
        NS_BY_MOD.clear();
        ShadowNamespace.clearCache();
        modsDir = null;
        parsedMods = 0;
        skippedMods = 0;
        jarFailures = 0;
        loadAttempted = false;
        started = false;
    }

    /**
     * 根因描述（含异常类名与 message；NoClassDefFoundError 会给出缺失类名）。
     *
     * <p>Forge/NeoForge 家族的错误先交给 {@link ForgeRuntime#describeFailure(Throwable)}：
     * 缺 API 类会翻译成"缺 net.minecraftforge.xxx（本实现未覆盖）"，缺 Minecraft 类会翻译成
     * "缺 ...（未生成 NMS 影子类）"，而不是裸 {@code ClassNotFoundException}。</p>
     */
    static String describe(final Throwable throwable) {
        if (throwable == null) {
            return "unknown";
        }
        final String forgeFailure = ForgeRuntime.describeFailure(throwable);
        if (forgeFailure != null) {
            return forgeFailure;
        }
        if (throwable instanceof ModException) {
            // 我们自己的诊断信息已经足够具体（含"缺什么"），不要再剥到根因。
            final String own = throwable.getMessage();
            return own == null ? throwable.getClass().getSimpleName() : own;
        }
        Throwable cause = throwable;
        while (cause.getCause() != null && cause.getCause() != cause) {
            cause = cause.getCause();
        }
        final String message = cause.getMessage();
        if (cause instanceof ModException) {
            // 我们自己的诊断信息已经足够具体，不再重复类名。
            return message == null ? cause.getClass().getSimpleName() : message;
        }
        return cause.getClass().getName() + (message == null || message.isEmpty() ? "" : ": " + message);
    }

    // ------------------------------------------------------------------ 查询（测试/诊断）

    /** 已加载 mod id（按加载顺序）。 */
    public static synchronized List<String> loadedModIds() {
        return new ArrayList<String>(LOADED.keySet());
    }

    /** 失败 mod id（含依赖/mixin/入口点失败）。 */
    public static synchronized List<String> failedModIds() {
        return new ArrayList<String>(FAILURES.keySet());
    }

    /** 已成功应用 mixin 的目标影子类（点分名）。 */
    public static synchronized List<String> appliedMixinTargets() {
        if (mixinBinder == null) {
            return new ArrayList<String>();
        }
        return new ArrayList<String>(mixinBinder.appliedTargets());
    }

    /** 当前进程里 mixin 注册的 handler 总数。 */
    public static synchronized int mixinHandlerCount() {
        return mixinBinder == null ? 0 : mixinBinder.handlerCount();
    }

    /** 是否处于已启动状态。 */
    public static synchronized boolean isStarted() {
        return started;
    }
}
