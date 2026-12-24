package com.mcchajian.rt.mixin;

import java.io.Closeable;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Class loader for <b>generated shadow classes</b> that applies registered mixins at load
 * time.
 *
 * <p>Why a custom loader instead of {@code Instrumentation}/javaagent: the shadow classes
 * are produced by us ({@code tools/codegen/gen-nms}), so their bytes can be rewritten in
 * {@link #findClass(String)} right before {@code defineClass}. Real NMS is never loaded or
 * modified.</p>
 *
 * <p><b>Parent delegation is deliberately bypassed</b> for shadow classes: a class that
 * exists in the shadow source is always defined by this loader
 * ({@link #loadClass(String, boolean)}). Shadow class names ({@code net.minecraft.*}) do
 * not exist in the real JVM, and bypassing the parent prevents another loader (or real
 * NMS, if it ever appears on the classpath) from defining them first. Only non-shadow
 * classes are delegated to the parent.</p>
 *
 * <h2>Wiring API</h2>
 * <pre>
 *   MixinRegistry registry = new MixinRegistry();
 *   registry.registerJar(Path.of("mods/mymod.jar"));      // parse configs + scan mixins
 *   registry.validateTargets(source);                      // optional: config/shadow mismatch
 *   ShadowClassLoader loader = new ShadowClassLoader(       // shadow dir or jar
 *           Path.of("tools/codegen/gen-nms/build/tmp/compile-real"), registry, parent);
 *   Class&lt;?&gt; level = loader.loadShadowClass("net.minecraft.world.level.Level");
 *   loader.preloadAllTargets();                            // optional: apply everything now
 * </pre>
 * <p>Transformed classes are recorded in {@link #transformationLog()} and their bytes in
 * {@link #transformedBytes(String)} (both useful for gates/tests).</p>
 */
public final class ShadowClassLoader extends ClassLoader implements Closeable {

    private final ShadowSource source;
    private final MixinRegistry registry;
    private final boolean verify;
    private final Map<String, byte[]> transformedBytes = new LinkedHashMap<String, byte[]>();
    private final Set<String> widenedClassNames = new LinkedHashSet<String>();
    private final List<String> transformationLog = new ArrayList<String>();
    private final Set<String> inProgress = new LinkedHashSet<String>();
    /** 真实 Fabric Access Widener：定义影子类前放宽 access 标志（可空）。 */
    private volatile AccessWidener accessWidener;
    /** 是否真实 Fabric intermediary 1.21.11 树（决定是否启用真实值语义改写；旧树不启用）。 */
    private volatile Boolean realIntermediaryTree;
    private volatile Map<String, Class<?>> fireTypes = Map.of();
    private volatile RegistryEventBridge registryHooks;
    private volatile ClassLoader trackedMods;
    /**
     * The mod class loader. The mod loader chain has THIS loader as its ancestor
     * (ModClassLoader -> FabricApi -> FabricLoaderApi -> ShadowClassLoader), so a mod type that is
     * genuinely absent would bounce mods -> us -> mods -> ... forever. This guard makes the nested
     * call fall straight through to the parent instead of recursing.
     */
    private volatile ClassLoader modLoader;
    private final ThreadLocal<Boolean> inModLookup = ThreadLocal.withInitial(() -> Boolean.FALSE);
    private Class<?> trackedLoaderApi;

    /** Records the mod class loader used to resolve non-shadow (mod) types. */
    public void bindModLoader(final ClassLoader mods) {
        if (mods != null) {
            this.modLoader = mods;
        }
    }

    /**
     * Raw class bytes for a class visible to this loader: shadow tree first, then the bound mod
     * loader (mod / Fabric API jars). Used by {@link InterfaceMixinWeaver} to scan interface
     * bytecode without loading the interface's method signature types (which recursed when an
     * interface referenced the very shadow class being transformed).
     */
    public byte[] rawClassBytes(final String internalName) {
        final byte[] generated = com.mcchajian.rt.mod.FabricAsmCompat.generatedClass(internalName);
        if (generated != null) {
            return generated;
        }
        final byte[] shadow = source.readClass(internalName);
        if (shadow != null) {
            return shadow;
        }
        final ClassLoader mods = modLoader;
        if (mods != null && mods != this) {
            try (java.io.InputStream in = mods.getResourceAsStream(internalName + ".class")) {
                if (in != null) {
                    return in.readAllBytes();
                }
            } catch (java.io.IOException ignored) {
                // fall through: caller reports the unreadable interface
            }
        }
        return null;
    }

    /** The mod class loader bound via {@link #bindModLoader}, or null. */
    public ClassLoader modLoader() {
        return modLoader;
    }

    public boolean needsTrackedHooks() {
        return realIntermediaryTree() && source.has("net/minecraft/ShadowTrackedData")
                && registry.applicationsFor(TrackedDataWeaver.TARGET).stream()
                .anyMatch(app -> TrackedDataWeaver.MIXIN.equals(app.mixinFqn()));
    }

    public void bindTrackedHooks(ClassLoader mods) throws ClassNotFoundException {
        if (!needsTrackedHooks() || trackedMods != null || findLoadedClass("net.minecraft.class_2943") != null) {
            throw new MixinException("unexpected or late tracked data binding");
        }
        // 只能记住加载器。此刻 @Accessor 尚未应用，提前定义 Impl 会永久保留原版断言桩。
        trackedLoaderApi = Class.forName("net.fabricmc.loader.api.FabricLoader", false, mods);
        trackedMods = mods;
    }

    public boolean needsRegistryHooks() {
        return realIntermediaryTree() && registry.applicationsFor("net/minecraft/class_2370").stream()
                .anyMatch(app -> "net.fabricmc.fabric.mixin.registry.sync.MappedRegistryAccessor".equals(app.mixinFqn()));
    }

    public void bindRegistryHooks(ClassLoader mods) throws ClassNotFoundException {
        if (!needsRegistryHooks() || registryHooks != null || findLoadedClass("net.minecraft.class_2370") != null
                || findLoadedClass("net.minecraft.class_7923") != null) {
            throw new MixinException("unexpected or late Fabric ListenableRegistry binding");
        }
        registryHooks = new RegistryEventBridge(mods);
    }

    RegistryEventBridge registryHooks() {
        return registryHooks;
    }
    // A state received from native code carries only a state ID. Fabric's getFabric uses an
    // IdentityHashMap, so the corresponding Blocks singleton (not a new wrapper) is required.
    Object[] fireBlocks;

    public boolean needsFireHooks() {
        return registry.applicationsFor(FireBlockWeaver.TARGET).stream()
                .anyMatch(app -> FireBlockWeaver.MIXIN.equals(app.mixinFqn())) && realIntermediaryTree();
    }

    /** Bind only the three exact child-defined types referenced from the woven class. Resolve
     * without initializing them, outside loadClass, so a child lookup cannot bounce back here. */
    public void bindFireHooks(ClassLoader mods) throws ClassNotFoundException {
        if (!needsFireHooks() || !fireTypes.isEmpty() || findLoadedClass("net.minecraft.class_2358") != null) {
            throw new MixinException("unexpected or late Fabric FireBlockHooks binding");
        }
        Map<String, Class<?>> types = new LinkedHashMap<>();
        for (String internal : List.of(FireBlockWeaver.HOOKS, FireBlockWeaver.ENTRY, FireBlockWeaver.REGISTRY)) {
            String name = internal.replace('/', '.');
            Class<?> type = Class.forName(name, false, mods);
            if (type.getClassLoader() != mods) {
                throw new MixinException("expected real Fabric module class: " + name);
            }
            types.put(name, type);
        }
        fireBlocks = new Object[com.mcchajian.rt.BlockRegistry.BLOCK_COUNT];
        fireTypes = Map.copyOf(types);
    }

    private boolean realIntermediaryTree() {
        Boolean value = realIntermediaryTree;
        if (value == null) {
            value = Boolean.valueOf(RealShadowSemantics.looksLikeRealIntermediary(source));
            realIntermediaryTree = value;
        }
        return value.booleanValue();
    }

    /**
     * 第 82 轮：按原版引导顺序提前初始化会作为模组父类的影子类（当前为 {@code Ingredient}）。
     *
     * <p>真实 Fabric 下 {@code Ingredient} 在模组入口点之前就已初始化；本宿主只在 mixin 预载时
     * 加载它（不初始化），等到 {@code CustomIngredientImpl}（extends Ingredient）首次初始化才由
     * JVM 先跑父类 {@code Ingredient.<clinit>}。此时子类 {@code CustomIngredientImpl.CODEC} 仍是
     * 默认 null，而 IngredientMixin 的 {@code <clinit>} TAIL 钩子 {@code injectCodec} 会读取它 →
     * 循环初始化 NPE。因此 handler 注册完成后、模组入口点之前，对已加载且挂了 mixin 的
     * {@code class_1856} 触发一次真实初始化，复现原版顺序。</p>
     */
    public void initializeEarlyBootstrapClasses() {
        if (!realIntermediaryTree()) {
            return;
        }
        final String internal = "net/minecraft/class_1856";
        final String dotted = "net.minecraft.class_1856";
        if (findLoadedClass(dotted) == null || registry.applicationsFor(internal).isEmpty()) {
            return;
        }
        try {
            Class.forName(dotted, true, this);
        } catch (ClassNotFoundException e) {
            throw new MixinException("early bootstrap shadow class missing: " + dotted, e);
        }
    }

    /** 挂接 Access Widener（必须在加载任何影子类之前调用；null 表示不启用）。 */
    public void setAccessWidener(final AccessWidener accessWidener) {
        this.accessWidener = accessWidener;
    }

    public AccessWidener accessWidener() {
        return accessWidener;
    }

    /** Creates a loader that verifies transformed bytecode, with the runtime class loader as parent. */
    public ShadowClassLoader(Path shadowRoot, MixinRegistry registry) {
        this(ShadowSource.open(shadowRoot), registry, ShadowClassLoader.class.getClassLoader(), true);
    }

    /** Creates a loader that verifies transformed bytecode. */
    public ShadowClassLoader(Path shadowRoot, MixinRegistry registry, ClassLoader parent) {
        this(ShadowSource.open(shadowRoot), registry, parent, true);
    }

    /** Full constructor. */
    public ShadowClassLoader(ShadowSource source, MixinRegistry registry, ClassLoader parent, boolean verify) {
        super(parent);
        if (source == null) {
            throw new MixinException("shadow source is null");
        }
        if (registry == null) {
            throw new MixinException("mixin registry is null");
        }
        this.source = source;
        this.registry = registry;
        this.verify = verify;
    }

    /** The shadow source this loader reads from. */
    public ShadowSource shadowSource() {
        return source;
    }

    /** True if a class is part of the shadow tree. */
    public boolean isShadowClass(String className) {
        return source.has(className.replace('.', '/'));
    }

    /**
     * {@inheritDoc}
     *
     * <p>Shadow classes are always defined here; the parent is only consulted for
     * infrastructure classes (java.*, our runtime, mod classes).</p>
     */
    @Override
    protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
        String internalName = name.replace('.', '/');
        if (!source.has(internalName)) {
            Class<?> fabric = fireTypes.get(name);
            ClassLoader mods = trackedMods;
            if (mods != null && "net.fabricmc.loader.api.FabricLoader".equals(name)) {
                fabric = trackedLoaderApi;
            } else if (mods != null && TrackedDataWeaver.IMPL.equals(name)) {
                fabric = Class.forName(name, false, mods);
                if (fabric.getClassLoader() != mods) {
                    throw new MixinException("expected real Fabric tracked data registry");
                }
            }
            // Only the two types in the woven descriptors are visible from the parent.
            RegistryEventBridge hooks = registryHooks;
            if (hooks != null) {
                if (RegistryEventBridge.LISTENABLE.equals(name)) fabric = hooks.listenable;
                if (RegistryEventBridge.EVENT.equals(name)) fabric = hooks.event;
            }
            if (fabric != null) {
                if (resolve) resolveClass(fabric);
                return fabric;
            }
            // Mod types (mixin classes, mod-private field types) are not in the shadow tree. Real
            // Mixin adds a mixin's interfaces to its target, and the target then links against
            // mod-private types, so the shadow loader must be able to resolve them.
            final ClassLoader shadowMods = modLoader;
            // 第 96 轮：目标类把 Sponge CallbackInfo/CIR 包装传给模组外部 helper 时，两侧必须
            // 使用同一 Class 身份；Sponge 回调类按平台类由 host 解析会失败，这里优先让已绑定
            // 的 ModClassLoader 定义（其 SpongeApiSupport 回退生成同一份字节），Shadow 目标
            // 与模组 helper 共享该类。
            if (shadowMods != null && shadowMods != this && !inModLookup.get()
                    && ("org.spongepowered.asm.mixin.injection.callback.CallbackInfo".equals(name)
                    || "org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable"
                    .equals(name))) {
                inModLookup.set(Boolean.TRUE);
                try {
                    return Class.forName(name, false, shadowMods);
                } catch (ClassNotFoundException ignored) {
                    // 未绑定时按原路径继续
                } finally {
                    inModLookup.set(Boolean.FALSE);
                }
            }
            if (shadowMods != null && shadowMods != this && !inModLookup.get()
                    && !isPlatformClass(name)) {
                inModLookup.set(Boolean.TRUE);
                try {
                    return Class.forName(name, false, shadowMods);
                } catch (ClassNotFoundException notAModType) {
                    // fall through to the parent, which reports the real failure
                } finally {
                    inModLookup.set(Boolean.FALSE);
                }
            }
            return super.loadClass(name, resolve);
        }
        synchronized (getClassLoadingLock(name)) {
            Class<?> loaded = findLoadedClass(name);
            if (loaded == null) {
                loaded = findClass(name);
            }
            if (resolve) {
                resolveClass(loaded);
            }
            return loaded;
        }
    }

    /** True for JDK/Mixin/ASM types that the parent loader must own (never a mod type). */
    private static boolean isPlatformClass(final String name) {
        return name.startsWith("java.") || name.startsWith("javax.") || name.startsWith("jdk.")
                || name.startsWith("sun.") || name.startsWith("net.minecraft.")
                || name.startsWith("com.mojang.") || name.startsWith("it.unimi.")
                || name.startsWith("org.objectweb.") || name.startsWith("org.spongepowered.")
                || name.startsWith("com.mcchajian.");
    }

    // ------------------------------------------------------ 第 94 轮：子类混入实现的方法

    private final Map<String, Set<String>> descendantMixinMethodsCache =
            new java.util.concurrent.ConcurrentHashMap<String, Set<String>>();
    private final Map<String, String> immediateSuperCache =
            new java.util.concurrent.ConcurrentHashMap<String, String>();

    private String cachedSuperName(final String internalName) {
        final String cached = immediateSuperCache.get(internalName);
        if (cached != null) {
            return cached;
        }
        final byte[] bytes = source.readClass(internalName);
        if (bytes == null) {
            return null;
        }
        try {
            final String sup = new org.objectweb.asm.ClassReader(bytes).getSuperName();
            immediateSuperCache.put(internalName, sup == null ? "" : sup);
            return sup;
        } catch (RuntimeException e) {
            return null;
        }
    }

    /**
     * 第 94 轮：收集“本目标的子类目标”上各混入将提供的具体方法签名（name+desc，非
     * abstract/static，含 accessor 生成方法）。典型：class_8609
     * （ServerCommonPacketListenerImpl，真实 abstract，但 shadow 树丢失 ACC_ABSTRACT 标志）
     * 需要接口 NetworkHandlerExtensions 的抽象 getAddon()，实现分散在子类目标
     * class_3244/class_8610 的 ServerGame/ServerConfiguration mixin 上。接口织入据此允许
     * 在当前目标只加接口边、把抽象方法留给子类实现。
     */
    public Set<String> descendantMixinMethods(final String targetInternal) {
        final Set<String> cached = descendantMixinMethodsCache.get(targetInternal);
        if (cached != null) {
            return cached;
        }
        final Set<String> out = new LinkedHashSet<String>();
        try {
            for (String candidate : registry.targets()) {
                if (candidate == null || candidate.equals(targetInternal)) {
                    continue;
                }
                if (!isStrictSubclassOf(candidate, targetInternal)) {
                    continue;
                }
                for (MixinApplication app : registry.applicationsFor(candidate)) {
                    final MixinInfo appInfo = app.info();
                    for (MixinInfo.AccessorSpec accessor : appInfo.accessors()) {
                        out.add(accessor.methodName() + accessor.methodDesc());
                    }
                    final byte[] src = app.inlineSource;
                    if (src == null) {
                        continue;
                    }
                    try {
                        final org.objectweb.asm.tree.ClassNode node =
                                new org.objectweb.asm.tree.ClassNode();
                        new org.objectweb.asm.ClassReader(src).accept(node,
                                org.objectweb.asm.ClassReader.SKIP_CODE
                                        | org.objectweb.asm.ClassReader.SKIP_DEBUG
                                        | org.objectweb.asm.ClassReader.SKIP_FRAMES);
                        for (org.objectweb.asm.tree.MethodNode m : node.methods) {
                            if ((m.access & (org.objectweb.asm.Opcodes.ACC_ABSTRACT
                                    | org.objectweb.asm.Opcodes.ACC_STATIC)) != 0) {
                                continue;
                            }
                            out.add(m.name + m.desc);
                        }
                    } catch (RuntimeException ignored) {
                        // 兄弟混入字节码不可解析时忽略该混入
                    }
                }
            }
        } catch (RuntimeException ignored) {
            // 注册表尚未就绪或异常时返回已收集部分
        }
        final Set<String> frozen = java.util.Collections.unmodifiableSet(out);
        descendantMixinMethodsCache.put(targetInternal, frozen);
        return frozen;
    }

    private boolean isStrictSubclassOf(final String candidate, final String ancestor) {
        String current = candidate;
        int guard = 0;
        while (current != null && guard++ < 128) {
            final String superName = cachedSuperName(current);
            if (superName == null || superName.isEmpty()
                    || "java/lang/Object".equals(superName)) {
                return false;
            }
            if (superName.equals(ancestor)) {
                return true;
            }
            current = superName;
        }
        return false;
    }

    /** 第 91 轮：提前装载“有混入的父目标”，保证子目标变换时继承链已含父目标织入。 */
    private void ensureSuperclassTargetsLoaded(final byte[] classBytes, final String internalName) {
        try {
            String superName = new org.objectweb.asm.ClassReader(classBytes).getSuperName();
            int guard = 0;
            while (superName != null && !"java/lang/Object".equals(superName) && guard++ < 64) {
                if (!registry.applicationsFor(superName).isEmpty()) {
                    if (!superName.equals(internalName) && !transformedBytes.containsKey(superName)
                            && !inProgress.contains(superName)) {
                        try {
                            loadClass(superName.replace('/', '.'), false);
                        } catch (ClassNotFoundException ignored) {
                            // 父目标不可用时按 raw 字节回退；不阻断当前目标加载
                        }
                    }
                    return;
                }
                final byte[] parentBytes = source.readClass(superName);
                if (parentBytes == null) {
                    return;
                }
                superName = new org.objectweb.asm.ClassReader(parentBytes).getSuperName();
            }
        } catch (RuntimeException ignored) {
            // 字节码异常时保持既有路径（findClass 后续会给出明确错误）
        }
    }

    @Override
    protected Class<?> findClass(String name) throws ClassNotFoundException {
                String internalName = name.replace('.', '/');
        // Fabric-ASM 生成的类（ClassTinkerers.define -> clazzes map，如枚举扩展的常量子类）：
        // 由影子加载器直接提供，不在影子树目录里。
        byte[] bytes = com.mcchajian.rt.mod.FabricAsmCompat.generatedClass(internalName);
        final boolean fabricAsmGenerated = bytes != null;
        if (bytes == null) {
            bytes = source.readClass(internalName);
        }
        if (bytes == null) {
            // 第 77 轮：target-merged 直接派发把 handler 复制进影子目标类后，目标类可能引用
            // 模组私有类型；这些模组类经 ShadowClassLoader 解析时又会引用 Sponge API 注解/
            // CallbackInfo（此前由 ModClassLoader 兜底，影子 loader 缺这一层）。与
            // ModClassLoader 对齐，在影子树里按需生成 Sponge API 类型身份。
            final byte[] sponge = SpongeApiSupport.bytesFor(internalName);
            if (sponge != null) {
                return defineClass(name, sponge, 0, sponge.length);
            }
            throw new ClassNotFoundException(name + " is not present in " + source.description());
        }
        // 真实 Fabric Access Widener：先放宽 access 标志，再应用 mixin 变换（与 Fabric 顺序一致：
        // AW 在类加载早期应用，mixin 注入的是放宽后的目标类）。
        final AccessWidener widener = accessWidener;
        if (widener != null && widener.hasRulesFor(internalName)) {
            byte[] widened = widener.widen(internalName, bytes);
            if (widened != bytes) {
                bytes = widened;
                widenedClassNames.add(internalName);
            }
        }
        // 字段可见性放宽：真实 Fabric 模组字节码直接 getstatic 影子类静态字段（如 BuiltInRegistries、
        // Blocks 等），生成器默认字段为 private；这里只放宽访问标志为 public，不改字段语义/存储。
        final byte[] widenedFields = RealShadowSemantics.widenFields(bytes);
        if (widenedFields != bytes) {
            bytes = widenedFields;
        }
        // Fabric-ASM transformation（例如枚举扩展：改写 <clinit>/$values()/$VALUES 并注入新常量）。
        if (!fabricAsmGenerated) {
            bytes = com.mcchajian.rt.mod.FabricAsmCompat.applyShadowHooks(internalName, bytes, this);
        }
        // 真实 Java 值语义（strict 与 init-safe 都启用；不是占位桩）：Identifier/Component/
        // Registry/ResourceKey 等值类方法按 decompiled 1.21.11 语义改写为真实实现。
        // 仅在真实 Fabric intermediary 树启用（旧"派生 intermediary"树编号不同，不能按名改写）。
        final boolean realTree = realIntermediaryTree();
        if (realTree) {
            ensureThrowableClassesLoaded();
        }
        if (realTree && RealShadowSemantics.isTarget(internalName)) {
            ensureStaticSeedsLoaded();
            final byte[] real = RealShadowSemantics.rewrite(internalName, bytes,
                    staticSeeds.containsKey("net/minecraft/class_9334"), registryHooks != null);
            if (real != bytes) {
                bytes = real;
            }
        }
        // init-safe 兼容桩（可开关，默认关闭）：把直接走 ShadowDispatch/cannotDispatch 的影子
        // 方法体替换为安全默认体，让真实模组 onInitialize 继续执行；计数/明细由 ModLoader 输出。
        if (CompatStubs.enabled()) {
            final org.objectweb.asm.tree.ClassNode stubNode = new org.objectweb.asm.tree.ClassNode();
            new org.objectweb.asm.ClassReader(bytes).accept(stubNode, 0);
            if (CompatStubs.rewrite(stubNode, source) > 0) {
                final org.objectweb.asm.ClassWriter stubWriter = new org.objectweb.asm.ClassWriter(0);
                stubNode.accept(stubWriter);
                bytes = stubWriter.toByteArray();
            }
            // init-safe：为模组引用但生成器缺失的带参 MC 构造器注入占位构造器（忽略参数调 this()）。
            final byte[] withPlaceholderCtors = InitSafeConstructors.inject(bytes, internalName);
            if (withPlaceholderCtors != bytes) {
                bytes = withPlaceholderCtors;
            }
        }
        // Identity-based users (e.g. BlockEntityType.isValid) also need this without Fabric.
        if (realTree && FireBlockWeaver.BLOCK.equals(internalName)) {
            bytes = FireBlockWeaver.retainStateOwner(bytes);
        }
        // 第 91 轮：父目标优先的加载期保障。sortedTargetsForLoad() 只覆盖 finishRegistration
        // 的目标循环；若某目标在注册期/延迟校验/其它类加载中被提前装载（如 class_3218 早于
        // class_1937），父目标上的 mixin/接口织入（modernerbeta LevelMixin 的
        // modernerBeta$isModded、CCA MixinChunk 的 getComponentContainer 等）尚未写入
        // transformedBytes，子目标的接口/字段/方法继承解析会偶发退化。这里在变换前沿着
        // 原始父类链找到第一个“有混入应用的父目标”，先装载它（其自身会递归保障更上层）。
        ensureSuperclassTargetsLoaded(bytes, internalName);
        List<MixinApplication> applications = registry.applicationsFor(internalName);
        if (TrackedDataWeaver.TARGET.equals(internalName) && trackedMods == null
                && applications.stream().anyMatch(app -> TrackedDataWeaver.MIXIN.equals(app.mixinFqn()))) {
            // 老树在 defineClass 之后才注入空表，不能把它当作原版快照交给 Fabric。
            transformationLog.add("skipped " + TrackedDataWeaver.MIXIN + ": missing ordered bootstrap or module");
            applications = applications.stream().filter(app -> !TrackedDataWeaver.MIXIN.equals(app.mixinFqn())).toList();
        }
        if (!applications.isEmpty()) {
            if (!inProgress.add(internalName)) {
                throw new ClassNotFoundException("recursive shadow transformation of " + name
                        + " (cycle: " + inProgress + ")");
            }
            try {
                byte[] transformed = MixinTransformer.transform(bytes, applications, this);
                dumpForDebugging(name, transformed);
                if (verify) {
                    MixinVerifier.VerifyResult result = MixinVerifier.verify(transformed, name);
                    if (result.methodsSkipped() > 0) {
                        transformationLog.add("verify-note " + name + ": " + result.notes());
                    }
                }
                bytes = transformed;
                transformedBytes.put(internalName, transformed);
                transformationLog.add(registry.describeApplications(internalName, applications));
            } catch (MixinException e) {
                throw e;
            } catch (RuntimeException e) {
                throw new MixinException("failed to apply mixins to shadow class " + name + ": " + e, e);
            } finally {
                inProgress.remove(internalName);
            }
        }
        final Class<?> defined = defineClass(name, bytes, 0, bytes.length);
        seedStaticFields(defined, internalName);
        if ("net/minecraft/class_7923".equals(internalName)) {
            syncBuiltinRegistryFields(defined);
        }
        if (realTree && RealShadowSemantics.tracks(internalName)) {
            RealShadowRuntime.registerClass(internalName, defined);
        }
        return defined;
    }

    // ------------------------------------------------------------------
    //  Static registry / constant seeding (strict mode, real shadow objects)
    //
    //  真实模组会直接读影子类的静态常量：Blocks.*（1100+ Block 字段）、
    //  ToolMaterial.*、GameRuleCategory.* 等。生成树里这些字段恒为 null（真实值来自
    //  C++/注册表初始化，尚未移植）。这里在类定义后按 `static-seeds.tsv`（由
    //  tools/codegen/gen-nms/static_seed_plan.py 从 tiny 映射生成，位于影子树根的父目录）
    //  把**仍为 null 的非 final 静态字段**播种为真实影子对象：
    //    · block -> new Block + shadowBlockIndex(BlockRegistry.findBlock(NAMED))
    //               （Block.defaultBlockState() 的 C++ handler 依 blockIndex 返回真实 state）
    //    · tool  -> new ToolMaterial(BlockTags.*, 耐久/速度/伤害/附魔值, ItemTags.*)
    //    · grc   -> new GameRuleCategory(new Identifier("minecraft", <named lower>))
    //  仅填充原本 null 的字段；未知 Material / final 字段 / 缺表时跳过，真实失败仍显式。
    // ------------------------------------------------------------------
    private final java.util.Map<String, java.util.List<String[]>> staticSeeds =
            new java.util.LinkedHashMap<String, java.util.List<String[]>>();
    // instance-level: the named-tree loader must not poison the intermediary loader's seed load
    // (named tree has no static-seeds.tsv; a shared static flag made all seeds silently skip).
    private boolean staticSeedsLoaded = false;

    private volatile boolean throwablesLoaded = false;

    private void ensureThrowableClassesLoaded() {
        if (throwablesLoaded) {
            return;
        }
        try {
            final java.nio.file.Path root = source.rootPath();
            if (root == null || root.getParent() == null) {
                return;
            }
            final java.nio.file.Path list = root.getParent().resolve("throwables.txt");
            if (!java.nio.file.Files.isRegularFile(list)) {
                return;
            }
            final java.util.Set<String> names = new java.util.HashSet<String>();
            for (String line : java.nio.file.Files.readAllLines(list,
                    java.nio.charset.StandardCharsets.UTF_8)) {
                final String n = line.trim();
                if (!n.isEmpty()) {
                    names.add(n.replace('.', '/'));
                }
            }
            if (!names.isEmpty()) {
                RealShadowSemantics.setThrowableClasses(names);
            }
            throwablesLoaded = true;
        } catch (Throwable ignored) {
            // best-effort: generated exception classes stay ShadowBase if list missing
        }
    }

    private void ensureStaticSeedsLoaded() {
        if (staticSeedsLoaded) {
            return;
        }
        staticSeedsLoaded = true;
        try {
            final java.nio.file.Path root = source.rootPath();
            if (root == null || root.getParent() == null) {
                return;
            }
            final java.nio.file.Path plan = root.getParent().resolve("static-seeds.tsv");
            if (!java.nio.file.Files.isRegularFile(plan)) {
                return;
            }
            for (String line : java.nio.file.Files.readAllLines(plan,
                    java.nio.charset.StandardCharsets.UTF_8)) {
                if (line.isEmpty() || line.charAt(0) == '#') {
                    continue;
                }
                final String[] cols = line.split("\t", -1);
                if (cols.length < 4) {
                    continue;
                }
                java.util.List<String[]> list = staticSeeds.get(cols[0]);
                if (list == null) {
                    list = new java.util.ArrayList<String[]>();
                    staticSeeds.put(cols[0], list);
                }
                list.add(new String[] {cols[1], cols[2], cols[3]});
            }
        } catch (Throwable ignored) {
            // seeding is best-effort; class loading must not fail because of it
        }
    }

    /** Populate in registry order, not the (alphabetical) field order. In particular,
     * the sound registry also contains 50 sounds registered by collection factories. */
    void seedVanillaRegistry(String field, java.util.function.BiConsumer<String, Object> put) {
        ensureStaticSeedsLoaded();
        if (field.equals("field_41173") && source.has("net/minecraft/ShadowFluids")) {
            try {
                Class<?> fluids = loadClass("net.minecraft.class_3612");
                String[] ids = {"empty", "flowing_water", "water", "flowing_lava", "lava"};
                int[] suffix = {15906, 15909, 15910, 15907, 15908};
                for (int i = 0; i < ids.length; ++i) {
                    Object fluid = fluids.getField("field_" + suffix[i]).get(null);
                    if (fluid == null) throw new IllegalStateException("Missing fluid " + ids[i]);
                    put.accept(ids[i], fluid);
                }
                return;
            } catch (ReflectiveOperationException failure) {
                throw new MixinException("Cannot bind vanilla fluids", failure);
            }
        }
        if (field.equals("field_41173")) return;
        boolean sound = "field_41172".equals(field);
        boolean event = "field_41171".equals(field);
        boolean component = "field_49658".equals(field);
        String owner = switch (field) {
            case "field_41171" -> "net/minecraft/class_5712";
            case "field_41172" -> "net/minecraft/class_3417";
            case "field_41190" -> "net/minecraft/class_5134";
            case "field_49658" -> "net/minecraft/class_9334";
            default -> throw new IllegalArgumentException("No built-in seed table for " + field);
        };
        List<String[]> entries = staticSeeds.get(owner);
        String kind = component ? "component_type" : event ? "game_event" : sound ? "sound" : "ranged_attribute";
        if (entries == null || entries.isEmpty() || !entries.getFirst()[1].equals(kind)) {
            return; // Compatible with trees produced before the server.jar seed plan.
        }
        try {
            if (component) {
                var factory = loadClass("net.minecraft.ShadowComponents").getMethod("type", String.class);
                for (String[] entry : entries) {
                    if ("component_type".equals(entry[1])) put.accept(entry[2], factory.invoke(null, entry[2]));
                }
            } else if (sound) {
                Class<?> identifier = loadClass("net.minecraft.class_2960");
                var id = identifier.getConstructor(String.class, String.class);
                var ctor = loadClass("net.minecraft.class_3414").getConstructor(identifier, java.util.Optional.class);
                int n = 0;
                for (String name : com.mcchajian.rt.command.builtin.SoundRegistryIds.namesStartingWith("", Integer.MAX_VALUE)) {
                    if (com.mcchajian.rt.command.builtin.SoundRegistryIds.id(name) != n++) {
                        throw new IllegalStateException("Out-of-order sound registry: " + name);
                    }
                    put.accept(name, ctor.newInstance(id.newInstance("minecraft", name), java.util.Optional.empty()));
                }
            } else if (event) {
                var ctor = loadClass("net.minecraft.class_5712").getConstructor(int.class);
                for (String[] entry : entries) {
                    String[] args = entry[2].split("[|]", -1);
                    put.accept(args[0], ctor.newInstance(Integer.parseInt(args[1])));
                }
            } else {
                Class<?> ranged = loadClass("net.minecraft.class_1329");
                Class<?> sentiment = loadClass("net.minecraft.class_1320$class_9764");
                var ctor = ranged.getConstructor(String.class, double.class, double.class, double.class);
                var setSync = ranged.getMethod("method_26829", boolean.class);
                var setSentiment = ranged.getMethod("method_60493", sentiment);
                for (String[] entry : entries) {
                    String[] args = entry[2].split("[|]", -1);
                    Object value = ctor.newInstance(args[1], Double.parseDouble(args[2]),
                            Double.parseDouble(args[3]), Double.parseDouble(args[4]));
                    setSync.invoke(value, "1".equals(args[5]));
                    setSentiment.invoke(value, sentiment.getField(args[6]).get(null));
                    put.accept(args[0], value);
                }
            }
        } catch (ReflectiveOperationException failure) {
            throw new MixinException("Cannot bind vanilla registry " + owner, failure);
        }
    }

    private void seedStaticFields(final Class<?> defined, final String internalName) {
        if (!internalName.startsWith("net/minecraft/")) {
            return;
        }
        ensureStaticSeedsLoaded();
        final java.util.List<String[]> plan = staticSeeds.get(internalName);
        if (plan == null || plan.isEmpty()) {
            return;
        }
        for (String[] entry : plan) {
            final String fieldName = entry[0];
            final String kind = entry[1];
            final String named = entry[2];
            try {
                // Generated shadow methods/accessors read the C++ shadow memory slots
                // (getField_<name>/setField_<name>), not the plain Java static field; seed the
                // slot via the static setter (the plain field is only a compile-time declaration).
                // 两种读取路径都要一致：模组字节码常直接 getstatic/getfield **plain 字段**
                // （ShadowFieldAccessRewriter 只改写惰性注册表 owner）；生成的方法/访问器走
                // C++ ShadowMemory 槽。因此 plain 静态字段与 setField_ 槽同时写入。
                java.lang.reflect.Field plain = null;
                try {
                    plain = defined.getDeclaredField(fieldName);
                    if (!java.lang.reflect.Modifier.isStatic(plain.getModifiers())
                            || java.lang.reflect.Modifier.isFinal(plain.getModifiers())) {
                        plain = null;
                    } else {
                        plain.setAccessible(true);
                    }
                } catch (NoSuchFieldException missing) {
                    plain = null;
                }
                java.lang.reflect.Method getter = null;
                java.lang.reflect.Method setter = null;
                try {
                    // Seed rows contain e.g. field_41170, not just 41170. The rewritten
                    // GETSTATIC path calls getField_41170, not getField_field_41170.
                    final String suffix = fieldName.startsWith("field_") ? fieldName.substring(6) : fieldName;
                    getter = defined.getMethod("getField_" + suffix);
                    setter = defined.getMethod("setField_" + suffix, getter.getReturnType());
                    getter.setAccessible(true);
                    setter.setAccessible(true);
                } catch (NoSuchMethodException noAccessor) {
                    getter = null;
                    setter = null;
                }
                if (plain == null && setter == null) {
                    continue;
                }
                if (plain != null && plain.get(null) != null) {
                    continue;
                }
                if (getter != null && getter.invoke(null) != null) {
                    continue;
                }
                final Class<?> fieldType = plain != null ? plain.getType()
                        : (getter != null ? getter.getReturnType() : null);
                if (fieldType == null) {
                    continue;
                }
                Object value = null;
                if ("block".equals(kind)) {
                    final int idx = com.mcchajian.rt.BlockRegistry.findBlock(named);
                    if (idx < 0) {
                        continue;
                    }
                    // Special blocks must be instances of their real subclasses for instanceof checks
                    // (e.g. Fabric FlammableBlockRegistry requires Blocks.FIRE instanceof FireBlock).
                    Class<?> implCls = fieldType;
                    if (("BEEHIVE".equals(named) || "BEE_NEST".equals(named))
                            && fieldType.getName().equals("net.minecraft.class_2248")) {
                        implCls = Class.forName("net.minecraft.class_4481", true, defined.getClassLoader()).asSubclass(fieldType);
                    } else if ("FIRE".equals(named)) {
                        try {
                            implCls = Class.forName("net.minecraft.class_2358", true,
                                    defined.getClassLoader());
                        } catch (ClassNotFoundException missing) {
                            if (!fireTypes.isEmpty()) throw missing;
                        }
                    }
                    final Object block = implCls.getDeclaredConstructor().newInstance();
                    fieldType.getMethod("shadowBlockIndex", int.class).invoke(block, idx);
                    if (fireBlocks != null) fireBlocks[idx] = block;
                    value = block;
                } else if ("spawn_egg".equals(kind)) {
                    int split = named.indexOf('|');
                    ClassLoader loader = defined.getClassLoader();
                    Class<?> entities = Class.forName("net.minecraft.class_1299", true, loader);
                    Object type = entities.getField(named.substring(split + 1)).get(null);
                    value = Class.forName("net.minecraft.ShadowEggs", true, loader)
                            .getMethod("vanilla", String.class, entities).invoke(null, named.substring(0, split), type);
                } else if ("shell".equals(kind)) {
                    final Class<?> shellCls = Class.forName(named, true, defined.getClassLoader());
                    if (shellCls.isInterface()
                            && "net.minecraft.class_2385".equals(shellCls.getName())) {
                        // WritableRegistry interface -> real MappedRegistry shell (writable registry
                        // used by Fabric BuiltInRegistriesAccessor.getWRITABLE_REGISTRY)
                        final Class<?> mapCls = Class.forName("net.minecraft.class_2370", true,
                                defined.getClassLoader());
                        // 第 86 轮：真实 MC 的 WRITABLE_REGISTRY 经 MappedRegistry 三参构造创建，
                        // 使 MappedRegistryMixin 的构造器 RETURN 初始化（fabric 事件字段）执行；
                        // 旧路径用无参影子构造器，绕过初始化，导致 Fabric registry 事件 handler
                        // 读 null 字段。优先走真实三参构造，失败才回退无参。
                        Object writable = null;
                        try {
                            final Class<?> keyCls = Class.forName("net.minecraft.class_5321", true,
                                    defined.getClassLoader());
                            final Class<?> lifecycleCls = Class.forName(
                                    "com.mojang.serialization.Lifecycle", true,
                                    defined.getClassLoader());
                            final Object rootKey = RealShadowRuntime.newResourceKey(keyCls,
                                    "minecraft:root", "minecraft:root");
                            final Object stable = lifecycleCls.getMethod("stable").invoke(null);
                            writable = mapCls.getConstructor(keyCls, lifecycleCls, boolean.class)
                                    .newInstance(rootKey, stable, Boolean.FALSE);
                        } catch (ReflectiveOperationException | RuntimeException ignored) {
                            writable = mapCls.getDeclaredConstructor().newInstance();
                        }
                        value = writable;
                        RealShadowRuntime.bindWritableRoot(value);
                    } else if (shellCls.isInterface()
                            && "net.minecraft.class_2941".equals(shellCls.getName())) {
                        // EntityDataSerializer interface: use the concrete ShadowEntityDataSerializer
                        // (wrapping a real StreamCodec shadow object) from extra-src.
                        final ClassLoader cl = defined.getClassLoader();
                        final Class<?> serCls = Class.forName("net.minecraft.ShadowEntityDataSerializer", true, cl);
                        final Class<?> scCls = Class.forName("net.minecraft.class_10185$_1", true, cl);
                        value = serCls.getConstructor(Class.forName("net.minecraft.class_9139", true, cl))
                                .newInstance(scCls.getDeclaredConstructor().newInstance());
                    } else {
                        value = shellCls.getDeclaredConstructor().newInstance();
                    }
                } else if ("entity_type".equals(kind)) {
                    // EntityType constants: real getDefaultLootTable() = Optional.of(ResourceKey(
                    // LOOT_TABLE, "minecraft:entities/<name>")) unless the builder called
                    // noLootTable(). critters registers loot modifiers via
                    // EntityType.DROWNED.getDefaultLootTable().orElseThrow().
                    final ClassLoader cl = defined.getClassLoader();
                    final Class<?> etCls = Class.forName("net.minecraft.class_1299", true, cl);
                    final Object shell = etCls.getDeclaredConstructor().newInstance();
                    final String path = named.toLowerCase(java.util.Locale.ROOT);
                    Object loot = java.util.Optional.empty();
                    if (!NO_LOOT_ENTITY_TYPES.contains(path)) {
                        final Class<?> idCls = Class.forName("net.minecraft.class_2960", true, cl);
                        final Class<?> rkCls = Class.forName("net.minecraft.class_5321", true, cl);
                        final Object loc = idCls.getConstructor(String.class, String.class)
                                .newInstance("minecraft", "entities/" + path);
                        final Object regId = idCls.getConstructor(String.class, String.class)
                                .newInstance("minecraft", "loot_table");
                        final Object key = rkCls.getConstructor(idCls, idCls).newInstance(regId, loc);
                        loot = java.util.Optional.of(key);
                    }
                    try {
                        etCls.getMethod("setField_16526", java.util.Optional.class).invoke(shell, loot);
                    } catch (NoSuchMethodException ignored) {
                        // plain field only
                    }
                    final java.lang.reflect.Field lootField = etCls.getDeclaredField("field_16526");
                    lootField.setAccessible(true);
                    lootField.set(shell, loot);
                    value = shell;
                } else if ("map".equals(kind)) {
                    value = new java.util.HashMap<Object, Object>();
                } else if ("tool".equals(kind)) {
                    value = newToolMaterial(defined, named);
                } else if ("grc".equals(kind)) {
                    value = newGameRuleCategory(defined, named);
                } else if ("loot_location".equals(kind) || "loot_dye".equals(kind) || "profession_key".equals(kind)) {
                    String method = switch (kind) {
                        case "loot_location" -> "method_269";
                        case "loot_dye" -> "method_61883";
                        default -> "method_66691";
                    };
                    value = defined.getMethod(method, String.class).invoke(null, named);
                } else if ("component_type".equals(kind)) {
                    Object registry = RealShadowRuntime.builtinRegistry(loadClass("net.minecraft.class_2378"), "field_49658");
                    value = java.util.Objects.requireNonNull(RealShadowRuntime.registryGetValue(registry, "minecraft:" + named), named);
                } else if ("common_components".equals(kind)) {
                    value = loadClass("net.minecraft.ShadowComponents").getMethod("common").invoke(null);
                } else if ("sound".equals(kind) || "sound_ref".equals(kind) || "ranged_attribute".equals(kind)
                        || "game_event".equals(kind)) {
                    boolean attribute = "ranged_attribute".equals(kind);
                    boolean event = "game_event".equals(kind);
                    String path = event || attribute ? named.substring(0, named.indexOf('|')) : named;
                    Object registry = RealShadowRuntime.builtinRegistry(
                            loadClass(event ? "net.minecraft.class_7922" : "net.minecraft.class_2378"),
                            event ? "field_41171" : attribute ? "field_41190" : "field_41172");
                    String id = "minecraft:" + path;
                    value = "sound".equals(kind) ? RealShadowRuntime.registryGetValue(registry, id)
                            : ((java.util.Optional<?>) RealShadowRuntime.registryGetHolder(registry, id)).orElseThrow();
                    java.util.Objects.requireNonNull(value, id);
                } else if ("holder".equals(kind)) {
                    // Holder.Reference shadow shell (value not bound; attributes constants only)
                    final Class<?> refCls = Class.forName("net.minecraft.class_6880$class_6883",
                            true, defined.getClassLoader());
                    value = refCls.getDeclaredConstructor().newInstance();
                } else if ("list".equals(kind)) {
                    value = new java.util.ArrayList<Object>();
                } else if ("set".equals(kind)) {
                    value = new java.util.HashSet<Object>();
                } else if ("pos".equals(kind)) {
                    // BlockPos.ZERO: origin position shell (real ctor (int,int,int) from ctor plan).
                    final Class<?> posCls = Class.forName("net.minecraft.class_2338", true,
                            defined.getClassLoader());
                    value = posCls.getConstructor(int.class, int.class, int.class)
                            .newInstance(0, 0, 0);
                } else if ("resourcekey".equals(kind)) {
                    // value = "<registry path>|<NAMED field>" -> real ResourceKey(Identifier registry,
                    // Identifier location) with both plain fields and shadow slots set.
                    final int bar = named.indexOf('|');
                    final String regPath = bar > 0 ? named.substring(0, bar) : "enchantment";
                    final String keyName = bar > 0 ? named.substring(bar + 1) : named;
                    final ClassLoader cl = defined.getClassLoader();
                    final Class<?> idCls = Class.forName("net.minecraft.class_2960", true, cl);
                    final Class<?> rkCls = Class.forName("net.minecraft.class_5321", true, cl);
                    final java.lang.reflect.Constructor<?> idCtor =
                            idCls.getConstructor(String.class, String.class);
                    // ROOT_ID = createRegistryKey(<regPath>): ResourceKey("minecraft:root", "minecraft:<regPath>")
                    final boolean rootId = "ROOT_ID".equals(keyName);
                    final Object regId = idCtor.newInstance("minecraft", rootId ? "root" : regPath);
                    final Object locId = idCtor.newInstance("minecraft",
                            rootId ? regPath.toLowerCase(java.util.Locale.ROOT)
                                    : keyName.toLowerCase(java.util.Locale.ROOT));
                    final Object rk = rkCls.getConstructor(idCls, idCls).newInstance(regId, locId);
                    try {
                        rkCls.getMethod("setField_25137", idCls).invoke(rk, regId);
                        rkCls.getMethod("setField_25138", idCls).invoke(rk, locId);
                    } catch (NoSuchMethodException ignored) {
                        // plain fields only (slot accessors optional)
                    }
                    value = rk;
                } else if ("registrykey".equals(kind)) {
                    // value = exact registry key id ("minecraft:item", "minecraft:worldgen/feature")
                    // -> real ResourceKey(Identifier("minecraft","root"), Identifier(ns, path));
                    // plain fields + shadow slots both populated (same as resourcekey kind).
                    final int colon = named.indexOf(':');
                    final String ns = colon > 0 ? named.substring(0, colon) : "minecraft";
                    final String path = colon > 0 ? named.substring(colon + 1) : named;
                    final ClassLoader cl = defined.getClassLoader();
                    final Class<?> idCls = Class.forName("net.minecraft.class_2960", true, cl);
                    final Class<?> rkCls = Class.forName("net.minecraft.class_5321", true, cl);
                    final java.lang.reflect.Constructor<?> idCtor =
                            idCls.getConstructor(String.class, String.class);
                    final Object regId = idCtor.newInstance("minecraft", "root");
                    final Object locId = idCtor.newInstance(ns, path);
                    final Object rk = rkCls.getConstructor(idCls, idCls).newInstance(regId, locId);
                    try {
                        rkCls.getMethod("setField_25137", idCls).invoke(rk, regId);
                        rkCls.getMethod("setField_25138", idCls).invoke(rk, locId);
                    } catch (NoSuchMethodException ignored) {
                        // plain fields only (slot accessors optional)
                    }
                    value = rk;
                } else if ("tagkey".equals(kind)) {
                    // value = "<registry path>|<NAMED field>" -> real TagKey(ResourceKey, Identifier)
                    final int bar = named.indexOf('|');
                    final String regPath = bar > 0 ? named.substring(0, bar) : "block";
                    final String tagName = bar > 0 ? named.substring(bar + 1) : named;
                    final ClassLoader cl = defined.getClassLoader();
                    final Class<?> idCls = Class.forName("net.minecraft.class_2960", true, cl);
                    final Class<?> rkCls = Class.forName("net.minecraft.class_5321", true, cl);
                    final Class<?> tkCls = Class.forName("net.minecraft.class_6862", true, cl);
                    final java.lang.reflect.Constructor<?> idCtor =
                            idCls.getConstructor(String.class, String.class);
                    final Object id = idCtor.newInstance("minecraft",
                            tagName.toLowerCase(java.util.Locale.ROOT));
                    final Object regId = idCtor.newInstance("minecraft", "root");
                    final Object regKey = rkCls.getConstructor(idCls, idCls)
                            .newInstance(regId, idCtor.newInstance("minecraft", regPath));
                    value = tkCls.getConstructor(rkCls, idCls).newInstance(regKey, id);
                } else if ("holder_sound".equals(kind) || "holder_mobeffect".equals(kind)
                        || "holder_potion".equals(kind) || "holder_enchant".equals(kind)
                        || "holder_instrument".equals(kind) || "holder_jukeboxsong".equals(kind)) {
                    // Holder.Reference shell with a real (empty) value shell bound:
                    // SoundEvent (class_3414), MobEffect (class_1291), Potion (class_1842).
                    final String valueClass;
                    if ("holder_mobeffect".equals(kind)) {
                        valueClass = "net.minecraft.class_1291";
                    } else if ("holder_potion".equals(kind)) {
                        valueClass = "net.minecraft.class_1842";
                    } else if ("holder_enchant".equals(kind)) {
                        valueClass = "net.minecraft.class_1887";
                    } else if ("holder_instrument".equals(kind)) {
                        valueClass = "net.minecraft.class_7444";
                    } else if ("holder_jukeboxsong".equals(kind)) {
                        valueClass = "net.minecraft.class_9793";
                    } else {
                        valueClass = "net.minecraft.class_3414";
                    }
                    final ClassLoader cl = defined.getClassLoader();
                    final Class<?> refCls = Class.forName("net.minecraft.class_6880$class_6883", true, cl);
                    final Object ref = refCls.getDeclaredConstructor().newInstance();
                    try {
                        final Class<?> valueCls = Class.forName(valueClass, true, cl);
                        final Object bound;
                        if ("net.minecraft.class_3414".equals(valueClass)) {
                            // SoundEvent.location() is a compiled record accessor in mods
                            // (FOTSoundEvents: SoundEvents.X.value().location()); build the real
                            // record shell with a placeholder Identifier("minecraft","sound") so
                            // location() is non-null (exact sound id not seeded by static plan).
                            final Class<?> idCls = Class.forName("net.minecraft.class_2960", true, cl);
                            final Object id = idCls.getConstructor(String.class, String.class)
                                    .newInstance("minecraft", "sound");
                            bound = valueCls.getConstructor(idCls, java.util.Optional.class)
                                    .newInstance(id, java.util.Optional.empty());
                            // ctor plan writes plain fields only; generated accessors read the
                            // ShadowMemory ref slots -> sync the slots so location()/fixedRange()
                            // (compiled record accessors) observe the seeded values.
                            try {
                                valueCls.getMethod("setComp_3319", idCls).invoke(bound, id);
                                valueCls.getMethod("setComp_3320", java.util.Optional.class)
                                        .invoke(bound, java.util.Optional.empty());
                            } catch (NoSuchMethodException ignored) {
                                // plain fields only (slot accessors optional)
                            }
                        } else {
                            bound = valueCls.getDeclaredConstructor().newInstance();
                        }
                        final java.lang.reflect.Field vf = refCls.getDeclaredField("field_36453");
                        vf.setAccessible(true);
                        vf.set(ref, bound);
                        try {
                            refCls.getMethod("setField_36453", Object.class).invoke(ref, bound);
                        } catch (NoSuchMethodException ignored) {
                            // plain field only (slot accessor optional)
                        }
                    } catch (Throwable ignored) {
                        // leave value null: real failure remains explicit
                    }
                    value = ref;
                }
                if (value != null) {
                    if (plain != null) {
                        plain.set(null, value);
                    }
                    if (setter != null) {
                        setter.invoke(null, value);
                    }
                    // 第 138 轮：Items(class_1802) 种子对象 → 物品 id identity 表（item tags 用）。
                    if ("net/minecraft/class_1802".equals(internalName)) {
                        RealShadowRuntime.registerShadowItem(value, fieldName);
                    }
                }
            } catch (Throwable failure) {
                if ("spawn_egg".equals(kind) || "sound".equals(kind) || "sound_ref".equals(kind) || "ranged_attribute".equals(kind)
                        || "game_event".equals(kind) || "component_type".equals(kind) || "common_components".equals(kind)
                        || "loot_location".equals(kind) || "loot_dye".equals(kind) || "profession_key".equals(kind)) {
                    throw new MixinException("Cannot seed " + internalName + "." + fieldName + " from " + named, failure);
                }
                if (!fireTypes.isEmpty() && "block".equals(kind) && "FIRE".equals(named)) {
                    throw new MixinException("cannot seed Fabric Blocks.FIRE", failure);
                }
                // leave null: the real failure remains explicit
            }
        }
        // 第 140 轮（round 102）：Items 种子结束后播种 24 个铜类物品/3 个 WeatheringCopperItems
        // holder（Items 字段只建了空壳 holder；详见 RealShadowRuntime.seedCopperItems）。
        if ("net/minecraft/class_1802".equals(internalName)) {
            RealShadowRuntime.seedCopperItems(defined);
        }
    }

    /**
     * EntityType constants whose real builder calls noLootTable() (extracted from 1.21.11
     * EntityType.<clinit>); every other constant gets Optional.of(minecraft:entities/<name>).
     */
    private static final java.util.Set<String> NO_LOOT_ENTITY_TYPES = java.util.Set.of(
            "acacia_boat", "acacia_chest_boat", "area_effect_cloud", "arrow", "bamboo_chest_raft",
            "bamboo_raft", "birch_boat", "birch_chest_boat", "block_display", "breeze_wind_charge",
            "cherry_boat", "cherry_chest_boat", "chest_minecart", "command_block_minecart",
            "dark_oak_boat", "dark_oak_chest_boat", "dragon_fireball", "egg", "ender_pearl",
            "end_crystal", "evoker_fangs", "experience_bottle", "experience_orb", "eye_of_ender",
            "falling_block", "fireball", "firework_rocket", "furnace_minecart", "glow_item_frame",
            "hopper_minecart", "interaction", "item", "item_display", "item_frame", "jungle_boat",
            "jungle_chest_boat", "leash_knot", "lightning_bolt", "llama_spit", "mangrove_boat",
            "mangrove_chest_boat", "marker", "minecart", "oak_boat", "oak_chest_boat",
            "ominous_item_spawner", "painting", "pale_oak_boat", "pale_oak_chest_boat",
            "splash_potion", "lingering_potion", "shulker_bullet", "small_fireball", "snowball",
            "spawner_minecart", "spectral_arrow", "spruce_boat", "spruce_chest_boat", "text_display",
            "tnt", "tnt_minecart", "trident", "wind_charge", "wither_skull", "fishing_bobber");

    /**
     * BuiltInRegistries' plain static fields are still null: the generated accessors were
     * rewritten to real registry handles, but mod/API code that reflects over
     * {@code BuiltInRegistries.class.getFields()} (GlitchCore reads every field whose type is
     * assignable to FabricRegistry) or does a raw getstatic sees null. Copy each rewritten
     * accessor's value into the matching plain static field once, right after the class is
     * defined (the generated class has no <clinit> that could reset them).
     */
    private static void syncBuiltinRegistryFields(final Class<?> defined) {
        for (java.lang.reflect.Field field : defined.getDeclaredFields()) {
            if (!java.lang.reflect.Modifier.isStatic(field.getModifiers())) {
                continue;
            }
            final String name = field.getName();
            if (!name.startsWith("field_")) {
                continue;
            }
            final String type = field.getType().getName();
            if (!"net.minecraft.class_2378".equals(type) && !"net.minecraft.class_7922".equals(type)
                    && !"net.minecraft.class_2385".equals(type)) {
                continue;
            }
            try {
                final java.lang.reflect.Method getter = defined.getMethod(
                        "getField_" + name.substring("field_".length()));
                final Object value = getter.invoke(null);
                if (value != null) {
                    field.setAccessible(true);
                    field.set(null, value);
                }
            } catch (ReflectiveOperationException ignored) {
                // accessor absent: nothing to mirror
            }
        }
    }

    private Object newToolMaterial(Class<?> owner, String named) throws ReflectiveOperationException {
        // 1.21.11 ToolMaterial constants. Reuse the seeded BlockTags and ItemTags objects,
        // including WOOD's different spelling, rather than manufacturing unbound keys.
        record Material(int durability, float speed, float attack, int enchant) {}
        Material stats = switch (named) {
            case "WOOD" -> new Material(59, 2, 0, 15);
            case "STONE" -> new Material(131, 4, 1, 5);
            case "COPPER" -> new Material(190, 5, 1, 13);
            case "IRON" -> new Material(250, 6, 2, 14);
            case "DIAMOND" -> new Material(1561, 8, 3, 10);
            case "GOLD" -> new Material(32, 12, 0, 22);
            case "NETHERITE" -> new Material(2031, 9, 4, 15);
            default -> throw new IllegalArgumentException("unknown ToolMaterial: " + named);
        };
        String name = "WOOD".equals(named) ? "WOODEN" : named;
        Object blocks = toolTag("net/minecraft/class_3481", "block|INCORRECT_FOR_" + name + "_TOOL");
        Object items = toolTag("net/minecraft/class_3489", "item|" + name + "_TOOL_MATERIALS");
        Class<?> tag = loadClass("net.minecraft.class_6862");
        return owner.getConstructor(tag, int.class, float.class, float.class, int.class, tag)
                .newInstance(blocks, stats.durability(), stats.speed(), stats.attack(), stats.enchant(), items);
    }

    private Object toolTag(String owner, String name) throws ReflectiveOperationException {
        Class<?> tags = loadClass(owner.replace('/', '.'));
        for (String[] entry : staticSeeds.getOrDefault(owner, List.of())) {
            if ("tagkey".equals(entry[1]) && name.equals(entry[2])) {
                return java.util.Objects.requireNonNull(tags.getField(entry[0]).get(null), name);
            }
        }
        throw new NoSuchFieldException(owner + ": " + name);
    }

    private Object newGameRuleCategory(final Class<?> owner, final String named) {
        try {
            final ClassLoader cl = owner.getClassLoader();
            final Class<?> idCls = Class.forName("net.minecraft.class_2960", false, cl);
            try {
                final Object id = idCls.getConstructor(String.class, String.class)
                        .newInstance("minecraft", named.toLowerCase(java.util.Locale.ROOT));
                return owner.getConstructor(idCls).newInstance(id);
            } catch (Throwable noId) {
                return owner.getDeclaredConstructor().newInstance();
            }
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** Loads a shadow class, transforming it if mixins target it. */
    public Class<?> loadShadowClass(String name) throws ClassNotFoundException {
        return loadClass(name);
    }

    /**
     * Loads every class targeted by registered mixins and returns them by dotted name.
     * Fails loudly when a target is missing from the shadow tree (config/shadow namespace
     * mismatch).
     */
    /**
     * 第 87 轮：按影子继承深度父类优先的 target 加载顺序。父目标先完成混入/接口织入后，
     * 子目标的 direct handler 才能通过 transformedBytes 解析父类上由其它混入新增的方法/接口。
     */
    public List<String> sortedTargetsForLoad() {
        final List<String> ordered = new ArrayList<String>(registry.targets());
        final Map<String, Integer> depthCache = new LinkedHashMap<String, Integer>();
        for (String target : ordered) {
            depthCache.put(target, shadowHierarchyDepth(target, new LinkedHashSet<String>()));
        }
        ordered.sort((a, b) -> Integer.compare(depthCache.get(a), depthCache.get(b)));
        return ordered;
    }

    public Map<String, Class<?>> preloadAllTargets() throws ClassNotFoundException {
        Map<String, Class<?>> loaded = new LinkedHashMap<String, Class<?>>();
        for (String target : sortedTargetsForLoad()) {
            String name = target.replace('/', '.');
            if (!source.has(target)) {
                throw new MixinException("mixin target class " + name
                        + " is not present in the shadow tree " + source.description()
                        + " (registered targets: " + registry.targets()
                        + "); check the mixin config namespace against the generated shadow tree");
            }
            loaded.put(name, loadShadowClass(name));
        }
        return loaded;
    }

    /** Raw shadow superclass depth (Object/ShadowBase = 0); reads bytes only, no class loading. */
    private int shadowHierarchyDepth(final String internalName, final Set<String> visiting) {
        if (internalName == null || !visiting.add(internalName)) {
            return 0;
        }
        final byte[] bytes = source.readClass(internalName);
        if (bytes == null) {
            return 0;
        }
        final org.objectweb.asm.tree.ClassNode node = new org.objectweb.asm.tree.ClassNode();
        try {
            new org.objectweb.asm.ClassReader(bytes).accept(node, org.objectweb.asm.ClassReader.SKIP_CODE
                    | org.objectweb.asm.ClassReader.SKIP_DEBUG
                    | org.objectweb.asm.ClassReader.SKIP_FRAMES);
        } catch (RuntimeException e) {
            return 0;
        }
        final String superName = node.superName;
        if (superName == null || "java/lang/Object".equals(superName)
                || "gen_nms/shadow/ShadowBase".equals(superName)) {
            return 0;
        }
        return 1 + shadowHierarchyDepth(superName, visiting);
    }

    /** Raw (untransformed) bytes of a shadow class, or null. */
    public byte[] readShadowBytes(String className) {
        return source.readClass(className.replace('.', '/'));
    }

    /** Transformed bytes of a class, or null if it was not transformed. */
    public byte[] transformedBytes(String className) {
        return transformedBytes.get(className.replace('.', '/'));
    }

    /** Human readable log of applied transformations, in load order. */
    public List<String> transformationLog() {
        return Collections.unmodifiableList(transformationLog);
    }

    /** Internal names of all classes that were transformed so far. */
    public Set<String> transformedClassNames() {
        return Collections.unmodifiableSet(transformedBytes.keySet());
    }

    /** Internal names of shadow classes whose access flags were widened by Access Widener. */
    public Set<String> widenedClassNames() {
        return Collections.unmodifiableSet(widenedClassNames);
    }

    @Override
    public void close() throws IOException {
        source.close();
    }

    /** Debug helper: when {@code -Dmixtest.dumpDir=...} is set, write transformed bytes. */
    private static void dumpForDebugging(String className, byte[] bytes) {
        String dumpDir = System.getProperty("mixtest.dumpDir");
        if (dumpDir == null || dumpDir.isEmpty()) {
            return;
        }
        try {
            java.nio.file.Path file = java.nio.file.Path.of(dumpDir)
                    .resolve(className.replace('.', '/') + ".class");
            java.nio.file.Files.createDirectories(file.getParent());
            java.nio.file.Files.write(file, bytes);
        } catch (IOException ignored) {
            // debug helper only
        }
    }
}
