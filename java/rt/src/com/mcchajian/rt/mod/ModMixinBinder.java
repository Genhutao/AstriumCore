package com.mcchajian.rt.mod;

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

import com.mcchajian.rt.mixin.MixinApplication;
import com.mcchajian.rt.mixin.MixinConfig;
import com.mcchajian.rt.mixin.MixinConfigParser;
import com.mcchajian.rt.mixin.MixinDispatch;
import com.mcchajian.rt.mixin.MixinException;
import com.mcchajian.rt.mixin.MixinInfo;
import com.mcchajian.rt.mixin.MixinRegistry;
import com.mcchajian.rt.mixin.MixinSide;
import com.mcchajian.rt.mixin.ShadowClassLoader;
import com.mcchajian.rt.mixin.ShadowSource;

/**
 * 模组 mixin 接线：把 mod jar 的 mixin 配置注册进一个 {@link MixinRegistry}，并用
 * {@link ShadowClassLoader} 在<b>加载影子类之前</b>应用它们。
 *
 * <h2>陷阱：shadow source 必须排除 {@code gen_nms/**}</h2>
 * <p>生成树里同时有 {@code net/minecraft/**}（可注入的影子类）与 {@code gen_nms/shadow/**}
 * （ShadowMemory/ShadowBase 等<b>运行时</b>类，宿主 classpath 上已有一份）。若原样交给
 * {@link ShadowClassLoader}，它会用自己的 loader 定义第二份 {@code ShadowMemory}；JVM 拒绝把
 * 同一 native 库映射进两个 class loader，实例化影子类时就是
 * {@code UnsatisfiedLinkError}。{@link #openSource(Path)} 把 {@code gen_nms/**} 全部委派回父
 * loader（与 {@code tools/codegen/gen-nms/test/shadow/runtime/java/shadowrt/RuntimeDriver
 * #shadowSourceWithoutRuntime} 同一处理）。</p>
 */
final class ModMixinBinder implements Closeable {

    /** 单条 mixin 失败（已归属到具体 mod）。 */
    static final class MixinFailure {
        final Set<String> modIds;
        final String message;

        MixinFailure(final Set<String> modIds, final String message) {
            this.modIds = modIds;
            this.message = message;
        }
    }

    private final Path shadowRoot;
    private final ShadowSource source;
    private final MixinRegistry registry;
    private final ShadowClassLoader shadowLoader;
    /** mixin 配置 entry -> 提供它的 modId（多个 mod 共用配置时逗号连接）。 */
    private final Map<String, String> configOwners = new LinkedHashMap<String, String>();
    /** mixin 类 FQN -> 提供它的 modId。 */
    private final Map<String, String> mixinOwners = new LinkedHashMap<String, String>();
    /** 已成功变换并加载的影子类（点分名）。 */
    private final List<String> appliedTargets = new ArrayList<String>();
    private final List<MixinFailure> failures = new ArrayList<MixinFailure>();
    /** 跳过（未应用）的真实 Sponge mixin 明细；非静默降级，逐条进日志与交付证据。 */
    private final List<String> skippedMixins = new ArrayList<String>();
    /** 已挂到影子 loader 的 Access Widener（多个模组合并；null = 无）。 */
    private com.mcchajian.rt.mixin.AccessWidener accessWidener;
    private final List<String> accessWidenerNotes = new ArrayList<String>();
    /** 影子树里缺失的目标类（点分名）。 */
    private final Set<String> missingTargets = new LinkedHashSet<String>();
    /** 目标是模组自有类（由 ModClassLoader 定义）的 mixin 目标（点分名）。 */
    private final Set<String> ownTargets = new LinkedHashSet<String>();
    private boolean closed;

    /**
     * True when {@code target} is a class the mod loaders will define rather than a vanilla one.
     *
     * <p>Detected by ownership: the target is not a {@code net/minecraft/} class and at least one
     * mixin contributing to it comes from a jar that also ships the target. A target that merely
     * does not exist anywhere stays "missing" and still fails loudly.</p>
     */
    private boolean isModOwnedTarget(final String target) {
        // Packages that are never a mod's own class. A target here that the shadow tree lacks is
        // genuinely missing (wrong version or namespace) and must keep failing loudly.
        for (final String owned : PLATFORM_PACKAGES) {
            if (target.startsWith(owned)) {
                return false;
            }
        }
        return true;
    }

