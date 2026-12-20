package com.mcchajian.rt.mixin;

import java.io.Closeable;
import java.io.IOException;
import java.lang.invoke.MethodHandles;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.VarInsnNode;

import com.mcchajian.rt.mixin.MixinInfo.InjectSpec;
import com.mcchajian.rt.mixin.MixinInfo.ModifyVariableSpec;

/**
 * Registry of mixins loaded from mod jars, plus the runtime handler table wiring.
 *
 * <p>One registry corresponds to one mod set / one shadow class loader. It parses each
 * jar's mixin configs, scans the listed mixin classes with ASM, instantiates the mixin
 * classes (dummy handler holders, exactly like Mixin), resolves handler methods, assigns
 * dispatch ids and groups the requests per target shadow class.</p>
 *
 * <h2>Wiring API (for PluginLoader integration)</h2>
 * <pre>
 *   MixinRegistry registry = new MixinRegistry();
 *   for (Path modJar : modJars) registry.registerJar(modJar);        // SERVER side by default
 *   ShadowClassLoader loader = registry.newShadowClassLoader(shadowRoot); // dir or jar
 *   registry.validateTargets(loader.shadowSource());                 // fail on namespace mismatch
 *   Class&lt;?&gt; c = loader.loadShadowClass("net.minecraft...");
 *   // or: loader.preloadAllTargets();                                 // apply everything eagerly
 * </pre>
 *
 * <p>Failure policy: unsupported mixin features throw
 * {@link UnsupportedMixinFeatureException}; missing targets/injection points throw
 * {@link MixinException}. Nothing is skipped silently.</p>
 *
 * <p>Handler ids live in the process-wide {@link MixinDispatch} table, so a runtime should
 * create a single registry for its whole lifetime. Tests that build several registries must
 * call {@link MixinDispatch#clear()} between them.</p>
 */
public final class MixinRegistry implements Closeable {

    /** 进程级 Sponge 运行时类提供者（注解 + CallbackInfo 适配）。 */
    private static final SpongeApiClassLoader SPONGE_API =
            new SpongeApiClassLoader(MixinRegistry.class.getClassLoader());

    private final Map<String, List<MixinApplication>> applications =
            new LinkedHashMap<String, List<MixinApplication>>();
    private final List<MixinInfo> mixins = new ArrayList<MixinInfo>();
    private final List<String> notes = new ArrayList<String>();
    private final List<URLClassLoader> classLoaders = new ArrayList<URLClassLoader>();
    private int nextHandlerId;
    /**
     * 第 59 轮：绑定器在注册 jar 之前挂上 ShadowClassLoader。挂上后：
     *   - 注册期只用 app-parent loader 校验 mixin 类可加载（保留既有 tolerant skip 行为）；
     *   - handler 的真实解析/实例化推迟到 finishHandlers()（binder 完成全部目标类装载之后），
     *     届时用 shadow-aware loader 加载 mixin 类，使 handler 的 net.minecraft.* 参数/返回
     *     类型与影子目标实参是同一类型身份（此前 app 侧副本导致 IllegalArgumentException/
     *     ClassCastException，迫使 107 条 handler 被门控跳过）。
     */
    private ShadowClassLoader shadowLoader;
    private URL[] lastUrls;
    /** 第 59 轮：延迟 handler 解析时，mixin 引用的模组类应委托给共享 ModClassLoader（单一份
     *  类型身份 + Accessor/字段改写/own-mixin 变换），避免在本 loader 里重复定义并触发重复注册。 */
    private ClassLoader modClassLoader;
    /**
     * 第 62 轮：非 named 影子树（intermediary/SRG）的 binder 才启用 refmap 重映射
     * （named -> 目标命名空间成员）；named 树里 mixin 注解本来就是 named，不能重映射。
     */
    private boolean refmapRemap;

    public void attachModClassLoader(final ClassLoader loader) {
        this.modClassLoader = loader;
    }

    public void setRefmapRemap(final boolean enabled) {
        this.refmapRemap = enabled;
    }
    private final List<PendingHandlers> pendingHandlers = new ArrayList<PendingHandlers>();

    /** 绑定包内影子 loader（必须在 registerJar 之前调用；自测/独立用法可不调用=旧即时路径）。 */
    public void attachShadowLoader(final ShadowClassLoader loader) {
        this.shadowLoader = loader;
    }

    /** 推迟解析的 handler 组：ids 已在注册期按顺序分配，方法在 finishHandlers 用 shadow loader 解析。 */
    private static final class PendingHandlers {
        final String mixinFqn;
        final URL[] urls;
        final boolean sponge;
        final MixinInfo info;
        /** 第 61 轮：abstract/interface 实例 handler 的 this 安全分析与具体子类生成为需要原始字节。 */
        final byte[] bytes;
        final List<PendingSpec> specs = new ArrayList<PendingSpec>();

        PendingHandlers(final String mixinFqn, final URL[] urls, final boolean sponge,
                        final MixinInfo info, final byte[] bytes) {
            this.mixinFqn = mixinFqn;
            this.urls = urls;
            this.sponge = sponge;
            this.info = info;
            this.bytes = bytes;
        }
    }

    private static final class PendingSpec {
        final int id;
        final String name;
        final String desc;
        /** 0 = @Inject, 1 = @ModifyVariable, 2 = @ModifyArg, 3 = @Redirect,
         *  4 = @ModifyConstant, 5 = @ModifyReturnValue。 */
        final int kind;

        PendingSpec(final int id, final String name, final String desc, final int kind) {
            this.id = id;
            this.name = name;
            this.desc = desc;
            this.kind = kind;
        }
    }

    /** handler 的 net.minecraft.* 类型必须解析到影子 loader（与目标实参同类型身份）。 */
    private static final class ShadowAwareMixinLoader extends URLClassLoader {
        static {
            ClassLoader.registerAsParallelCapable();
        }

        private final ShadowClassLoader shadow;
        private final java.util.Set<String> mixinNames;
        private final ClassLoader modLoader;
        /** 第 73 轮：mixin internal name -> 唯一目标类 internal name（仅静态 @Shadow 字段重定向）。 */
        private final java.util.Map<String, String> staticShadowTargets;
        /** 第 73 轮：mixin internal name -> 声明的静态 @Shadow 字段名集合。 */
        private final java.util.Map<String, java.util.Set<String>> staticShadowFields;

        ShadowAwareMixinLoader(final URL[] urls, final ClassLoader parent,
                               final ShadowClassLoader shadow,
                               final java.util.Set<String> mixinNames,
                               final ClassLoader modLoader,
                               final java.util.Map<String, String> staticShadowTargets,
                               final java.util.Map<String, java.util.Set<String>> staticShadowFields) {
            super(urls, parent);
            this.shadow = shadow;
            this.mixinNames = mixinNames;
            this.modLoader = modLoader;
            this.staticShadowTargets = staticShadowTargets;
            this.staticShadowFields = staticShadowFields;
        }

        /** 本 loader 负责定义全部 mixin 类（及其内部类），保证混入类继承链在同一 loader。 */
        private boolean isMixinOwned(final String name) {
            if (mixinNames.contains(name)) {
                return true;
            }
            final int dollar = name.indexOf('$');
            if (dollar > 0 && mixinNames.contains(name.substring(0, dollar))) {
                return true;
            }
            return false;
        }

        @Override
        protected Class<?> loadClass(final String name, final boolean resolve)
                throws ClassNotFoundException {
            if (name.startsWith("net.minecraft.")) {
                final Class<?> loaded = shadow.loadClass(name);
                if (resolve) {
                    resolveClass(loaded);
                }
                return loaded;
            }
            // 混入类（含跨 jar 的混入父类/内部类）统一在本 loader 定义，避免
            // ImposterProtoChunkMixin extends AttachmentTargetsMixin 这类跨 loader 继承导致
            // IllegalAccessError；其它非 MC 类（模组类/依赖）优先委托共享 ModClassLoader，
            // 保持与模组运行时同一类型身份与既有类变换。
            final boolean ownMixin = isMixinOwned(name);
            if (!ownMixin && modLoader != null) {
                try {
                    final Class<?> loaded = modLoader.loadClass(name);
                    if (resolve) {
                        resolveClass(loaded);
                    }
                    return loaded;
                } catch (ClassNotFoundException ignored) {
                    // 回退：jar URL / Sponge API / Fabric 入口点 stub
                }
            }
            return super.loadClass(name, resolve);
        }

        @Override
        protected Class<?> findClass(final String name) throws ClassNotFoundException {
            // 第 73 轮：mixin 自身的静态 @Shadow 字段在真实 Mixin 中会合并进目标类；v1 不合并，
            // 而是把 mixin 字节码里 GETSTATIC/PUTSTATIC <mixin>.<shadowStatic> 重定向为
            // GETSTATIC/PUTSTATIC <target>.<shadowStatic>，使 <clinit> TAIL handler（以及其它
            // 静态 handler）读到/写入真正的目标静态字段，而非 mixin 类上未初始化的副本。
            final String internal = name.replace('.', '/');
            final String target = staticShadowTargets.get(internal);
            if (target != null) {
                final URL res = findResource(internal + ".class");
                if (res != null) {
                    try (java.io.InputStream in = res.openStream()) {
                        final byte[] raw = in.readAllBytes();
                        final byte[] rewritten = rewriteStaticShadowFieldRefs(raw, internal, target,
                                staticShadowFields.get(internal));
                        return defineClass(name, rewritten, 0, rewritten.length);
                    } catch (IOException e) {
                        throw new ClassNotFoundException(name, e);
                    }
                }
            }
            try {
                return super.findClass(name);
            } catch (ClassNotFoundException e) {
                // mixin 引用的模组类可能 implements net.fabricmc.api.ModInitializer 等：与
                // ModClassLoader 一样按需合成入口点接口（不复制整套 Fabric API 面，但避免
                // 因缺 fabric-loader 接口导致 mixin handler 解析整批失败）。
                final byte[] stub = com.mcchajian.rt.mod.ModLoader.fabricApiStubBytes(name);
                if (stub != null) {
                    return defineClass(name, stub, 0, stub.length);
                }
                final byte[] sponge = SpongeApiSupport.bytesFor(name.replace('.', '/'));
                if (sponge != null) {
                    return defineClass(name, sponge, 0, sponge.length);
                }
                final byte[] extras = MixinExtrasStubs.bytesFor(name.replace('.', '/'));
                if (extras != null) {
                    return defineClass(name, extras, 0, extras.length);
                }
                throw e;
            }
        }
    }

    /** Registers all mixins of a jar for the dedicated-server side. */
    public void registerJar(Path jar) {
        registerJar(jar, MixinSide.SERVER, null);
    }

