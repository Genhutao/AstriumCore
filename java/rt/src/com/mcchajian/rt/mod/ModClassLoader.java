package com.mcchajian.rt.mod;

import java.net.URL;
import java.net.URLClassLoader;

/**
 * 单个模组 jar 的 {@link URLClassLoader}。
 *
 * <p>父加载器指向<b>唯一的</b> {@code ShadowClassLoader}（若已创建），因此：</p>
 * <ul>
 *   <li>模组类（{@code com.example.MyMod}）由本 loader 从 jar 定义，彼此隔离；</li>
 *   <li>模组引用的影子类 {@code net.minecraft.*} 由父 loader 定义并被 mixin 变换过 —— 全进程
 *       只有一份影子类，不会出现两份类型身份；</li>
 *   <li>影子树的运行时类 {@code gen_nms.shadow.*} 继续委托给宿主 classpath（影子 loader 已把
 *       它们排除在 shadow source 之外），<b>不会</b>产生第二份 {@code ShadowMemory}
 *       （那会导致 {@code UnsatisfiedLinkError}，见 RuntimeDriver#shadowSourceWithoutRuntime）。</li>
 * </ul>
 *
 * <p>找不到 {@code net.fabricmc.api.ModInitializer} 等入口点接口时（真实模组不打包它们），
 * {@link #findClass} 用 {@link FabricApiStubs} 合成最小接口，否则 JVM 解析 {@code implements}
 * 就直接 {@code NoClassDefFoundError}，模组永远跑不起来。</p>
 */
final class ModClassLoader extends URLClassLoader {

    static {
        ClassLoader.registerAsParallelCapable();
    }

    private final String modId;
    private final ModMixinBinder mixinBinder;

    ModClassLoader(final URL[] urls, final ClassLoader parent, final String modId) {
        this(urls, parent, modId, null);
    }

    ModClassLoader(final URL[] urls, final ClassLoader parent, final String modId,
                   final ModMixinBinder mixinBinder) {
        super(urls, parent);
        this.modId = modId;
        this.mixinBinder = mixinBinder;
    }

    String modId() {
        return modId;
    }

    /**
     * Fabric-ASM 的 {@code EnumSubclasser} 用 {@code EnumSubclasser.class.getResourceAsStream(
     * "<structClass>.class")} 读取 {@code addEnumSubclass} 传入的 struct 类；structClass 是斜杠
     * 内部名（如 {@code com/stevekung/.../TropicalIslandGrassColorModifier}），而
     * {@code Class.getResourceAsStream} 会把它解析成相对 EnumSubclasser 包
     * （{@code xyz/bluspring/fork/mm/}）的资源名。这里在该路径缺失时剥离该前缀回退到模组 jar
     * 里的真实类资源（其它资源不受影响）。
     */
    @Override
    public java.net.URL findResource(final String name) {
        final java.net.URL direct = super.findResource(name);
        if (direct != null || name == null) {
            return direct;
        }
        final String asmPrefix = "xyz/bluspring/fork/mm/";
        if (name.startsWith(asmPrefix)) {
            return super.findResource(name.substring(asmPrefix.length()));
        }
        return null;
    }

    /**
     * 真实 Fabric API 模块 jar（fabric-api-*.jar 的嵌套模块）优先于旧的合成 API 面。
     *
     * <p>父链里的 {@code FabricApiClassLoader} 会按需合成 {@code net.fabricmc.fabric.api.*}
     * 的旧签名桩；若不 child-first，真实模块 jar 里的同名 API 类永远被合成桩遮蔽，真实
     * Fabric API 0.141.7 的模块实现根本不会被采用。这里只对 {@code net.fabricmc.fabric.*}
     * 做 child-first（先查本加载器 URL，再走父链；jar 里没有时仍回退到合成面）。</p>
     */
    @Override
    protected Class<?> loadClass(final String name, final boolean resolve) throws ClassNotFoundException {
        if (name.startsWith("net.fabricmc.fabric.")) {
            synchronized (getClassLoadingLock(name)) {
                Class<?> loaded = findLoadedClass(name);
                if (loaded == null) {
                    try {
                        loaded = findClass(name);
                    } catch (ClassNotFoundException ignored) {
                        // 真实 jar 没有该 API 类 → 回退父链（合成面 / 影子树）
                    }
                }
                if (loaded != null) {
                    if (resolve) {
                        resolveClass(loaded);
                    }
                    return loaded;
                }
            }
        }
        return super.loadClass(name, resolve);
    }

