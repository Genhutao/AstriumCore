package com.mcchajian.rt.mixin;

import java.io.Closeable;
import java.io.IOException;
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

import org.objectweb.asm.Type;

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
        URLClassLoader loader = new URLClassLoader(urls.toArray(new URL[0]), SPONGE_API);
        classLoaders.add(loader);
        for (MixinConfig config : configs) {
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
                registerMixin(config, mixinFqn, loader);
            }
        }
    }

    private void registerMixin(MixinConfig config, String mixinFqn, URLClassLoader loader) {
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
        try {
            registerMixinScanned(config, mixinFqn, loader, bytes, sponge);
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

    private void registerMixinScanned(MixinConfig config, String mixinFqn, URLClassLoader loader,
                                      byte[] bytes, boolean sponge) {
        MixinInfo info = MixinScanner.scan(mixinFqn, config.sourceEntry(), bytes, config.defaultRequire());

        Class<?> mixinClass;
        try {
            // Sponge mixin 的 <clinit> 可能触碰本运行时没有的 Minecraft 类型；初始化留给真正
            // 实例化 handler holder 时再做（我们只通过反射读方法签名）。
            mixinClass = Class.forName(mixinFqn, !sponge, loader);
        } catch (ClassNotFoundException e) {
            throw new MixinException("mixin class " + mixinFqn + " listed in "
                    + config.sourceEntry() + " is not present in the jar", e);
        }

        List<ResolvedHandler> handlers = new ArrayList<ResolvedHandler>();
        boolean needsInstance = false;
        for (InjectSpec spec : info.injects()) {
            Method method = resolveHandler(mixinClass, mixinFqn, spec.handlerName(), spec.handlerDesc());
            handlers.add(new ResolvedHandler(spec, method));
            needsInstance |= !Modifier.isStatic(method.getModifiers());
        }
        for (ModifyVariableSpec spec : info.modifyVariables()) {
            Method method = resolveHandler(mixinClass, mixinFqn, spec.handlerName(), spec.handlerDesc());
            handlers.add(new ResolvedHandler(spec, method));
            needsInstance |= !Modifier.isStatic(method.getModifiers());
        }
        Object instance = needsInstance ? instantiate(mixinClass, mixinFqn) : null;

        for (ResolvedHandler handler : handlers) {
            int id = nextHandlerId++;
            if (handler.inject != null) {
                handler.inject.assignHandlerId(id);
                MixinDispatch.register(id, mixinFqn, handler.method.getName(), handler.desc, instance,
                        handler.method);
            } else {
                handler.modifyVariable.assignHandlerId(id);
                MixinDispatch.register(id, mixinFqn, handler.method.getName(), handler.desc, instance,
                        handler.method);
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

    private static Object instantiate(Class<?> mixinClass, String mixinFqn) {
        if (Modifier.isAbstract(mixinClass.getModifiers()) || mixinClass.isInterface()) {
            throw new MixinException("mixin class " + mixinFqn
                    + " is abstract/interface but has instance handlers; v1 requires a concrete"
                    + " no-arg constructor to create the handler holder");
        }
        try {
            Constructor<?> constructor = mixinClass.getDeclaredConstructor();
            constructor.setAccessible(true);
            return constructor.newInstance();
        } catch (NoSuchMethodException e) {
            throw new MixinException("mixin class " + mixinFqn
                    + " has no no-arg constructor; v1 requires one to create handler instances", e);
        } catch (ReflectiveOperationException e) {
            throw new MixinException("cannot instantiate mixin class " + mixinFqn + ": " + e, e);
        }
    }

    private static final class ResolvedHandler {
        final InjectSpec inject;
        final ModifyVariableSpec modifyVariable;
        final Method method;
        final String desc;

        ResolvedHandler(InjectSpec inject, Method method) {
            this.inject = inject;
            this.modifyVariable = null;
            this.method = method;
            this.desc = inject.handlerDesc();
        }

        ResolvedHandler(ModifyVariableSpec modifyVariable, Method method) {
            this.inject = null;
            this.modifyVariable = modifyVariable;
            this.method = method;
            this.desc = modifyVariable.handlerDesc();
        }
    }
}