    /** Registers all mixins of a jar applicable on {@code side}. */
    public void registerJar(Path jar, MixinSide side) {
        registerJar(jar, side, null);
    }

    /**
     * Registers mixins of a jar; {@code declaredConfigs} 非空时只处理元数据里显式声明的配置
     * （真实模组可用任意配置文件名，且 jar 内可能有未声明的遗留/客户端配置）。
     */
    public void registerJar(Path jar, MixinSide side, java.util.Collection<String> declaredConfigs) {
        registerJar(jar, side, declaredConfigs, java.util.Collections.<Path>emptyList());
    }

    /**
     * Registers mixins of a jar with the other mod jars on the scanning classpath.
     *
     * <p>Real Mixin loads every mod in one class loader, so a mixin class may implement an
     * interface or reference a type from a dependency mod (e.g. bigglobe's
     * {@code BigGlobeConfig_ImplementConfigData} implements Cloth Config's
     * {@code me.shedaniel.autoconfig.ConfigData}). Scanning a jar in isolation made that mixin
     * fail with {@code NoClassDefFoundError: me/shedaniel/autoconfig/ConfigData} and get skipped,
     * so the interface edge was never applied. {@code siblingJars} supplies the other mod jars;
     * the jar's own URL stays first so its own classes always win.</p>
     */
    public void registerJar(Path jar, MixinSide side, java.util.Collection<String> declaredConfigs,
                            List<Path> siblingJars) {
        List<MixinConfig> configs = MixinConfigParser.parseJar(jar, declaredConfigs);
        if (configs.isEmpty()) {
            notes.add(jar.getFileName() + ": no mixin config found (plain mod)");
            return;
        }
        // 父链：Sponge 注解/CallbackInfo 最小面 -> 宿主 classloader；mixin class 的手写
        // handler 参数类型（org.spongepowered...CallbackInfo）由此可解析。
        final java.util.LinkedHashSet<URL> urls = new java.util.LinkedHashSet<URL>();
        urls.add(toUrl(jar));
        if (siblingJars != null) {
            for (final Path sibling : siblingJars) {
                if (sibling != null && !sibling.equals(jar)) {
                    urls.add(toUrl(sibling));
                }
            }
        }
        // 第 75 轮：MixinExtras 最小 API 桩 jar（仅缺失时生效，模组自带真库优先）。打包在
        // URL 末尾，使扫描期 Class.forName 与共享混入 loader 都能解析 Operation/LocalRef 等
        // 类型，避免引用 MixinExtras 的合法混入（Fabric API 各模块等 23 个）因 NCDFE 整条跳过。
        urls.add(MixinExtrasStubs.jarUrl());
        final URL[] loaderUrls = urls.toArray(new URL[0]);
        URLClassLoader loader = new URLClassLoader(loaderUrls, SPONGE_API);
        classLoaders.add(loader);
        lastUrls = loaderUrls;
        for (MixinConfig config : configs) {
            final Refmap refmap;
            if (refmapRemap) {
                Refmap loaded = null;
                try {
                    loaded = Refmap.load(jar, config);
                } catch (RuntimeException e) {
                    notes.add("refmap " + config.sourceEntry() + " from " + jar.getFileName()
                            + ": " + e.getMessage());
                }
                refmap = loaded;
                if (refmap != null) {
                    notes.add("refmap " + config.sourceEntry() + ": " + refmap.source());
                }
            } else {
                refmap = null;
            }
            List<String> classNames = config.mixinFqns(side);
            notes.add("config " + config.sourceEntry() + " from " + jar.getFileName()
                    + ": " + classNames.size() + " mixin class(es) for " + side
                    + ", defaultRequire=" + config.defaultRequire());
            if (side == MixinSide.SERVER && !config.client().isEmpty()) {
                notes.add("config " + config.sourceEntry() + ": skipped client-side mixins "
                        + config.client() + " (server side)");
            }
            if (side == MixinSide.CLIENT && !config.server().isEmpty()) {
                notes.add("config " + config.sourceEntry() + ": skipped server-side mixins "
                        + config.server() + " (client side)");
            }
            for (String mixinFqn : classNames) {
                registerMixin(config, mixinFqn, loader, refmap);
            }
        }
    }

    private void registerMixin(MixinConfig config, String mixinFqn, URLClassLoader loader,
                               Refmap refmap) {
        final byte[] bytes;
        try {
            bytes = readClassBytes(loader, mixinFqn);
        } catch (MixinException e) {
            if (declaresSpongeMixin(loader, mixinFqn)) {
                notes.add("skipped " + mixinFqn + " (" + config.sourceEntry() + "): "
                        + e.getMessage());
                return;
            }
            throw e;
        }
        if (TrackedDataWeaver.MIXIN.equals(mixinFqn)) {
            if (!TrackedDataWeaver.supports(bytes)) {
                notes.add("skipped " + mixinFqn + " (" + config.sourceEntry()
                        + "): unrecognized tracked data mixin; cannot verify HEAD/TAIL handlers");
                return;
            }
            MixinInfo info = new MixinInfo(mixinFqn, config.sourceEntry(), List.of(TrackedDataWeaver.TARGET),
                    List.of(), List.of(), List.of());
            applications.computeIfAbsent(TrackedDataWeaver.TARGET, key -> new ArrayList<>())
                    .add(new MixinApplication(mixinFqn, TrackedDataWeaver.TARGET, info, bytes));
            mixins.add(info);
            return;
        }
        if (FireBlockWeaver.MIXIN.equals(mixinFqn)) {
            if (!FireBlockWeaver.supports(bytes)) {
                notes.add("skipped " + mixinFqn + " (" + config.sourceEntry()
                        + "): unsupported FireBlockMixin bytecode; expected fabric-content-registries-v0 10.2.15+4fc5413f3e");
                return;
            }
            // This exact Fabric mixin is lowered directly into FireBlock. It has no handler
            // holder or dispatch IDs; do not also feed its @Unique field to the v1 scanner.
            MixinInfo info = new MixinInfo(mixinFqn, config.sourceEntry(), List.of(FireBlockWeaver.TARGET),
                    List.of(), List.of(), List.of());
            applications.computeIfAbsent(FireBlockWeaver.TARGET, key -> new ArrayList<>())
                    .add(new MixinApplication(mixinFqn, FireBlockWeaver.TARGET, info));
            mixins.add(info);
            return;
        }
        final boolean sponge = declaresSpongeMixin(bytes);
        final Map<String, String> mixinRefmap = refmap == null ? null : refmap.forMixin(mixinFqn);
        try {
            registerMixinScanned(config, mixinFqn, loader, bytes, sponge, mixinRefmap);
        } catch (UnsupportedMixinFeatureException e) {
            if (!sponge) {
                throw e;
            }
            notes.add("skipped " + mixinFqn + " (" + config.sourceEntry() + "): unsupported "
                    + e.getMessage());
        } catch (MixinException e) {
            if (!sponge) {
                throw e;
            }
            notes.add("skipped " + mixinFqn + " (" + config.sourceEntry() + "): "
                    + e.getMessage());
        } catch (LinkageError | RuntimeException e) {
            if (!sponge) {
                throw e;
            }
            notes.add("skipped " + mixinFqn + " (" + config.sourceEntry() + "): "
                    + e.getClass().getSimpleName() + ": " + e.getMessage());
        }
    }

    private static boolean declaresSpongeMixin(final URLClassLoader loader, final String mixinFqn) {
        try {
            byte[] bytes = readClassBytes(loader, mixinFqn);
            return declaresSpongeMixin(bytes);
        } catch (RuntimeException e) {
            return false;
        }
    }

    private static boolean declaresSpongeMixin(final byte[] bytes) {
        if (bytes == null) {
            return false;
        }
        // 常量池里的注解描述符/类名是纯 ASCII：直接按字节搜索即可（无需解析）。
        String text = new String(bytes, java.nio.charset.StandardCharsets.ISO_8859_1);
        return text.indexOf("Lorg/spongepowered/asm/mixin/Mixin;") >= 0
                || text.indexOf("org/spongepowered/asm/mixin/") >= 0;
    }

    // ------------------------------------------------------ 第 90 轮：注册期延迟类校验

    /**
     * 第 90 轮：注册期 raw loader 反射触发 VerifyError 的 Sponge 混入（典型：handler 自身
     * try/catch 影子异常 class_2987，宿主 classpath 原始影子类尚未 Throwable 化；或影子类型
     * 继承层级导致栈类型校验失败）。注册期不能探测该混入类：反射方法签名会提前装载
     * net.minecraft.* 目标，在全部 mixin 注册完成前/ModClassLoader 绑定前触发目标变换，
     * 冻结不完整混入集合并读不到模组接口字节（第 89 轮教训）。这里只登记应用/待解析 handler
     * 规格，把类校验推迟到 {@link #verifyDeferredMixins()}。
     */
    private static final class DeferredClassVerify {
        final String mixinFqn;
        final URL[] urls;
        final byte[] bytes;
        final MixinInfo info;

        DeferredClassVerify(String mixinFqn, URL[] urls, byte[] bytes, MixinInfo info) {
            this.mixinFqn = mixinFqn;
            this.urls = urls;
            this.bytes = bytes;
            this.info = info;
        }
    }

    private final List<DeferredClassVerify> deferredClassVerifications =
            new ArrayList<DeferredClassVerify>();

    /** 第 90 轮：常规路径下解析出的 handler 列表/是否需实例/实例化校验结果。 */
    private static final class RegistrationHandlers {
        final List<ResolvedHandler> handlers;
        final boolean needsInstance;
        final Object instance;

        RegistrationHandlers(List<ResolvedHandler> handlers, boolean needsInstance,
                             Object instance) {
            this.handlers = handlers;
            this.needsInstance = needsInstance;
            this.instance = instance;
        }
    }

    /**
     * 第 90 轮：延迟校验候选必须至少有一个真正可注入/可织入的受支持内容。
     * 仅含 `@ModifyArg` 的混入（如 cc DataFixersMixin，全部目标为 `<init>` 调用点，变换期
     * 必按规格跳过）不进入延迟校验，避免 0 有效幽灵应用；fish MixinDataFixers 全部规格已在
     * 扫描期按规格跳过（injects 为空），同样不进入。
     */
    private static boolean canDeferVerification(final MixinInfo info) {
        return !info.injects().isEmpty() || !info.modifyVariables().isEmpty()
                || !info.redirects().isEmpty() || !info.modifyConstants().isEmpty()
                || !info.modifyReturnValues().isEmpty() || !info.overwrites().isEmpty()
                || !info.accessors().isEmpty() || !info.interfaces().isEmpty();
    }