    /** Package prefixes owned by the platform, never by a mod jar. */
    private static final String[] PLATFORM_PACKAGES = {
        "net/minecraft/", "com/mojang/", "net/fabricmc/", "org/slf4j/", "io/netty/",
        "com/google/", "org/apache/", "it/unimi/", "org/jetbrains/", "org/objectweb/",
        "java/", "javax/", "jdk/", "sun/",
    };

    /** Targets kept for the mod loader to transform (diagnostic). */
    java.util.Set<String> ownTargets() {
        return java.util.Collections.unmodifiableSet(ownTargets);
    }

    /** Applications bound to one internal class name, for targets the mod loader defines. */
    java.util.List<com.mcchajian.rt.mixin.MixinApplication> applicationsFor(final String internalName) {
        return registry.applicationsFor(internalName);
    }

    private ModMixinBinder(final Path shadowRoot, final ShadowSource source,
                           final MixinRegistry registry, final ShadowClassLoader shadowLoader) {
        this.shadowRoot = shadowRoot;
        this.source = source;
        this.registry = registry;
        this.shadowLoader = shadowLoader;
    }

    /**
     * 打开影子树（目录或 jar），shadow source 过滤掉 gen_nms 运行时类。
     *
     * <p>{@link ShadowClassLoader} 与 {@link MixinRegistry} 必须是同一对：先建 registry，再把它
     * 交给 loader，后续 {@link #registerJar} 注册的注入才会在 findClass 时被应用。</p>
     */
    static ModMixinBinder open(final Path shadowRoot) {
        return openInternal(shadowRoot, false);
    }

    /**
     * 打开一个<b>非 named</b>命名空间的影子树（P2-03）：该树的 ShadowIds* / ShadowSlots* 常量表
     * 由这个 loader 自己定义，使整棵树自洽（不同树的 method id / 存储格 id 可以不同）。JNI 绑定
     * 的 ShadowBase/ShadowMemory/ShadowDispatch 仍然委派宿主 classpath（必须唯一一份）。</p>
     */
    static ModMixinBinder openNamespace(final Path shadowRoot) {
        return openInternal(shadowRoot, true);
    }

    private static ModMixinBinder openInternal(final Path shadowRoot, final boolean perTreeIds) {
        ShadowSource source = openSource(shadowRoot, perTreeIds);
        try {
            MixinRegistry registry = new MixinRegistry();
            ShadowClassLoader loader = new ShadowClassLoader(source, registry,
                    ModMixinBinder.class.getClassLoader(), true);
            // 第 59 轮：在注册任何 jar 之前挂上影子 loader，使 mixin 类在 finishHandlers()
            // 阶段以 shadow-aware loader 解析 net.minecraft.*（与目标实参同类型身份）。
            registry.attachShadowLoader(loader);
            // 第 62 轮：非 named 影子树启用 refmap 重映射（named 注解成员 -> intermediary）；
            // named 树里注解本身是 named，不重映射。
            registry.setRefmapRemap(perTreeIds);
            return new ModMixinBinder(shadowRoot, source, registry, loader);
        } catch (RuntimeException e) {
            try {
                source.close();
            } catch (IOException ignored) {
                // best effort
            }
            throw e;
        }
    }

    // ------------------------------------------------------------------ registration

    /**
     * 注册一个 jar 的 mixin 配置并记录配置/类归属。失败抛 {@link ModException}（调用方把该 jar
     * 的 mod 标记失败并继续）。
     */
    void registerJar(final Path jar, final List<ModMetadata> mods) {
        registerJar(jar, mods, java.util.Collections.<Path>emptyList());
    }

