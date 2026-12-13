package com.mcchajian.rt.capability;

/**
 * {@code shadow-layer}：生成的影子类树（{@code gen_nms.shadow.*}，约 400 类）。
 *
 * <p>运行时约束：</p>
 * <ul>
 *   <li>影子类树<b>是否进 classpath</b> 由 C++ 宿主在 JVM 创建前判定（{@code MCCHAJIAN_SHADOW_CLASSES}
 *       显式指定，或请求模组能力时自动加入）——未请求时不进 classpath。</li>
 *   <li>{@code ShadowMemory} 的 7 个 native 与 {@code ShadowDispatch} 的 16 个 native 也只在
 *       影子树可见时由宿主 RegisterNatives 绑定。</li>
 *   <li>本能力激活时只做一次<b>不初始化</b>的类可达性检查（{@code Class.forName(..., false, ...)}），
 *       不触发 {@code <clinit>}，真正的初始化留给模组加载器在首次使用时完成。</li>
 * </ul>
 *
 * <p>被 {@code fabric-mods} 依赖：模组 mixin 变换必须先把影子类变换好，故影子层先激活。</p>
 */
public final class ShadowLayerCapability implements Capability {

    /** 能力标识。 */
    public static final String ID = "shadow-layer";
    /** 显式请求影子树的环境变量（目录或 jar）。 */
    public static final String ENV_SHADOW_CLASSES = "MCCHAJIAN_SHADOW_CLASSES";

    /** 影子内存运行时类（宿主 classpath 上必须唯一一份）。 */
    private static final String SHADOW_MEMORY = "gen_nms.shadow.ShadowMemory";
    /** 宿主声明"natives 已由宿主绑定"的系统属性（见 native/src/host/jvm_host.cpp）。 */
    private static final String PROP_NATIVE_BOUND = "mcchajian.shadow.native.bound";

    private volatile boolean active;

    @Override
    public String id() {
        return ID;
    }

    @Override
    public boolean isRequested() {
        final String env = System.getenv(ENV_SHADOW_CLASSES);
        return env != null && !env.trim().isEmpty();
    }

    @Override
    public void activate() {
        // 只解析不初始化：证明影子树已在宿主 classpath 上，且不触发静态初始化/任何扫描。
        try {
            Class.forName(SHADOW_MEMORY, false, ShadowLayerCapability.class.getClassLoader());
        } catch (final ClassNotFoundException e) {
            throw new IllegalStateException(
                    "影子类树不在 classpath 上（" + SHADOW_MEMORY + " 不可达）", e);
        }
        active = true;
    }

    @Override
    public void deactivate() {
        active = false;
    }

    @Override
    public String status() {
        if (!active) {
            return "inactive";
        }
        final String bound = System.getProperty(PROP_NATIVE_BOUND, "false");
        return "true".equalsIgnoreCase(bound.trim())
                ? "active(classpath-visible,natives-bound)"
                : "active(classpath-visible,natives-unbound)";
    }
}