    private RegistrationHandlers resolveRegistrationHandlers(String mixinFqn, byte[] bytes,
                                                              MixinInfo info,
                                                              Class<?> mixinClass) {
        // 第 77 轮：abstract/interface 或无无参构造混入的 handler 若因使用 this/目标状态会被
        // 旧安全门控整条跳过，先在 handler 解析/实例化前识别：其中可 target-merged 直接复制
        // 的实例 @Inject handler 标记为 direct-only（不建 holder、不注册 dispatch）；其余仍按
        // 旧门控明确跳过。这样 needsInstance/handlers 列表天然排除 direct-only。
        final boolean abstractMixin = Modifier.isAbstract(mixinClass.getModifiers())
                || mixinClass.isInterface();
        // 懒探测无参构造：只有确实声明了实例 handler 才反射构造器/走安全门控。旧路径对无实例
        // handler 的混入从不实例化，也不应提前触发混入类验证（如 DataFixersMixin）。
        if (DirectInjectSupport.hasAnyInstanceHandler(bytes, info)) {
            final boolean hasNoArgCtor = hasNoArgConstructor(mixinClass);
            if (abstractMixin || !hasNoArgCtor) {
                if (DirectInjectSupport.hasInstanceHandler(bytes, info, hasNoArgCtor)) {
                    if (abstractMixin) {
                        checkAbstractInstanceSafety(mixinFqn, bytes, info);
                    }
                    if (!hasNoArgCtor) {
                        checkNoCtorSafety(mixinFqn, bytes, info);
                    }
                }
            } else {
                // 第 78 轮：concrete no-arg-ctor 混入的实例 handler 若使用目标 this/@Shadow 状态，
                // 旧路径会在独立 holder 上执行（目标强转/字段访问运行期失败）。可复制的按 kind
                // 标 direct-only 改走 target-merged；不可复制的仍保留旧 holder 行为并记录为边界。
                markConcreteInstanceThisSafety(mixinFqn, bytes, info);
            }
        }

        // 注册期先完成所有 handler 的方法存在性校验与实例化校验（保持旧即时路径的 tolerant
        // skip 语义：abstract/interface 带实例 handler、缺少无参构造等在此抛 MixinException，
        // 由 registerMixin 记为跳过；此时尚未分配 handler id，不会产生 id 空洞）。
        final boolean deferred = shadowLoader != null;
        List<ResolvedHandler> handlers = new ArrayList<ResolvedHandler>();
        boolean needsInstance = false;
        for (InjectSpec spec : info.injects()) {
            if (info.directOnlyHandlers().contains(spec.handlerName() + spec.handlerDesc())) {
                continue;
            }
            Method method = resolveHandler(mixinClass, mixinFqn, spec.handlerName(), spec.handlerDesc());
            needsInstance |= !Modifier.isStatic(method.getModifiers());
            handlers.add(new ResolvedHandler(spec, method));
        }
        for (ModifyVariableSpec spec : info.modifyVariables()) {
            if (info.directOnlyHandlers().contains(spec.handlerName() + spec.handlerDesc())) {
                continue;
            }
            Method method = resolveHandler(mixinClass, mixinFqn, spec.handlerName(), spec.handlerDesc());
            needsInstance |= !Modifier.isStatic(method.getModifiers());
            handlers.add(new ResolvedHandler(spec, method));
        }
        for (MixinInfo.ModifyArgSpec spec : info.modifyArgs()) {
            if (info.directOnlyHandlers().contains(spec.handlerName() + spec.handlerDesc())) {
                continue;
            }
            Method method = resolveHandler(mixinClass, mixinFqn, spec.handlerName(), spec.handlerDesc());
            needsInstance |= !Modifier.isStatic(method.getModifiers());
            handlers.add(new ResolvedHandler(spec, method));
        }
        for (MixinInfo.RedirectSpec spec : info.redirects()) {
            if (info.directOnlyHandlers().contains(spec.handlerName() + spec.handlerDesc())) {
                continue;
            }
            Method method = resolveHandler(mixinClass, mixinFqn, spec.handlerName(), spec.handlerDesc());
            needsInstance |= !Modifier.isStatic(method.getModifiers());
            handlers.add(new ResolvedHandler(spec, method));
        }
        for (MixinInfo.ModifyConstantSpec spec : info.modifyConstants()) {
            if (info.directOnlyHandlers().contains(spec.handlerName() + spec.handlerDesc())) {
                continue;
            }
            Method method = resolveHandler(mixinClass, mixinFqn, spec.handlerName(), spec.handlerDesc());
            needsInstance |= !Modifier.isStatic(method.getModifiers());
            handlers.add(new ResolvedHandler(spec, method));
        }
        // 仅在确有实例 MRV handler 时才探测无参构造：getDeclaredConstructor 会触发混入类
        // 链接/校验，而只含 MixinExtras @WrapOperation/未识别注解的混入（如 friendsandfoes
        // DataFixersMixin）自身字节码可能触发验证错误，无 handler 时不应被探测连累。
        Boolean mrvHasNoArgCtor = null;
        for (MixinInfo.ModifyReturnValueSpec spec : info.modifyReturnValues()) {
            if (info.directOnlyHandlers().contains(spec.handlerName() + spec.handlerDesc())) {
                continue;
            }
            Method method = resolveHandler(mixinClass, mixinFqn, spec.handlerName(), spec.handlerDesc());
            if (!Modifier.isStatic(method.getModifiers())) {
                if (mrvHasNoArgCtor == null) {
                    mrvHasNoArgCtor = Boolean.valueOf(hasNoArgConstructor(mixinClass));
                }
                if (!mrvHasNoArgCtor.booleanValue()) {
                    // 第 70 轮：MixinExtras @ModifyReturnValue 常把 handler 写成实例方法；若混入类
                    // 没有无参构造（其构造器按目标签名合并而来），只跳过这一条 MRV 规格，绝不让它
                    // 拖垮该混入其它静态 handler/注入点（否则 artifacts tooltierupgrade.PlayerMixin、
                    // frostiful AnimalEntityMixin 会由「已应用」退化为整条跳过）。
                    AccessorSupport.recordSkip("modifyReturnValue skipped " + mixinFqn + "#"
                            + spec.handlerName() + spec.handlerDesc() + " -> " + spec
                            + ": instance handler but mixin has no no-arg constructor");
                    continue;
                }
            }
            needsInstance |= !Modifier.isStatic(method.getModifiers());
            handlers.add(new ResolvedHandler(spec, method));
        }
        // 校验实例化（延迟路径也在此验证；真实 handler 实例在 finishHandlers 的 shadow 类上重建）。
        // 第 61 轮：abstract/interface 混入类生成具体 holder 子类；含 this/target/@Shadow 状态访问的
        // 实例 handler 在注册期即 tolerant 跳过（绝不半应用/运行期炸）。
        Object instance = needsInstance
                ? instantiate(mixinClass, mixinFqn, info, bytes) : null;
        return new RegistrationHandlers(handlers, needsInstance, instance);
    }

    /**
     * 第 90 轮：延迟校验路径的安全分析（只用字节码，不反射 mixin 类）与 PendingSpec 登记。
     * 抽象/接口混入按“有无参构造”处理（只跑 this 安全分析）；具体类保守按“无无参构造”处理。
     * 所有非 direct-only 规格按正常注册顺序分配 handler id，finishHandlers 在 shadow-aware
     * 共享 loader 中解析方法并实例化。
     */
    private void prepareDeferredHandlers(String mixinFqn, byte[] bytes, MixinInfo info) {
        final int access = new ClassReader(bytes).getAccess();
        final boolean abstractMixin = (access & Opcodes.ACC_ABSTRACT) != 0
                || (access & Opcodes.ACC_INTERFACE) != 0;
        final boolean hasNoArgCtor = abstractMixin;
        if (DirectInjectSupport.hasAnyInstanceHandler(bytes, info)) {
            if (abstractMixin || !hasNoArgCtor) {
                if (DirectInjectSupport.hasInstanceHandler(bytes, info, hasNoArgCtor)) {
                    if (abstractMixin) {
                        checkAbstractInstanceSafety(mixinFqn, bytes, info);
                    }
                    if (!hasNoArgCtor) {
                        checkNoCtorSafety(mixinFqn, bytes, info);
                    }
                }
            } else {
                markConcreteInstanceThisSafety(mixinFqn, bytes, info);
            }
        }
        final PendingHandlers pending = new PendingHandlers(mixinFqn, lastUrls, true, info, bytes);
        for (InjectSpec spec : info.injects()) {
            addDeferredPending(pending, info, spec.handlerName(), spec.handlerDesc(), 0,
                    spec::assignHandlerId);
        }
        for (ModifyVariableSpec spec : info.modifyVariables()) {
            addDeferredPending(pending, info, spec.handlerName(), spec.handlerDesc(), 1,
                    spec::assignHandlerId);
        }
        for (MixinInfo.ModifyArgSpec spec : info.modifyArgs()) {
            addDeferredPending(pending, info, spec.handlerName(), spec.handlerDesc(), 2,
                    spec::assignHandlerId);
        }
        for (MixinInfo.RedirectSpec spec : info.redirects()) {
            addDeferredPending(pending, info, spec.handlerName(), spec.handlerDesc(), 3,
                    spec::assignHandlerId);
        }
        for (MixinInfo.ModifyConstantSpec spec : info.modifyConstants()) {
            addDeferredPending(pending, info, spec.handlerName(), spec.handlerDesc(), 4,
                    spec::assignHandlerId);
        }
        for (MixinInfo.ModifyReturnValueSpec spec : info.modifyReturnValues()) {
            addDeferredPending(pending, info, spec.handlerName(), spec.handlerDesc(), 5,
                    spec::assignHandlerId);
        }
        if (!pending.specs.isEmpty()) {
            pendingHandlers.add(pending);
        }
    }

    private void addDeferredPending(final PendingHandlers pending, final MixinInfo info,
                                    final String name, final String desc, final int kind,
                                    final java.util.function.IntConsumer idAssigner) {
        if (info.directOnlyHandlers().contains(name + desc)) {
            return;
        }
        final int id = nextHandlerId++;
        idAssigner.accept(id);
        pending.specs.add(new PendingSpec(id, name, desc, kind));
    }