    /**
     * Transforms a class in this jar when a mod mixin targets it.
     *
     * <p>Real Mixin allows a mixin to target a class from the same jar. The binder resolves
     * targets against the shadow tree only, so such a mixin used to be dropped with
     * "target class ... not present in shadow tree" and the mod then failed on the untouched
     * vanilla-behaving body (GlitchCore's PacketHandler.register throws
     * UnsupportedOperationException). This class loader defines those targets, so the
     * transformation belongs here.</p>
     *
     * <p>Returns the bytes unchanged when no mixin targets the class, and also when the
     * transform fails: a broken mixin must not make an otherwise loadable mod class
     * unloadable, and the failure is recorded instead of being silent.</p>
     */
    private byte[] applyOwnMixins(final String internalName, final byte[] bytes) {
        if (mixinBinder == null) {
            return bytes;
        }
        final java.util.List<com.mcchajian.rt.mixin.MixinApplication> applications =
                mixinBinder.applicationsFor(internalName);
        if (applications.isEmpty()) {
            return bytes;
        }
        try {
            // transformOwnTarget also adds interface edges: target and interfaces are both
            // defined by this loader, so the JVM loader constraint that blocks the shadow-tree
            // case does not apply here.
            // Pass this loader, not the parent: the interfaces a mod mixin declares live in the
            // mod's own jar, which only this loader can see.
            final byte[] transformed = com.mcchajian.rt.mixin.MixinTransformer.transformOwnTarget(
                    bytes, applications, this);
            com.mcchajian.rt.mixin.AccessorSupport.recordSkip("mixin own-target " + internalName
                    + ": applied " + applications.size() + " mixin(s)");
            return transformed;
        } catch (final Throwable failure) {
            com.mcchajian.rt.mixin.AccessorSupport.recordSkip("mixin own-target " + internalName
                    + ": transform failed: " + failure);
            return bytes;
        }
    }

    @Override
    protected Class<?> findClass(final String name) throws ClassNotFoundException {
        // 自己读字节（而不是 super.findClass）以便在 defineClass 之前做影子字段访问改写：
        // 真实模组/真实 Fabric API 模块的 getstatic net/minecraft/class_*.field_* 走生成的
        // getField_* 访问器（字段可能 private；BuiltInRegistries/Registries 字段需要惰性真实值）。
        final String path = name.replace('.', '/') + ".class";
        final java.net.URL url = findResource(path);
        if (url != null) {
            try (java.io.InputStream in = url.openStream()) {
                final byte[] bytes = in.readAllBytes();
                // @Accessor/@Invoker：mixin 类自身（AssertionError 桩）改写成真实 getstatic/
                // putstatic/invokestatic；调用方（checkcast/invokeinterface 或 invokestatic
                // MixinAccessor.x()）重定向到目标影子类。未注册/已跳过时原样返回。
                final byte[] accessor = com.mcchajian.rt.mixin.AccessorSupport.rewriteClassBytes(
                        bytes, name.replace('.', '/'));
                // Fabric-ASM replacement / transformation / postTransformation
                // （如枚举扩展的 struct fixer 会改写 TropicalIslandGrassColorModifier/FOTGrassModifier）。
                final byte[] fabricAsm = FabricAsmCompat.applyModHooks(name.replace('.', '/'),
                        accessor, this);
                byte[] rewritten = ShadowFieldAccessRewriter.rewrite(fabricAsm, getParent());
                // A common mixin may target a class in the mod's own jar. Those targets are
                // defined here rather than by the shadow loader, so apply them here.
                rewritten = applyOwnMixins(name.replace('.', '/'), rewritten);
                return defineClass(name, rewritten, 0, rewritten.length);
            } catch (java.io.IOException e) {
                throw new ClassNotFoundException(name, e);
            }
        }
        final byte[] stub = FabricApiStubs.stubFor(name);
        if (stub != null) {
            return defineClass(name, stub, 0, stub.length);
        }
        // Fabric-ASM 的 EnumSubclasser$StructClassVisitor.<clinit> 需要
        // org.spongepowered.asm.mixin.Mixin 可解析（Type.getDescriptor(Mixin.class)）；本运行时
        // 没有 Sponge Mixin，这里回退到 SpongeApiSupport 生成的注解类型身份（不参与任何 mixin）。
        final byte[] sponge = com.mcchajian.rt.mixin.SpongeApiSupport.bytesFor(
                name.replace('.', '/'));
        if (sponge != null) {
            return defineClass(name, sponge, 0, sponge.length);
        }
        throw new ClassNotFoundException(name);
    }
}
