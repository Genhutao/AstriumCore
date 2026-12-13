package com.mcchajian.rt.mod;

/**
 * 一个命名空间的 <b>Fabric API 最小面类加载器</b>（P2-02）。
 *
 * <p>真实 Fabric 模组 jar 里不带 Fabric API 的 class（它们由 Fabric Loader + Fabric API 的
 * 模块 jar 提供）。本运行时没有那些 jar，所以这里在<b>第一次引用</b>某个
 * {@code net.fabricmc.fabric.api.*} / 入口点接口时，用 {@link FabricApiSurface} 按真实签名合成
 * 一个类（ASM，见 {@code FabricApiSurface}）。</p>
 *
 * <p><b>为什么每个命名空间一个加载器</b>：合成出来的 API 类的方法描述符引用 Minecraft 类型
 * （intermediary 的 {@code class_NNN} 或 named 名），这些类型只能由该命名空间的影子 loader
 * 解析。因此父链是：{@code ModClassLoader -> FabricApiClassLoader -> ShadowClassLoader -> app}。
 * 同一命名空间的多个模组共享同一个 FabricApiClassLoader（事件单例是进程内共享的，与真实
 * Fabric 一致）；不同命名空间各自一份（各自影子树里的类型互不兼容）。</p>
 *
 * <p><b>懒加载</b>：本对象构造是廉价的；只有 {@code findClass} 真的被调用才生成字节并 define，
 * 默认启动（无模组）不会创建本对象。</p>
 */
final class FabricApiClassLoader extends ClassLoader {

    static {
        ClassLoader.registerAsParallelCapable();
    }

    /** 命名空间标签（诊断/日志用）。 */
    private final String label;
    /** 已合成的类数（诊断/证据用）。 */
    private final java.util.concurrent.atomic.AtomicInteger defined =
            new java.util.concurrent.atomic.AtomicInteger();

    FabricApiClassLoader(final ClassLoader parent, final String label) {
        super(parent);
        this.label = label;
    }

    String label() {
        return label;
    }

    /** 本加载器已定义（= 生成）的 API 类数（懒加载证据：未引用就是 0）。 */
    int definedCount() {
        return defined.get();
    }

    @Override
    protected Class<?> findClass(final String name) throws ClassNotFoundException {
        final byte[] bytes = FabricApiSurface.classBytes(name);
        if (bytes != null) {
            definePackageIfNeeded(name);
            final Class<?> definedClass = defineClass(name, bytes, 0, bytes.length);
            defined.incrementAndGet();
            return definedClass;
        }
        // C-4：事件 handler 的参数类型（class_3244 / class_3218 / class_7471 / …）不在影子树里。
        // 真实模组用 lambda/Proxy 注册监听器时 JVM 必须解析这些参数类型，缺类即
        // NoClassDefFoundError。影子树仍是主来源（父 loader 先查）；只有确实缺失的
        // `net.minecraft.*` 才按需合成最小桩（见 NmsStubs，语义边界在那里写清）。
        final byte[] stub = NmsStubs.stubFor(name);
        if (stub == null) {
            throw new ClassNotFoundException(name);
        }
        definePackageIfNeeded(name);
        final Class<?> definedClass = defineClass(name, stub, 0, stub.length);
        NmsStubs.record(name);
        defined.incrementAndGet();
        return definedClass;
    }

    private void definePackageIfNeeded(final String name) {
        final int dot = name.lastIndexOf('.');
        if (dot < 0) {
            return;
        }
        final String pkg = name.substring(0, dot);
        if (getDefinedPackage(pkg) != null) {
            return;
        }
        try {
            definePackage(pkg, null, null, null, null, null, null, null);
        } catch (IllegalArgumentException ignored) {
            // 并发定义或包名保留（java.*）：defineClass 不需要预定义包也能正常工作。
        }
    }

    @Override
    public String toString() {
        return "FabricApiClassLoader[" + label + "]";
    }
}