    /**
     * 第 90 轮：在全部 mixin 注册完成、ModClassLoader 已绑定之后、任何目标变换之前，由
     * {@code ModMixinBinder.finishRegistration()} 首先调用。逐个用临时 shadow-aware loader
     * 校验延迟混入类：成功则保留应用与 PendingSpec（finishHandlers 用共享 loader 完成解析）；
     * 失败则丢弃该混入的应用与 pending 规格并记录跳过原因（保持 tolerant 语义）。
     */
    public synchronized void verifyDeferredMixins() {
        if (deferredClassVerifications.isEmpty()) {
            return;
        }
        if (shadowLoader == null) {
            deferredClassVerifications.clear();
            return;
        }
        for (DeferredClassVerify d : new ArrayList<DeferredClassVerify>(deferredClassVerifications)) {
            try {
                final java.util.LinkedHashSet<String> probeNames =
                        new java.util.LinkedHashSet<String>();
                probeNames.add(d.mixinFqn);
                final URLClassLoader probe = new ShadowAwareMixinLoader(d.urls, SPONGE_API,
                        shadowLoader, probeNames, modClassLoader,
                        java.util.Collections.<String, String>emptyMap(),
                        java.util.Collections.<String, java.util.Set<String>>emptyMap());
                final Class<?> probeClass = Class.forName(d.mixinFqn, false, probe);
                // 主动触发链接/校验（方法签名解析会装载目标类，此时全部应用已注册且
                // ModClassLoader 已绑定，提前变换得到的字节码包含完整混入集合）。
                probeClass.getDeclaredMethods();
                probeClass.getDeclaredConstructors();
                notes.add("mixin class verified via shadow loader " + d.mixinFqn);
            } catch (Throwable fail) {
                dropMixinApplications(d.mixinFqn);
                dropPendingHandlers(d.mixinFqn);
                notes.add("skipped " + d.mixinFqn + " (" + d.info.sourceEntry() + "): "
                        + fail.getClass().getSimpleName() + ": " + fail.getMessage());
            }
        }
        deferredClassVerifications.clear();
    }

    private void dropMixinApplications(final String mixinFqn) {
        for (List<MixinApplication> list : applications.values()) {
            list.removeIf(app -> mixinFqn.equals(app.mixinFqn()));
        }
        mixins.removeIf(info -> mixinFqn.equals(info.mixinFqn()));
        // 注册期已写入 "mixin <fqn> -> [...]" 说明；延迟校验失败被丢弃后移除，避免与
        // 后续 "skipped <fqn>" 同时出现造成“已应用”误计。
        notes.removeIf(note -> note.startsWith("mixin " + mixinFqn + " ->"));
    }

    private void dropPendingHandlers(final String mixinFqn) {
        pendingHandlers.removeIf(pending -> mixinFqn.equals(pending.mixinFqn));
    }

    private void registerMixinScanned(MixinConfig config, String mixinFqn, URLClassLoader loader,
                                      byte[] bytes, boolean sponge,
                                      Map<String, String> mixinRefmap) {
        MixinInfo info = MixinScanner.scan(mixinFqn, config.sourceEntry(), bytes,
                config.defaultRequire(), mixinRefmap);
        // 第 88 轮：Sponge 混入中超出支持子集的单条规格按规格跳过，并逐条记录（混入其余内容仍应用）。
        for (String skippedSpec : info.skippedSpecs()) {
            notes.add("mixin spec skipped " + mixinFqn + ": " + skippedSpec);
        }
        // 第 77/78 轮：先分析哪些实例 handler（全部已支持注入器）可 target-merged 直接复制进目标类。
        info.setDirectEligibleHandlers(DirectInjectSupport.eligibleDirectHandlers(bytes, info));

        final boolean deferred = shadowLoader != null;
        Class<?> mixinClass;
        RegistrationHandlers resolved = null;
        boolean classDeferred = false;
        try {
            // Sponge mixin 的 <clinit> 可能触碰本运行时没有的 Minecraft 类型；初始化留给真正
            // 实例化 handler holder 时再做（我们只通过反射读方法签名）。
            mixinClass = Class.forName(mixinFqn, !sponge, loader);
            // 第 90 轮：注册期只做“不触碰目标类”的反射解析；VerifyError 延迟到全部注册完成、
            // modLoader 已绑定后（finishRegistration 起始）再用 shadow-aware loader 校验。
            resolved = resolveRegistrationHandlers(mixinFqn, bytes, info, mixinClass);
        } catch (ClassNotFoundException e) {
            throw new MixinException("mixin class " + mixinFqn + " listed in "
                    + config.sourceEntry() + " is not present in the jar", e);
        } catch (VerifyError rawVerify) {
            if (!sponge || shadowLoader == null || !canDeferVerification(info)) {
                throw rawVerify;
            }
            classDeferred = true;
            prepareDeferredHandlers(mixinFqn, bytes, info);
            deferredClassVerifications.add(new DeferredClassVerify(mixinFqn, lastUrls.clone(),
                    bytes, info));
            notes.add("mixin class verification deferred " + mixinFqn + " (raw loader: "
                    + rawVerify.getMessage() + ")");
        }
        final List<ResolvedHandler> handlers = resolved == null
                ? java.util.Collections.<ResolvedHandler>emptyList() : resolved.handlers;
        final boolean needsInstance = resolved != null && resolved.needsInstance;
        final Object instance = resolved == null ? null : resolved.instance;

        if (!classDeferred) {
            if (deferred) {
                PendingHandlers pending = new PendingHandlers(mixinFqn, lastUrls, sponge, info, bytes);
                for (ResolvedHandler handler : handlers) {
                    int id = nextHandlerId++;
                    assignHandlerId(handler, id);
                    pending.specs.add(new PendingSpec(id, handler.method.getName(), handler.desc,
                            handlerKind(handler)));
                }
                if (!pending.specs.isEmpty()) {
                    pendingHandlers.add(pending);
                }
            } else {
                for (ResolvedHandler handler : handlers) {
                    int id = nextHandlerId++;
                    assignHandlerId(handler, id);
                    MixinDispatch.register(id, mixinFqn, handler.method.getName(), handler.desc,
                            instance, handler.method);
                }
            }
        }

        for (String target : info.targets()) {
            List<MixinApplication> list = applications.get(target);
            if (list == null) {
                list = new ArrayList<MixinApplication>();
                applications.put(target, list);
            }
            // @Overwrite/@Unique bodies are transplanted from the mixin class itself, so the
            // binder must keep the bytes for those mixins (it used to keep them only for the
            // spawn-group weaver, which made every @Overwrite a "no bytes recorded" skip).
            // Interface mixins need their bytes too: the target gains the interface edge and the
            // mixin's own implementation of the interface's abstract methods is copied across.
            final boolean needsBytes = SpawnGroupWeaver.candidate(info, bytes)
                    || !info.directOnlyHandlers().isEmpty()
                    || !info.overwrites().isEmpty()
                    || !info.uniqueFields().isEmpty()
                    || !info.uniqueMethods().isEmpty()
                    || !info.interfaces().isEmpty();
            list.add(new MixinApplication(mixinFqn, target, info, needsBytes ? bytes : null));
        }
        mixins.add(info);
        // @Accessor/@Invoker：注册到全局表，供 ModClassLoader 改写调用方/混入类自身字节码。
        AccessorSupport.registerMixin(info.mixinInternalName(), info);
        notes.add("mixin " + mixinFqn + " -> " + info.targets() + " (" + info.injects().size()
                + " @Inject, " + info.modifyVariables().size() + " @ModifyVariable, "
                + info.shadows().size() + " @Shadow, " + info.accessors().size()
                + " @Accessor/@Invoker)");
        for (String extra : AccessorSupport.notes()) {
            if (!notes.contains(extra)) {
                notes.add(extra);
            }
        }
    }

    /**
     * 第 59 轮：在全部目标类装载/变换完成后，用 shadow-aware loader 加载 mixin 类并注册
     * MixinDispatch handler（顺序与注册期分配的 id 一致）。由 ModMixinBinder.finishRegistration
     * 在目标装载循环之后调用。
     */
    public synchronized void finishHandlers() {
        if (pendingHandlers.isEmpty()) {
            return;
        }
        // 第 59 轮：所有 mixin 共用一个 shadow-aware loader（URL 取并集）。真实 Fabric 的
        // 混入类之间存在继承（如 attachment 模块的 ImposterProtoChunkMixin extends
        // AttachmentTargetsMixin），每个 mixin 各自一个 loader 会让父类落在另一个 loader，
        // JVM 报 IllegalAccessError；共用 loader 也与「同一类加载器里解析 mixin」语义一致。
        final java.util.LinkedHashSet<URL> allUrls = new java.util.LinkedHashSet<URL>();
        final java.util.LinkedHashSet<String> mixinNames = new java.util.LinkedHashSet<String>();
        for (PendingHandlers pending : pendingHandlers) {
            for (URL url : pending.urls) {
                allUrls.add(url);
            }
            mixinNames.add(pending.mixinFqn);
        }
        final URL[] unionUrls = allUrls.toArray(new URL[0]);
        final java.util.Map<String, String> staticShadowTargets = new LinkedHashMap<String, String>();
        final java.util.Map<String, java.util.Set<String>> staticShadowFields = new LinkedHashMap<String, java.util.Set<String>>();
        for (PendingHandlers pending : pendingHandlers) {
            final MixinInfo info = pending.info;
            if (info.targets().size() != 1) {
                continue;
            }
            final java.util.Set<String> fields = new LinkedHashSet<String>();
            for (MixinInfo.ShadowMember shadow : info.shadows()) {
                if (shadow.isField() && (shadow.access() & Opcodes.ACC_STATIC) != 0) {
                    fields.add(shadow.name());
                }
            }
            if (!fields.isEmpty()) {
                final String mixinInternal = pending.mixinFqn.replace('.', '/');
                staticShadowTargets.put(mixinInternal, info.targets().get(0));
                staticShadowFields.put(mixinInternal, fields);
            }
        }
        final URLClassLoader sharedLoader = new ShadowAwareMixinLoader(unionUrls, SPONGE_API,
                shadowLoader, mixinNames, modClassLoader, staticShadowTargets, staticShadowFields);
        classLoaders.add(sharedLoader);
        MixinException firstFailure = null;
        for (PendingHandlers pending : pendingHandlers) {
            try {
                final Class<?> mixinClass;
                try {
                    mixinClass = Class.forName(pending.mixinFqn, !pending.sponge, sharedLoader);
                } catch (ClassNotFoundException e) {
                    throw new MixinException("mixin class " + pending.mixinFqn
                            + " listed in " + pending.info.sourceEntry()
                            + " is not present in the jar", e);
                }
                boolean needsInstance = false;
                List<ResolvedHandler> handlers = new ArrayList<ResolvedHandler>();
                for (PendingSpec ps : pending.specs) {
                    Method method = resolveHandler(mixinClass, pending.mixinFqn, ps.name, ps.desc);
                    ResolvedHandler rh;
                    if (ps.kind == 0) {
                        InjectSpec spec = findInject(pending.info, ps.id);
                        if (spec == null) {
                            throw new MixinException("handler id " + ps.id + " missing in "
                                    + pending.mixinFqn);
                        }
                        rh = new ResolvedHandler(spec, method);
                    } else if (ps.kind == 1) {
                        ModifyVariableSpec spec = findModifyVariable(pending.info, ps.id);
                        if (spec == null) {
                            throw new MixinException("handler id " + ps.id + " missing in "
                                    + pending.mixinFqn);
                        }
                        rh = new ResolvedHandler(spec, method);
                    } else if (ps.kind == 2) {
                        MixinInfo.ModifyArgSpec spec = findModifyArg(pending.info, ps.id);
                        if (spec == null) {
                            throw new MixinException("handler id " + ps.id + " missing in "
                                    + pending.mixinFqn);
                        }
                        rh = new ResolvedHandler(spec, method);
                    } else if (ps.kind == 3) {
                        MixinInfo.RedirectSpec spec = findRedirect(pending.info, ps.id);
                        if (spec == null) {
                            throw new MixinException("handler id " + ps.id + " missing in "
                                    + pending.mixinFqn);
                        }
                        rh = new ResolvedHandler(spec, method);
                    } else if (ps.kind == 4) {
                        MixinInfo.ModifyConstantSpec spec = findModifyConstant(pending.info, ps.id);
                        if (spec == null) {
                            throw new MixinException("handler id " + ps.id + " missing in "
                                    + pending.mixinFqn);
                        }
                        rh = new ResolvedHandler(spec, method);
                    } else {
                        MixinInfo.ModifyReturnValueSpec spec = findModifyReturnValue(pending.info, ps.id);
                        if (spec == null) {
                            throw new MixinException("handler id " + ps.id + " missing in "
                                    + pending.mixinFqn);
                        }
                        rh = new ResolvedHandler(spec, method);
                    }
                    handlers.add(rh);
                    needsInstance |= !Modifier.isStatic(method.getModifiers());
                }
                Object instance = needsInstance
                        ? instantiate(mixinClass, pending.mixinFqn, pending.info, pending.bytes)
                        : null;
                for (ResolvedHandler handler : handlers) {
                    MixinDispatch.register(handlerId(handler), pending.mixinFqn,
                            handler.method.getName(), handler.desc, instance, handler.method);
                }
            } catch (Throwable t) {
                // 单个 mixin 解析失败不拖垮其余 handler；记录后继续注册其它 handler。
                // 这与注册期对真实 Sponge mixin 的 tolerant skip 语义一致：不让一个模组的
                // 混入 handler 解析问题把整批已注册 handler 变成不可用（旧实现会级联 out of
                // order）。未注册到的 hook id 仍有 MixinDispatch 占位，调用时报明确错误。
                if (firstFailure == null) {
                    firstFailure = t instanceof MixinException ? (MixinException) t
                            : new MixinException("mixin handler 解析失败 " + pending.mixinFqn
                                    + ": " + t, t);
                }
                addNote("handler skipped " + pending.mixinFqn + ": " + t);
            }
        }
        pendingHandlers.clear();
        if (firstFailure != null) {
            throw firstFailure;
        }
    }