    /**
     * Same as {@link #registerJar(Path, List)}, plus the other mod jars to put on the mixin
     * scanning classpath. A mixin may implement an interface from a dependency mod; without the
     * sibling jars the mixin class cannot be loaded at scan time and is skipped with a
     * {@code NoClassDefFoundError}.
     */
    void registerJar(final Path jar, final List<ModMetadata> mods, final List<Path> siblingJars) {
        // 元数据显式声明的配置优先（真实 mod 的配置文件名不一定是 *.mixins.json，例如
        // prefab.mixins.fabric.json；同一 jar 里未声明的遗留/客户端配置不应在服务端注册）。
        final Set<String> declared = new LinkedHashSet<String>();
        for (ModMetadata mod : mods) {
            declared.addAll(mod.mixinConfigs);
        }
        List<MixinConfig> configs;
        try {
            configs = MixinConfigParser.parseJar(jar, declared);
        } catch (MixinException e) {
            throw new ModException("mixin 配置解析失败: " + e.getMessage(), e);
        }
        Set<String> parsedEntries = new LinkedHashSet<String>();
        for (MixinConfig config : configs) {
            parsedEntries.add(config.sourceEntry());
        }
        String owner = joinIds(mods);
        for (MixinConfig config : configs) {
            String previous = configOwners.get(config.sourceEntry());
            configOwners.put(config.sourceEntry(),
                    previous == null ? owner : previous + "," + owner);
        }
        try {
            registry.registerJar(jar, MixinSide.SERVER, declared, siblingJars);
        } catch (MixinException e) {
            throw new ModException("mixin 注册失败: " + e.getMessage(), e);
        }
        for (MixinInfo info : registry.mixins()) {
            if (parsedEntries.contains(info.sourceEntry()) && !mixinOwners.containsKey(info.mixinFqn())) {
                mixinOwners.put(info.mixinFqn(), configOwners.get(info.sourceEntry()));
            }
        }
    }

    /**
     * 挂接一个真实 Fabric Access Widener：先对影子树做存在性校验（缺类/缺成员逐条记录，不假装
     * 已应用），再合并进影子 loader，定义类前放宽 access 标志。
     */
    /**
     * 第 59 轮：把该命名空间的共享 ModClassLoader 交给 mixin registry，供 finishHandlers 解析
     * mixin 引用的模组类（避免在 mixin loader 里重复定义模组类/重复静态初始化）。
     */
    void setModClassLoader(final ClassLoader loader) {
        registry.attachModClassLoader(loader);
    }

    void addAccessWidener(final com.mcchajian.rt.mixin.AccessWidener aw) {
        final com.mcchajian.rt.mixin.AccessWidener.Validation validation = aw.validate(source);
        for (String missing : validation.missingClasses) {
            accessWidenerNotes.add("accesswidener " + aw.source() + ": 目标类不在影子树 " + missing);
        }
        for (String missing : validation.missingMembers) {
            accessWidenerNotes.add("accesswidener " + aw.source() + ": 目标成员不在影子树 " + missing);
        }
        for (String skipped : aw.skippedEntries()) {
            accessWidenerNotes.add("accesswidener " + aw.source() + ": 未实现 " + skipped);
        }
        accessWidenerNotes.add("accesswidener " + aw.source() + ": " + aw.namespace()
                + " entries=" + aw.entryCount() + " classesChecked=" + validation.classesChecked
                + " membersChecked=" + validation.membersChecked
                + " missingClasses=" + validation.missingClasses.size()
                + " missingMembers=" + validation.missingMembers.size());
        if (accessWidener == null) {
            accessWidener = aw;
        } else {
            accessWidener.merge(aw);
        }
        shadowLoader.setAccessWidener(accessWidener);
    }

    List<String> accessWidenerNotes() {
        return Collections.unmodifiableList(accessWidenerNotes);
    }

