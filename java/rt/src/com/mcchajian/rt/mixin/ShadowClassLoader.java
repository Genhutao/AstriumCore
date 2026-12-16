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

    private boolean realIntermediaryTree() {
        Boolean value = realIntermediaryTree;
        if (value == null) {
            value = Boolean.valueOf(RealShadowSemantics.looksLikeRealIntermediary(source));
            realIntermediaryTree = value;
        }
        return value.booleanValue();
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

    @Override
    protected Class<?> findClass(String name) throws ClassNotFoundException {
        String internalName = name.replace('.', '/');
        byte[] bytes = source.readClass(internalName);
        if (bytes == null) {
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
        // 真实 Java 值语义（strict 与 init-safe 都启用；不是占位桩）：Identifier/Component/
        // Registry/ResourceKey 等值类方法按 decompiled 1.21.11 语义改写为真实实现。
        // 仅在真实 Fabric intermediary 树启用（旧"派生 intermediary"树编号不同，不能按名改写）。
        final boolean realTree = realIntermediaryTree();
        if (realTree) {
            ensureThrowableClassesLoaded();
        }
        if (realTree && RealShadowSemantics.isTarget(internalName)) {
            final byte[] real = RealShadowSemantics.rewrite(internalName, bytes);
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
        List<MixinApplication> applications = registry.applicationsFor(internalName);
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
    //    · tool  -> new ToolMaterial(材料耐久/速度/伤害/附魔值；TagKey 参数暂 null)
    //    · grc   -> new GameRuleCategory(new Identifier("minecraft", <named lower>))
    //  仅填充原本 null 的字段；未知 Material / final 字段 / 缺表时跳过，真实失败仍显式。
    // ------------------------------------------------------------------
    private static final java.util.Map<String, java.util.List<String[]>> STATIC_SEEDS =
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
                java.util.List<String[]> list = STATIC_SEEDS.get(cols[0]);
                if (list == null) {
                    list = new java.util.ArrayList<String[]>();
                    STATIC_SEEDS.put(cols[0], list);
                }
                list.add(new String[] {cols[1], cols[2], cols[3]});
            }
        } catch (Throwable ignored) {
            // seeding is best-effort; class loading must not fail because of it
        }
    }

    private void seedStaticFields(final Class<?> defined, final String internalName) {
        if (!internalName.startsWith("net/minecraft/")) {
            return;
        }
        ensureStaticSeedsLoaded();
        final java.util.List<String[]> plan = STATIC_SEEDS.get(internalName);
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
                    getter = defined.getMethod("getField_" + fieldName);
                    setter = defined.getMethod("setField_" + fieldName, getter.getReturnType());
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
                    if ("FIRE".equals(named)) {
                        try {
                            implCls = Class.forName("net.minecraft.class_2358", true,
                                    defined.getClassLoader());
                        } catch (Throwable ignored) {
                            implCls = fieldType;
                        }
                    }
                    final Object block = implCls.getDeclaredConstructor().newInstance();
                    fieldType.getMethod("shadowBlockIndex", int.class).invoke(block, idx);
                    value = block;
                } else if ("shell".equals(kind)) {
                    final Class<?> shellCls = Class.forName(named, true, defined.getClassLoader());
                    if (shellCls.isInterface()
                            && "net.minecraft.class_2385".equals(shellCls.getName())) {
                        // WritableRegistry interface -> real MappedRegistry shell (writable registry
                        // used by Fabric BuiltInRegistriesAccessor.getWRITABLE_REGISTRY)
                        final Class<?> mapCls = Class.forName("net.minecraft.class_2370", true,
                                defined.getClassLoader());
                        value = mapCls.getDeclaredConstructor().newInstance();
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
                } else if ("map".equals(kind)) {
                    value = new java.util.HashMap<Object, Object>();
                } else if ("tool".equals(kind)) {
                    value = newToolMaterial(defined, named);
                } else if ("grc".equals(kind)) {
                    value = newGameRuleCategory(defined, named);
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
                }
            } catch (Throwable ignored) {
                // leave null: the real failure remains explicit
            }
        }
    }

    private Object newToolMaterial(final Class<?> owner, final String named) {
        try {
            final ClassLoader cl = owner.getClassLoader();
            final Class<?> tagKey = Class.forName("net.minecraft.class_6862", false, cl);
            int durability;
            float speed;
            float attack;
            int enchant;
            switch (named) {
                case "WOOD": durability = 59; speed = 2.0F; attack = 0.0F; enchant = 15; break;
                case "STONE": durability = 131; speed = 4.0F; attack = 1.0F; enchant = 5; break;
                case "IRON": durability = 250; speed = 6.0F; attack = 2.0F; enchant = 14; break;
                case "DIAMOND": durability = 1561; speed = 8.0F; attack = 3.0F; enchant = 10; break;
                case "GOLD": durability = 32; speed = 12.0F; attack = 0.0F; enchant = 22; break;
                case "NETHERITE": durability = 2031; speed = 9.0F; attack = 4.0F; enchant = 15; break;
                case "COPPER": durability = 190; speed = 5.0F; attack = 1.0F; enchant = 13; break;
                default: durability = 100; speed = 4.0F; attack = 1.0F; enchant = 10; break;
            }
            try {
                final java.lang.reflect.Constructor<?> ctor = owner.getDeclaredConstructor(
                        tagKey, int.class, float.class, float.class, int.class, tagKey);
                ctor.setAccessible(true);
                return ctor.newInstance(null, durability, speed, attack, enchant, null);
            } catch (Throwable noCtor) {
                return owner.getDeclaredConstructor().newInstance();
            }
        } catch (Throwable ignored) {
            return null;
        }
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
    public Map<String, Class<?>> preloadAllTargets() throws ClassNotFoundException {
        Map<String, Class<?>> loaded = new LinkedHashMap<String, Class<?>>();
        for (String target : registry.targets()) {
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