    private static InjectSpec findInject(final MixinInfo info, final int id) {
        for (InjectSpec spec : info.injects()) {
            if (spec.handlerId() == id) {
                return spec;
            }
        }
        return null;
    }

    private static ModifyVariableSpec findModifyVariable(final MixinInfo info, final int id) {
        for (ModifyVariableSpec spec : info.modifyVariables()) {
            if (spec.handlerId() == id) {
                return spec;
            }
        }
        return null;
    }

    private static MixinInfo.ModifyArgSpec findModifyArg(final MixinInfo info, final int id) {
        for (MixinInfo.ModifyArgSpec spec : info.modifyArgs()) {
            if (spec.handlerId() == id) {
                return spec;
            }
        }
        return null;
    }

    private static MixinInfo.RedirectSpec findRedirect(final MixinInfo info, final int id) {
        for (MixinInfo.RedirectSpec spec : info.redirects()) {
            if (spec.handlerId() == id) {
                return spec;
            }
        }
        return null;
    }

    private static MixinInfo.ModifyConstantSpec findModifyConstant(final MixinInfo info,
                                                                   final int id) {
        for (MixinInfo.ModifyConstantSpec spec : info.modifyConstants()) {
            if (spec.handlerId() == id) {
                return spec;
            }
        }
        return null;
    }

    private static MixinInfo.ModifyReturnValueSpec findModifyReturnValue(final MixinInfo info,
                                                                         final int id) {
        for (MixinInfo.ModifyReturnValueSpec spec : info.modifyReturnValues()) {
            if (spec.handlerId() == id) {
                return spec;
            }
        }
        return null;
    }

    private static void assignHandlerId(final ResolvedHandler handler, final int id) {
        if (handler.inject != null) {
            handler.inject.assignHandlerId(id);
        } else if (handler.modifyVariable != null) {
            handler.modifyVariable.assignHandlerId(id);
        } else if (handler.modifyArg != null) {
            handler.modifyArg.assignHandlerId(id);
        } else if (handler.redirect != null) {
            handler.redirect.assignHandlerId(id);
        } else if (handler.modifyConstant != null) {
            handler.modifyConstant.assignHandlerId(id);
        } else {
            handler.modifyReturnValue.assignHandlerId(id);
        }
    }

    private static int handlerId(final ResolvedHandler handler) {
        if (handler.inject != null) {
            return handler.inject.handlerId();
        }
        if (handler.modifyVariable != null) {
            return handler.modifyVariable.handlerId();
        }
        if (handler.modifyArg != null) {
            return handler.modifyArg.handlerId();
        }
        if (handler.redirect != null) {
            return handler.redirect.handlerId();
        }
        if (handler.modifyConstant != null) {
            return handler.modifyConstant.handlerId();
        }
        return handler.modifyReturnValue.handlerId();
    }

    private static int handlerKind(final ResolvedHandler handler) {
        if (handler.inject != null) {
            return 0;
        }
        if (handler.modifyVariable != null) {
            return 1;
        }
        if (handler.modifyArg != null) {
            return 2;
        }
        if (handler.redirect != null) {
            return 3;
        }
        return handler.modifyConstant != null ? 4 : 5;
    }

    /** Applications bound to a target class internal name (empty list when none). */
    public List<MixinApplication> applicationsFor(String targetInternalName) {
        List<MixinApplication> list = applications.get(targetInternalName);
        return list == null ? Collections.<MixinApplication>emptyList() : Collections.unmodifiableList(list);
    }

    /** True when the target still has at least one non-tolerant (self-authored annotation) mixin. */
    public boolean hasStrictApplication(String targetInternalName) {
        for (MixinApplication application : applicationsFor(targetInternalName)) {
            if (!application.info().tolerant()) {
                return true;
            }
        }
        return false;
    }

    /**
     * 移除绑定到该目标的所有真实 Sponge 注解 mixin 应用（目标缺失/变换失败时降级为跳过，
     * 由调用方记录原因）；返回被移除的 mixin 名。自研注解 mixin 不受影响。
     */
    public List<String> dropTolerantApplications(String targetInternalName) {
        List<MixinApplication> list = applications.get(targetInternalName);
        if (list == null) {
            return Collections.emptyList();
        }
        List<String> removed = new ArrayList<String>();
        java.util.Iterator<MixinApplication> iterator = list.iterator();
        while (iterator.hasNext()) {
            MixinApplication application = iterator.next();
            if (application.info().tolerant()) {
                removed.add(application.mixinFqn());
                iterator.remove();
            }
        }
        if (list.isEmpty()) {
            applications.remove(targetInternalName);
        }
        return removed;
    }

    /**
     * Convenience wiring for PluginLoader: creates a {@link ShadowClassLoader} over a
     * generated shadow tree (directory or jar) bound to this registry.
     *
     * <p>Typical use: {@code registry.newShadowClassLoader(shadowRoot)} then
     * {@code loader.loadShadowClass(name)} per class, or {@code loader.preloadAllTargets()}
     * to apply every registered mixin eagerly. Keep the loader (and this registry) alive as
     * long as the classes are used.</p>
     */
    public ShadowClassLoader newShadowClassLoader(Path shadowRoot) {
        return new ShadowClassLoader(shadowRoot, this);
    }

    /** Same as {@link #newShadowClassLoader(Path)} with an explicit parent class loader. */
    public ShadowClassLoader newShadowClassLoader(Path shadowRoot, ClassLoader parent) {
        return new ShadowClassLoader(shadowRoot, this, parent);
    }

    /** True when at least one mixin targets the given internal name. */
    public boolean hasTarget(String targetInternalName) {
        return applications.containsKey(targetInternalName);
    }

    /** All target class internal names, in registration order. */
    public Set<String> targets() {
        return Collections.unmodifiableSet(new LinkedHashSet<String>(applications.keySet()));
    }

    /** All scanned mixin descriptions, in registration order. */
    public List<MixinInfo> mixins() {
        return Collections.unmodifiableList(mixins);
    }

    /** Diagnostic notes collected while registering jars. */
    public List<String> notes() {
        // Include @Accessor/@Invoker resolution notes recorded during target transforms
        // (binder prints notes after finishRegistration, so they are visible there).
        List<String> merged = new ArrayList<String>(notes);
        for (String extra : AccessorSupport.notes()) {
            if (!merged.contains(extra)) {
                merged.add(extra);
            }
        }
        return Collections.unmodifiableList(merged);
    }

    /** 追加诊断/降级记录（由模组接线层登记跳过原因）。 */
    public void addNote(String note) {
        if (note != null && !note.isEmpty()) {
            notes.add(note);
        }
    }

    /**
     * Fails if a registered target class is not present in the shadow tree — this catches
     * a mixin config / shadow namespace mismatch loudly instead of letting the injection
     * silently never happen.
     */
    public void validateTargets(ShadowSource source) {
        List<String> missing = new ArrayList<String>();
        for (String target : applications.keySet()) {
            if (!source.has(target)) {
                missing.add(target.replace('/', '.'));
            }
        }
        if (!missing.isEmpty()) {
            throw new MixinException("mixin target class(es) not present in " + source.description()
                    + ": " + missing + " (mixin config namespace does not match the generated"
                    + " shadow tree; targets registered: " + targets() + ")");
        }
    }

    /** One-line description of what gets applied to a target class, for logs/gates. */
    public String describeApplications(String targetInternalName, List<MixinApplication> list) {
        StringBuilder sb = new StringBuilder("transform ").append(targetInternalName).append(" <- ");
        for (int i = 0; i < list.size(); i++) {
            MixinApplication application = list.get(i);
            if (i > 0) {
                sb.append(", ");
            }
            if (TrackedDataWeaver.MIXIN.equals(application.mixinFqn())) {
                sb.append(application.mixinFqn()).append("(inline register HEAD, clinit TAIL)");
                continue;
            }
            if (FireBlockWeaver.MIXIN.equals(application.mixinFqn())) {
                sb.append(application.mixinFqn()).append("(inline FireBlockHooks, ctor, burn, spread)");
                continue;
            }
            sb.append(application.mixinFqn()).append("(inject=")
                    .append(application.info().injects().size())
                    .append(", modifyVariable=").append(application.info().modifyVariables().size())
                    .append(", accessor=").append(application.info().accessors().size())
                    .append(')');
        }
        return sb.toString();
    }