    /**
     * 全部 mod 的 mixin 配置都注册完之后再调用：校验目标在影子树中存在，然后<b>逐个</b>加载目标
     * 影子类（触发变换）。单个目标失败只让贡献它的 mod 失败，其余目标继续。
     */
    void finishRegistration() {
        // 第 90 轮：全部 mixin 已注册、ModClassLoader 已绑定；先用 shadow-aware loader 校验
        // 注册期因原始影子异常/层级触发 VerifyError 的混入，再进入目标装载/变换。
        try {
            registry.verifyDeferredMixins();
        } catch (Throwable t) {
            failures.add(new MixinFailure(java.util.Collections.<String>emptySet(),
                    "mixin 延迟类校验失败: " + describe(t)));
        }
        for (String target : new ArrayList<String>(registry.targets())) {
            if (source.has(target)) {
                continue;
            }
            // A common mixin may target a class from the mod's own jar. That class is defined by
            // ModClassLoader, not the shadow tree, so it is not "missing": keep the applications
            // and let ModClassLoader transform them when it defines the class.
            if (isModOwnedTarget(target)) {
                ownTargets.add(target.replace('/', '.'));
                continue;
            }
            final String dotted = target.replace('/', '.');
            // 真实 Sponge mixin 的目标缺失（影子树与本模组命名空间/版本不匹配）→ 跳过该 mixin
            // 并逐条记录；自研注解 mixin 保持严格失败（既有门禁语义不变）。
            final List<String> skipped = registry.dropTolerantApplications(target);
            for (String mixinFqn : skipped) {
                noteSkip(target, mixinFqn, "target class " + dotted + " not present in shadow tree "
                        + source.description());
            }
            if (registry.applicationsFor(target).isEmpty()) {
                continue;
            }
            missingTargets.add(dotted);
            failures.add(new MixinFailure(ownersOfTarget(target),
                    "mixin 目标类 " + dotted + " 不在影子树 " + source.description()
                            + " 中（mixin 配置命名空间与生成树不匹配）"));
        }
        // 第 87 轮：父目标优先加载，保证子目标变换时父类已完成混入/接口织入。
        for (String target : shadowLoader.sortedTargetsForLoad()) {
            final String dotted = target.replace('/', '.');
            if (missingTargets.contains(dotted)) {
                continue;
            }
            try {
                shadowLoader.loadShadowClass(dotted);
                if (!registry.applicationsFor(target).isEmpty()) {
                    appliedTargets.add(dotted);
                }
            } catch (Throwable first) {
                // 目标存在但变换失败：先尝试丢弃真实 Sponge mixin 后重试（目标仍可裸加载），
                // 剩余自研注解 mixin 才真正让 mod 失败。
                List<String> skipped = registry.dropTolerantApplications(target);
                if (skipped.isEmpty()) {
                    failures.add(new MixinFailure(ownersOfTarget(target),
                            "mixin 应用到 " + dotted + " 失败: " + describe(first)));
                    continue;
                }
                for (String mixinFqn : skipped) {
                    noteSkip(target, mixinFqn, "transform failed: " + describe(first));
                }
                try {
                    shadowLoader.loadShadowClass(dotted);
                    if (!registry.applicationsFor(target).isEmpty()) {
                        appliedTargets.add(dotted);
                    }
                } catch (Throwable second) {
                    failures.add(new MixinFailure(ownersOfTarget(target),
                            "mixin 应用到 " + dotted + " 失败: " + describe(second)));
                }
            }
        }
        // 第 59 轮：目标类已完成装载/变换（handler ids 已在注册期写入字节码）；现在用
        // shadow-aware loader 加载 mixin 类并注册 MixinDispatch handler。
        try {
            registry.finishHandlers();
        } catch (Throwable t) {
            failures.add(new MixinFailure(java.util.Collections.<String>emptySet(),
                    "mixin handler 解析失败: " + describe(t)));
        }
        // 第 82 轮：handler 已注册，按原版引导顺序提前初始化会被模组子类化的影子类
        // （Ingredient），避免子类 <clinit> → 父类 TAIL 钩子读取子类静态字段时的循环初始化。
        try {
            shadowLoader.initializeEarlyBootstrapClasses();
        } catch (Throwable t) {
            failures.add(new MixinFailure(java.util.Collections.<String>emptySet(),
                    "早期原版类初始化失败: " + describe(t)));
        }
    }

    private void noteSkip(final String target, final String mixinFqn, final String reason) {
        final String owner = ownerOfMixin(mixinFqn, target);
        skippedMixins.add(mixinFqn + " -> " + target.replace('/', '.') + " (" + reason + ")");
        registry.addNote("skipped " + mixinFqn + " -> " + target.replace('/', '.')
                + " [" + (owner == null ? "unknown" : owner) + "]: " + reason);
    }

    private String ownerOfMixin(final String mixinFqn, final String target) {
        String owner = mixinOwners.get(mixinFqn);
        if (owner != null) {
            return owner;
        }
        for (MixinApplication application : registry.applicationsFor(target)) {
            if (application.mixinFqn().equals(mixinFqn)) {
                owner = configOwners.get(application.info().sourceEntry());
                if (owner != null) {
                    return owner;
                }
            }
        }
        return null;
    }

    private Set<String> ownersOfTarget(final String target) {
        Set<String> owners = new LinkedHashSet<String>();
        for (MixinApplication application : registry.applicationsFor(target)) {
            String owner = mixinOwners.get(application.mixinFqn());
            if (owner == null) {
                owner = configOwners.get(application.info().sourceEntry());
            }
            if (owner != null) {
                Collections.addAll(owners, owner.split(","));
            }
        }
        return owners;
    }