    @Override
    public void close() {
        for (URLClassLoader loader : classLoaders) {
            try {
                loader.close();
            } catch (IOException ignored) {
                // best effort
            }
        }
        classLoaders.clear();
        AccessorSupport.clear();
    }

    // ------------------------------------------------------------------ helpers

    private static URL toUrl(Path jar) {
        try {
            return jar.toUri().toURL();
        } catch (java.net.MalformedURLException e) {
            throw new MixinException("invalid mod jar path: " + jar, e);
        }
    }

    private static byte[] readClassBytes(ClassLoader loader, String fqn) {
        String resource = fqn.replace('.', '/') + ".class";
        try (java.io.InputStream in = loader.getResourceAsStream(resource)) {
            if (in == null) {
                throw new MixinException("mixin class resource " + resource + " not found in mod jar");
            }
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream(4096);
            byte[] buffer = new byte[8192];
            int read;
            while ((read = in.read(buffer)) >= 0) {
                out.write(buffer, 0, read);
            }
            return out.toByteArray();
        } catch (IOException e) {
            throw new MixinException("cannot read mixin class " + fqn + ": " + e, e);
        }
    }

    private static Method resolveHandler(Class<?> mixinClass, String mixinFqn, String name, String desc) {
        Class<?> current = mixinClass;
        while (current != null && current != Object.class) {
            for (Method method : current.getDeclaredMethods()) {
                if (!method.getName().equals(name)) {
                    continue;
                }
                if (Type.getMethodDescriptor(method).equals(desc)) {
                    return method;
                }
            }
            current = current.getSuperclass();
        }
        throw new MixinException("mixin handler " + mixinFqn + "#" + name + desc
                + " not found (scanned from annotations, so class and annotation are out of sync)");
    }

    /**
     * 第 61 轮：创建 handler holder 实例。
     *
     * <p>真实 Mixin 类几乎都是 {@code abstract class}（handlers 为实例方法）。我们的独立
     * mixin-class 派发需要 holder 实例，因此对 abstract/interface 混入类：先做静态安全检查
     * （handler 的字节码不得把 {@code this} 当目标对象/传递给外部/读写 {@code @Shadow}
     * 字段/强转为目标类型——这些语义需要 target-merged dispatch），通过后生成一个具体子类
     * （同包同 loader，用 {@link MethodHandles.Lookup#defineClass} 定义）并实例化；抽象的
     * {@code @Shadow}/helper 方法在子类里以抛 {@code UnsupportedOperationException} 的桩实现
     * （若 handler 真的调用它们会在运行期明确报错，而不是 vincula 失败）。不满足安全检查的
     * 混入类按既有 tolerant skip 语义整条跳过。</p>
     */
    /**
     * 第 73 轮：把 mixin 类字节码里对自身静态 {@code @Shadow} 字段的 GETSTATIC/PUTSTATIC
     * 重定向到目标类。仅改 FieldInsnNode.owner（栈类型不变），保留原有 StackMapTable。
     */
    private static byte[] rewriteStaticShadowFieldRefs(final byte[] bytes,
                                                       final String mixinInternal,
                                                       final String targetInternal,
                                                       final java.util.Set<String> staticShadowFields) {
        if (staticShadowFields == null || staticShadowFields.isEmpty()) {
            return bytes;
        }
        final ClassNode node = new ClassNode();
        new ClassReader(bytes).accept(node, 0);
        int changed = 0;
        for (MethodNode method : node.methods) {
            for (AbstractInsnNode insn : method.instructions) {
                if (!(insn instanceof FieldInsnNode)) {
                    continue;
                }
                final FieldInsnNode field = (FieldInsnNode) insn;
                if (!field.owner.equals(mixinInternal)) {
                    continue;
                }
                final int op = field.getOpcode();
                if ((op == Opcodes.GETSTATIC || op == Opcodes.PUTSTATIC)
                        && staticShadowFields.contains(field.name)) {
                    field.owner = targetInternal;
                    changed++;
                }
            }
        }
        if (changed == 0) {
            return bytes;
        }
        final ClassWriter writer = new ClassWriter(0);
        node.accept(writer);
        return writer.toByteArray();
    }

    private static boolean hasNoArgConstructor(Class<?> mixinClass) {
        try {
            mixinClass.getDeclaredConstructor();
            return true;
        } catch (NoSuchMethodException e) {
            return false;
        }
    }

    private static Object instantiate(Class<?> mixinClass, String mixinFqn, MixinInfo info,
                                      byte[] bytes) {
        final boolean abstractType = Modifier.isAbstract(mixinClass.getModifiers())
                || mixinClass.isInterface();
        if (abstractType) {
            boolean hasNoArgCtor = true;
            try {
                mixinClass.getDeclaredConstructor();
            } catch (NoSuchMethodException e) {
                hasNoArgCtor = false;
            }
            if (!hasNoArgCtor) {
                // 第 76 轮：抽象混入类普遍只声明目标签名构造器（真实 Mixin 会合并进目标），
                // 没有无参构造。若所有实例 handler 完全不使用 this（checkNoCtorSafety），
                // 生成一个带调用 super(默认值) 构造器的具体 holder 子类，再用
                // Unsafe.allocateInstance 跳过构造器分配实例：handler 只依赖目标实参与静态
                // 资源，等价于静态 handler；构造器副作用/实例状态不使用。接口仍不支持此路径。
                if (mixinClass.isInterface()) {
                    throw new MixinException("mixin class " + mixinFqn
                            + " has no no-arg constructor; v1 requires one to create handler instances", null);
                }
                checkNoCtorSafety(mixinFqn, bytes, info);
                final Class<?> holder = defineHolderNoCtor(mixinClass, mixinFqn);
                return unsafeAllocate(holder, mixinFqn);
            }
            checkAbstractInstanceSafety(mixinFqn, bytes, info);
            final Class<?> holder = defineHolder(mixinClass, mixinFqn);
            try {
                final Constructor<?> ctor = holder.getDeclaredConstructor();
                ctor.setAccessible(true);
                return ctor.newInstance();
            } catch (ReflectiveOperationException e) {
                throw new MixinException("cannot instantiate concrete holder for abstract/interface"
                        + " mixin " + mixinFqn + ": " + e, e);
            }
        }
        try {
            Constructor<?> constructor = mixinClass.getDeclaredConstructor();
            constructor.setAccessible(true);
            return constructor.newInstance();
        } catch (NoSuchMethodException e) {
            // 第 76 轮：具体混入类可以只声明目标签名构造器（真实 Mixin 会把该构造器合并进目标），
            // 因而没有无参构造。仅当该混入所有实例 handler 都不使用 this / 本类实例字段 / 本类
            // @Shadow 实例字段（handler 字节码相当于静态方法）时，用 Unsafe.allocateInstance
            // 跳过构造器创建 holder；handler 只依赖目标实参、静态资源与 CallbackInfo，语义与
            // 静态 handler 等价。任何使用 this 的 handler 仍按 v1 边界明确跳过（不半应用）。
            checkNoCtorSafety(mixinFqn, bytes, info);
            return unsafeAllocate(mixinClass, mixinFqn);
        } catch (ReflectiveOperationException e) {
            throw new MixinException("cannot instantiate mixin class " + mixinFqn + ": " + e, e);
        }
    }

    private static volatile Object unsafeInstance;
    private static volatile Method unsafeAllocateInstance;

    /** 用 {@code sun.misc.Unsafe.allocateInstance} 为无无参构造的安全混入创建 holder。 */
    private static Object unsafeAllocate(final Class<?> mixinClass, final String mixinFqn) {
        try {
            Object unsafe = unsafeInstance;
            Method allocate = unsafeAllocateInstance;
            if (unsafe == null || allocate == null) {
                synchronized (MixinRegistry.class) {
                    if (unsafeInstance == null) {
                        final Class<?> uc = Class.forName("sun.misc.Unsafe");
                        final java.lang.reflect.Field f = uc.getDeclaredField("theUnsafe");
                        f.setAccessible(true);
                        unsafeInstance = f.get(null);
                        unsafeAllocateInstance = uc.getMethod("allocateInstance", Class.class);
                    }
                    unsafe = unsafeInstance;
                    allocate = unsafeAllocateInstance;
                }
            }
            return allocate.invoke(unsafe, mixinClass);
        } catch (Throwable t) {
            throw new MixinException("cannot allocate no-arg-ctor mixin holder " + mixinFqn
                    + ": " + t, t);
        }
    }