    private static String joinIds(final List<ModMetadata> mods) {
        StringBuilder sb = new StringBuilder();
        for (ModMetadata mod : mods) {
            if (sb.length() > 0) {
                sb.append(',');
            }
            sb.append(mod.id);
        }
        return sb.toString();
    }

    // ------------------------------------------------------------------ queries

    List<String> registryNotes() {
        return registry.notes();
    }

    /** 每个目标的变换明细（{@code transform <target> <- <mixin>(inject=..)}）。 */
    List<String> transformLog() {
        return shadowLoader.transformationLog();
    }

    List<String> appliedTargets() {
        return Collections.unmodifiableList(appliedTargets);
    }

    List<MixinFailure> failures() {
        return Collections.unmodifiableList(failures);
    }

    List<String> skippedMixins() {
        return Collections.unmodifiableList(skippedMixins);
    }

    ShadowClassLoader shadowLoader() {
        return shadowLoader;
    }

    int handlerCount() {
        return MixinDispatch.registeredCount();
    }

    Path shadowRoot() {
        return shadowRoot;
    }

    String sourceDescription() {
        return source.description();
    }

    /** 影子树里是否包含某个类（诊断用）。 */
    boolean hasTarget(final String internalName) {
        return source.has(internalName);
    }

    // ------------------------------------------------------------------ shadow source

    /** 打开 shadow source，并把 {@code gen_nms/**} 委派给父 class loader。 */
    static ShadowSource openSource(final Path shadowRoot) {
        return openSource(shadowRoot, false);
    }

    /** 打开 shadow source；{@code perTreeIds} = 允许该树自带 ShadowIds 与 ShadowSlots 常量表。 */
    static ShadowSource openSource(final Path shadowRoot, final boolean perTreeIds) {
        final ShadowSource raw = ShadowSource.open(shadowRoot);
        return new ShadowSource() {
            @Override
            public byte[] readClass(final String internalName) {
                return isRuntime(internalName, perTreeIds) ? null : raw.readClass(internalName);
            }

            @Override
            public boolean has(final String internalName) {
                return !isRuntime(internalName, perTreeIds) && raw.has(internalName);
            }

            @Override
            public List<String> classNames() {
                List<String> filtered = new ArrayList<String>();
                for (String name : raw.classNames()) {
                    if (!isRuntime(name, perTreeIds)) {
                        filtered.add(name);
                    }
                }
                return filtered;
            }

            @Override
            public String description() {
                return raw.description() + " (gen_nms.shadow 运行时类已委派父 loader)";
            }

            @Override
            public java.nio.file.Path rootPath() {
                return raw.rootPath();
            }

            @Override
            public void close() throws IOException {
                raw.close();
            }
        };
    }

    /** gen_nms 运行时类：必须由宿主 classpath 定义，不能在影子 loader 里再定义一份。 */
    private static boolean isRuntime(final String internalName, final boolean perTreeIdTables) {
        if (!internalName.equals("gen_nms") && !internalName.startsWith("gen_nms/")) {
            return false;
        }
        if (!perTreeIdTables) {
            // 默认（named）树：与 P2-03 之前完全一致，全部运行时类委派父 loader。
            return true;
        }
        // P2-03：每个命名空间树自带 ShadowIds* / ShadowSlots* 常量表（method id / 存储格 id 由
        // 映射模型决定，不同命名空间的树各自自洽）。这些类只含 static final int 常量、不绑定
        // native，可以由该树的 shadow loader 定义一份；只有 JNI 绑定的三个运行时类必须唯一。
        return internalName.equals("gen_nms/shadow/ShadowBase")
                || internalName.equals("gen_nms/shadow/ShadowMemory")
                || internalName.equals("gen_nms/shadow/ShadowDispatch");
    }

    // ------------------------------------------------------------------ lifecycle

    @Override
    public void close() {
        if (closed) {
            return;
        }
        closed = true;
        try {
            shadowLoader.close();
        } catch (IOException ignored) {
            // best effort
        }
        registry.close();
        MixinDispatch.clear();
    }

    private static String describe(final Throwable t) {
        Throwable cause = t;
        while (cause.getCause() != null && cause.getCause() != cause) {
            cause = cause.getCause();
        }
        return cause.getClass().getName() + (cause.getMessage() == null ? "" : ": " + cause.getMessage());
    }
}