    /**
     * 第 76 轮：无无参构造具体混入的 holder 安全门控。所有已识别实例 handler（含其静态 helper
     * 不检查 this；handler 若不使用 this 就不可能调用实例 helper）不得出现 ALOAD 0、不得读写
     * 本类实例字段或 @Shadow 实例字段；本类静态 @Shadow 字段仅当单目标（B4-17 已把访问重定向到
     * 目标类）时允许。构造器被跳过，因此也不得依赖构造器初始化的实例状态（已由无 ALOAD 0 排除）。
     */
    private static void checkNoCtorSafety(final String mixinFqn, final byte[] bytes,
                                          final MixinInfo info) {
        if (bytes == null || bytes.length == 0) {
            throw new MixinException("no-arg-ctor mixin " + mixinFqn
                    + " has no bytes for holder safety analysis");
        }
        final ClassNode cn = new ClassNode();
        new ClassReader(bytes).accept(cn, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        final java.util.Set<String> handlerKeys = new java.util.LinkedHashSet<String>();
        for (InjectSpec spec : info.injects()) {
            handlerKeys.add(spec.handlerName() + spec.handlerDesc());
        }
        for (ModifyVariableSpec spec : info.modifyVariables()) {
            handlerKeys.add(spec.handlerName() + spec.handlerDesc());
        }
        for (MixinInfo.ModifyArgSpec spec : info.modifyArgs()) {
            handlerKeys.add(spec.handlerName() + spec.handlerDesc());
        }
        for (MixinInfo.RedirectSpec spec : info.redirects()) {
            handlerKeys.add(spec.handlerName() + spec.handlerDesc());
        }
        for (MixinInfo.ModifyConstantSpec spec : info.modifyConstants()) {
            handlerKeys.add(spec.handlerName() + spec.handlerDesc());
        }
        for (MixinInfo.ModifyReturnValueSpec spec : info.modifyReturnValues()) {
            handlerKeys.add(spec.handlerName() + spec.handlerDesc());
        }
        final java.util.Set<String> shadowFields = new java.util.HashSet<String>();
        for (MixinInfo.ShadowMember shadow : info.shadows()) {
            if (shadow.isField()) {
                shadowFields.add(shadow.name());
            }
        }
        final boolean singleTarget = info.targets().size() == 1;
        for (MethodNode method : cn.methods) {
            final String key = method.name + method.desc;
            if (!handlerKeys.contains(key) || (method.access & Opcodes.ACC_STATIC) != 0) {
                continue;
            }
            String violation = null;
            for (AbstractInsnNode insn = method.instructions.getFirst(); insn != null;
                 insn = insn.getNext()) {
                final int opcode = insn.getOpcode();
                if (insn instanceof VarInsnNode && opcode == Opcodes.ALOAD
                        && ((VarInsnNode) insn).var == 0) {
                    violation = "no-arg-ctor mixin " + mixinFqn
                            + " handler " + key + " uses this (needs target-merged dispatch or a"
                            + " concrete no-arg constructor holder)";
                    break;
                }
                if (insn instanceof FieldInsnNode) {
                    final FieldInsnNode field = (FieldInsnNode) insn;
                    if (!field.owner.equals(cn.name)) {
                        continue;
                    }
                    final boolean isStatic = opcode == Opcodes.GETSTATIC || opcode == Opcodes.PUTSTATIC;
                    if (!isStatic) {
                        violation = "no-arg-ctor mixin " + mixinFqn
                                + " handler " + key + " accesses own instance field " + field.name
                                + " (needs target-merged dispatch)";
                        break;
                    }
                    if (shadowFields.contains(field.name) && !singleTarget) {
                        violation = "no-arg-ctor mixin " + mixinFqn
                                + " handler " + key + " accesses @Shadow static field " + field.name
                                + " but has multiple targets (static retargeting unavailable)";
                        break;
                    }
                }
            }
            if (violation != null) {
                if (isDirectEligibleHandler(info, key)) {
                    info.markDirectOnlyHandler(key);
                } else {
                    throw new MixinException(violation);
                }
            }
        }
    }

    /** 第 77/78 轮：该 handler key 是否为可 target-merged 直接复制的实例 handler（任意注入器）。 */
    private static boolean isDirectEligibleHandler(final MixinInfo info, final String key) {
        return info.directEligibleHandlers().contains(key)
                && DirectInjectSupport.handlerDescriptions(info).containsKey(key);
    }

    /** 六类已支持注入器的 handler key 集合（第 78 轮起安全门控覆盖全部注入器）。 */
    private static java.util.Set<String> allHandlerKeys(final MixinInfo info) {
        final java.util.Set<String> keys = new java.util.LinkedHashSet<String>();
        for (InjectSpec spec : info.injects()) {
            keys.add(spec.handlerName() + spec.handlerDesc());
        }
        for (ModifyVariableSpec spec : info.modifyVariables()) {
            keys.add(spec.handlerName() + spec.handlerDesc());
        }
        for (MixinInfo.ModifyArgSpec spec : info.modifyArgs()) {
            keys.add(spec.handlerName() + spec.handlerDesc());
        }
        for (MixinInfo.RedirectSpec spec : info.redirects()) {
            keys.add(spec.handlerName() + spec.handlerDesc());
        }
        for (MixinInfo.ModifyConstantSpec spec : info.modifyConstants()) {
            keys.add(spec.handlerName() + spec.handlerDesc());
        }
        for (MixinInfo.ModifyReturnValueSpec spec : info.modifyReturnValues()) {
            keys.add(spec.handlerName() + spec.handlerDesc());
        }
        return keys;
    }

    /**
     * 第 78 轮：concrete no-arg-ctor 混入的实例 handler 安全标记。能直接复制进目标类的
     * target-this 使用标 direct-only；其余（自有字段/lambda 等）保持旧 holder 路径不改变既有
     * 应用范围（作为已知边界，后续轮次合并字段/捕获后处理）。
     */
    private static void markConcreteInstanceThisSafety(final String mixinFqn, final byte[] bytes,
                                                       final MixinInfo info) {
        if (bytes == null || bytes.length == 0) {
            return;
        }
        final ClassNode cn = new ClassNode();
        new ClassReader(bytes).accept(cn, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        final java.util.Set<String> handlerKeys = allHandlerKeys(info);
        final java.util.Set<String> shadowFields = new java.util.HashSet<String>();
        for (MixinInfo.ShadowMember shadow : info.shadows()) {
            if (shadow.isField()) {
                shadowFields.add(shadow.name());
            }
        }
        final java.util.Map<String, MethodNode> all = new java.util.HashMap<String, MethodNode>();
        for (MethodNode method : cn.methods) {
            all.put(method.name + method.desc, method);
        }
        for (String key : handlerKeys) {
            final MethodNode handler = all.get(key);
            if (handler == null || (handler.access & Opcodes.ACC_STATIC) != 0) {
                continue;
            }
            try {
                checkThisUsage(cn, handler, all, shadowFields, mixinFqn,
                        new java.util.HashSet<String>());
            } catch (MixinException e) {
                if (isDirectEligibleHandler(info, key)) {
                    info.markDirectOnlyHandler(key);
                }
            }
        }
    }

    /**
     * abstract/interface 混入类的实例 handler 安全门控：handler（及它调用的本类 helper）
     * 只能把 {@code this} 用于本类自有字段/方法，不能读写 {@code @Shadow} 字段、不能把
     * {@code this} 传给外部方法/强转成目标类型、不能把它当值传递或返回；否则整条混入类跳过。
     * 静态 {@code @Shadow} 字段访问（不经过 this）也在字节码里检测。
     */
    private static void checkAbstractInstanceSafety(final String mixinFqn, final byte[] bytes,
                                                    final MixinInfo info) {
        if (bytes == null || bytes.length == 0) {
            return;
        }
        final ClassNode cn = new ClassNode();
        new ClassReader(bytes).accept(cn, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        final java.util.Set<String> handlerKeys = allHandlerKeys(info);
        final java.util.Set<String> shadowFields = new java.util.HashSet<String>();
        for (MixinInfo.ShadowMember shadow : info.shadows()) {
            if (shadow.isField()) {
                shadowFields.add(shadow.name());
            }
        }
        final java.util.Map<String, MethodNode> all = new java.util.HashMap<String, MethodNode>();
        for (MethodNode method : cn.methods) {
            all.put(method.name + method.desc, method);
        }
        for (String key : handlerKeys) {
            final MethodNode handler = all.get(key);
            if (handler != null && (handler.access & Opcodes.ACC_STATIC) == 0) {
                try {
                    checkThisUsage(cn, handler, all, shadowFields, mixinFqn,
                            new java.util.HashSet<String>());
                } catch (MixinException e) {
                    if (isDirectEligibleHandler(info, key)) {
                        info.markDirectOnlyHandler(key);
                    } else {
                        throw e;
                    }
                }
            }
        }
    }

    private static void checkThisUsage(final ClassNode cn, final MethodNode method,
                                       final java.util.Map<String, MethodNode> all,
                                       final java.util.Set<String> shadowFields,
                                       final String mixinFqn,
                                       final java.util.Set<String> visiting) {
        final String key = method.name + method.desc;
        if (!visiting.add(key)) {
            return;
        }
        for (AbstractInsnNode insn = method.instructions.getFirst(); insn != null;
             insn = insn.getNext()) {
            if (insn instanceof FieldInsnNode) {
                final FieldInsnNode field = (FieldInsnNode) insn;
                if (field.owner.equals(cn.name) && shadowFields.contains(field.name)) {
                    throw new MixinException("abstract/interface mixin " + mixinFqn
                            + " handler " + key + " accesses @Shadow field " + field.name
                            + " on the mixin instance (target state is not merged in v1)");
                }
            }
            if (!(insn instanceof VarInsnNode) || insn.getOpcode() != Opcodes.ALOAD
                    || ((VarInsnNode) insn).var != 0) {
                continue;
            }
            AbstractInsnNode next = insn.getNext();
            while (next != null && next.getOpcode() < 0) {
                next = next.getNext();
            }
            if (next instanceof FieldInsnNode) {
                final FieldInsnNode field = (FieldInsnNode) next;
                final boolean own = field.owner.equals(cn.name)
                        || (cn.superName != null && field.owner.equals(cn.superName));
                if (!own) {
                    throw new MixinException("abstract/interface mixin " + mixinFqn
                            + " handler " + key + " accesses target field " + field.owner + "."
                            + field.name + " via this (needs target-merged dispatch)");
                }
                if (shadowFields.contains(field.name)) {
                    throw new MixinException("abstract/interface mixin " + mixinFqn
                            + " handler " + key + " accesses @Shadow field " + field.name
                            + " on the mixin instance (target state is not merged in v1)");
                }
            } else if (next instanceof MethodInsnNode) {
                final MethodInsnNode call = (MethodInsnNode) next;
                final boolean own = call.owner.equals(cn.name)
                        || (cn.superName != null && call.owner.equals(cn.superName));
                if (!own) {
                    throw new MixinException("abstract/interface mixin " + mixinFqn
                            + " handler " + key + " passes this to " + call.owner + "."
                            + call.name + call.desc + " (needs target-merged dispatch)");
                }
                final MethodNode helper = all.get(call.name + call.desc);
                if (helper != null) {
                    checkThisUsage(cn, helper, all, shadowFields, mixinFqn, visiting);
                } else {
                    // 第 94 轮：handler 通过 this 调用混入自身未声明的方法（继承自目标或
                    // 接口抽象方法，如 ServerCommon handler 调 getAddon()）；holder 实例没有
                    // 目标状态/子类实现，必须在 direct-eligible 时改走 target-merged 复制
                    // （onPlayPong 因而与 handle 一样被标 direct-only），否则不能安全运行。
                    throw new MixinException("abstract/interface mixin " + mixinFqn
                            + " handler " + key + " calls inherited/interface method " + call.name
                            + call.desc + " via this (needs target-merged dispatch)");
                }
            } else if (next instanceof org.objectweb.asm.tree.TypeInsnNode
                    && next.getOpcode() == Opcodes.CHECKCAST) {
                final String cast = ((org.objectweb.asm.tree.TypeInsnNode) next).desc;
                if (!cast.equals(cn.name)) {
                    throw new MixinException("abstract/interface mixin " + mixinFqn
                            + " handler " + key + " casts this to " + cast
                            + " (needs target-merged dispatch)");
                }
            } else {
                throw new MixinException("abstract/interface mixin " + mixinFqn + " handler "
                        + key + " uses this as a value (needs target-merged dispatch)");
            }
        }
    }

    /** 生成 abstract/interface 混入类的具体 holder 子类（同包、同 loader）。 */
    private static Class<?> defineHolder(final Class<?> mixinClass, final String mixinFqn) {
        final String mixinInternal = mixinClass.getName().replace('.', '/');
        final String holderInternal = mixinInternal + "$$McchajianHolder";
        final String superInternal = mixinClass.isInterface()
                ? "java/lang/Object" : mixinInternal;
        final String[] interfaces = mixinClass.isInterface()
                ? new String[] {mixinInternal} : null;
        final ClassWriter writer = new ClassWriter(ClassWriter.COMPUTE_MAXS
                | ClassWriter.COMPUTE_FRAMES) {
            @Override
            protected ClassLoader getClassLoader() {
                return mixinClass.getClassLoader();
            }

            @Override
            protected String getCommonSuperClass(final String type1, final String type2) {
                return "java/lang/Object";
            }
        };
        writer.visit(Opcodes.V21, Opcodes.ACC_PUBLIC | Opcodes.ACC_SUPER | Opcodes.ACC_SYNTHETIC,
                holderInternal, null, superInternal, interfaces);
        {
            final org.objectweb.asm.MethodVisitor ctor = writer.visitMethod(Opcodes.ACC_PUBLIC,
                    "<init>", "()V", null, null);
            ctor.visitCode();
            ctor.visitVarInsn(Opcodes.ALOAD, 0);
            ctor.visitMethodInsn(Opcodes.INVOKESPECIAL, superInternal, "<init>", "()V", false);
            ctor.visitInsn(Opcodes.RETURN);
            ctor.visitMaxs(0, 0);
            ctor.visitEnd();
        }
        for (Method abstractMethod : collectAbstractMethods(mixinClass)) {
            final String desc = Type.getMethodDescriptor(abstractMethod);
            final org.objectweb.asm.MethodVisitor mv = writer.visitMethod(Opcodes.ACC_PUBLIC,
                    abstractMethod.getName(), desc, null, null);
            mv.visitCode();
            mv.visitTypeInsn(Opcodes.NEW, "java/lang/UnsupportedOperationException");
            mv.visitInsn(Opcodes.DUP);
            mv.visitLdcInsn("abstract mixin member " + mixinFqn + "#"
                    + abstractMethod.getName() + desc + " invoked on mixin holder");
            mv.visitMethodInsn(Opcodes.INVOKESPECIAL, "java/lang/UnsupportedOperationException",
                    "<init>", "(Ljava/lang/String;)V", false);
            mv.visitInsn(Opcodes.ATHROW);
            mv.visitMaxs(0, 0);
            mv.visitEnd();
        }
        writer.visitEnd();
        try {
            final MethodHandles.Lookup lookup = MethodHandles.privateLookupIn(mixinClass,
                    MethodHandles.lookup());
            return lookup.defineClass(writer.toByteArray());
        } catch (IllegalAccessException | LinkageError e) {
            throw new MixinException("cannot define concrete holder for abstract/interface mixin "
                    + mixinFqn + ": " + e, e);
        }
    }

    /**
     * 第 76 轮：为「抽象且无无参构造」的安全混入生成具体 holder 子类。holder 构造器按所选
     * super 构造器签名生成（默认 null/0/false 实参仅用于字节码校验），实例通过
     * {@code Unsafe.allocateInstance} 分配、构造器不执行；抽象方法以抛
     * {@link UnsupportedOperationException} 的桩实现。
     */
    private static Class<?> defineHolderNoCtor(final Class<?> mixinClass, final String mixinFqn) {
        final Constructor<?>[] ctors = mixinClass.getDeclaredConstructors();
        if (ctors.length == 0) {
            throw new MixinException("no-arg-ctor mixin " + mixinFqn
                    + " declares no constructor to build holder super call", null);
        }
        final java.util.List<String> descs = new ArrayList<String>();
        for (Constructor<?> c : ctors) {
            descs.add(Type.getConstructorDescriptor(c));
        }
        java.util.Collections.sort(descs);
        final String ctorDesc = descs.get(0);
        final String mixinInternal = mixinClass.getName().replace('.', '/');
        final String holderInternal = mixinInternal + "$$McchajianNoCtorHolder";
        final ClassWriter writer = new ClassWriter(ClassWriter.COMPUTE_MAXS
                | ClassWriter.COMPUTE_FRAMES) {
            @Override
            protected ClassLoader getClassLoader() {
                return mixinClass.getClassLoader();
            }

            @Override
            protected String getCommonSuperClass(final String type1, final String type2) {
                return "java/lang/Object";
            }
        };
        writer.visit(Opcodes.V21, Opcodes.ACC_PUBLIC | Opcodes.ACC_SUPER | Opcodes.ACC_SYNTHETIC,
                holderInternal, null, mixinInternal, null);
        {
            final org.objectweb.asm.MethodVisitor ctor = writer.visitMethod(Opcodes.ACC_PUBLIC,
                    "<init>", ctorDesc, null, null);
            ctor.visitCode();
            ctor.visitVarInsn(Opcodes.ALOAD, 0);
            int slot = 1;
            for (Type arg : Type.getArgumentTypes(ctorDesc)) {
                ctor.visitVarInsn(arg.getOpcode(Opcodes.ILOAD), slot);
                slot += arg.getSize();
            }
            ctor.visitMethodInsn(Opcodes.INVOKESPECIAL, mixinInternal, "<init>", ctorDesc, false);
            ctor.visitInsn(Opcodes.RETURN);
            ctor.visitMaxs(0, 0);
            ctor.visitEnd();
        }
        for (Method abstractMethod : collectAbstractMethods(mixinClass)) {
            final String desc = Type.getMethodDescriptor(abstractMethod);
            final org.objectweb.asm.MethodVisitor mv = writer.visitMethod(Opcodes.ACC_PUBLIC,
                    abstractMethod.getName(), desc, null, null);
            mv.visitCode();
            mv.visitTypeInsn(Opcodes.NEW, "java/lang/UnsupportedOperationException");
            mv.visitInsn(Opcodes.DUP);
            mv.visitLdcInsn("abstract mixin member " + mixinFqn + "#"
                    + abstractMethod.getName() + desc + " invoked on no-ctor mixin holder");
            mv.visitMethodInsn(Opcodes.INVOKESPECIAL, "java/lang/UnsupportedOperationException",
                    "<init>", "(Ljava/lang/String;)V", false);
            mv.visitInsn(Opcodes.ATHROW);
            mv.visitMaxs(0, 0);
            mv.visitEnd();
        }
        writer.visitEnd();
        try {
            final MethodHandles.Lookup lookup = MethodHandles.privateLookupIn(mixinClass,
                    MethodHandles.lookup());
            return lookup.defineClass(writer.toByteArray());
        } catch (IllegalAccessException | LinkageError e) {
            throw new MixinException("cannot define no-ctor holder for abstract mixin "
                    + mixinFqn + ": " + e, e);
        }
    }

    private static java.util.List<Method> collectAbstractMethods(final Class<?> mixinClass) {
        final java.util.LinkedHashMap<String, Method> out =
                new java.util.LinkedHashMap<String, Method>();
        for (Class<?> c = mixinClass; c != null && c != Object.class; c = c.getSuperclass()) {
            for (Method m : c.getDeclaredMethods()) {
                if (Modifier.isAbstract(m.getModifiers())) {
                    out.putIfAbsent(m.getName() + Type.getMethodDescriptor(m), m);
                }
            }
        }
        for (Method m : mixinClass.getMethods()) {
            if (Modifier.isAbstract(m.getModifiers())) {
                out.putIfAbsent(m.getName() + Type.getMethodDescriptor(m), m);
            }
        }
        // 已有具体实现（含子类/接口 default）的签名不需要桩。
        for (Class<?> c = mixinClass; c != null && c != Object.class; c = c.getSuperclass()) {
            for (Method m : c.getDeclaredMethods()) {
                if (!Modifier.isAbstract(m.getModifiers()) && !Modifier.isStatic(m.getModifiers())) {
                    out.remove(m.getName() + Type.getMethodDescriptor(m));
                }
            }
        }
        for (Method m : mixinClass.getMethods()) {
            if (!Modifier.isAbstract(m.getModifiers()) && !Modifier.isStatic(m.getModifiers())) {
                out.remove(m.getName() + Type.getMethodDescriptor(m));
            }
        }
        return new ArrayList<Method>(out.values());
    }

    private static final class ResolvedHandler {
        final InjectSpec inject;
        final ModifyVariableSpec modifyVariable;
        final MixinInfo.ModifyArgSpec modifyArg;
        final MixinInfo.RedirectSpec redirect;
        final MixinInfo.ModifyConstantSpec modifyConstant;
        final MixinInfo.ModifyReturnValueSpec modifyReturnValue;
        final Method method;
        final String desc;

        ResolvedHandler(InjectSpec inject, Method method) {
            this.inject = inject;
            this.modifyVariable = null;
            this.modifyArg = null;
            this.redirect = null;
            this.modifyConstant = null;
            this.modifyReturnValue = null;
            this.method = method;
            this.desc = inject.handlerDesc();
        }

        ResolvedHandler(ModifyVariableSpec modifyVariable, Method method) {
            this.inject = null;
            this.modifyVariable = modifyVariable;
            this.modifyArg = null;
            this.redirect = null;
            this.modifyConstant = null;
            this.modifyReturnValue = null;
            this.method = method;
            this.desc = modifyVariable.handlerDesc();
        }

        ResolvedHandler(MixinInfo.ModifyArgSpec modifyArg, Method method) {
            this.inject = null;
            this.modifyVariable = null;
            this.modifyArg = modifyArg;
            this.redirect = null;
            this.modifyConstant = null;
            this.modifyReturnValue = null;
            this.method = method;
            this.desc = modifyArg.handlerDesc();
        }

        ResolvedHandler(MixinInfo.RedirectSpec redirect, Method method) {
            this.inject = null;
            this.modifyVariable = null;
            this.modifyArg = null;
            this.redirect = redirect;
            this.modifyConstant = null;
            this.modifyReturnValue = null;
            this.method = method;
            this.desc = redirect.handlerDesc();
        }

        ResolvedHandler(MixinInfo.ModifyConstantSpec modifyConstant, Method method) {
            this.inject = null;
            this.modifyVariable = null;
            this.modifyArg = null;
            this.redirect = null;
            this.modifyConstant = modifyConstant;
            this.modifyReturnValue = null;
            this.method = method;
            this.desc = modifyConstant.handlerDesc();
        }

        ResolvedHandler(MixinInfo.ModifyReturnValueSpec modifyReturnValue, Method method) {
            this.inject = null;
            this.modifyVariable = null;
            this.modifyArg = null;
            this.redirect = null;
            this.modifyConstant = null;
            this.modifyReturnValue = modifyReturnValue;
            this.method = method;
            this.desc = modifyReturnValue.handlerDesc();
        }
    }
}
