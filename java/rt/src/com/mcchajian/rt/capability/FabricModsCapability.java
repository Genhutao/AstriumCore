package com.mcchajian.rt.capability;

import com.mcchajian.rt.mod.ModLoader;

/**
 * {@code fabric-mods}：Fabric / Forge / NeoForge 模组加载器（含 mixin 变换）。
 *
 * <p>请求条件与 {@link ModLoader} 自身的判定保持一致：宿主设置的
 * {@code MCCHAJIAN_MODS_DIR} 环境变量，或 {@code -Dmcchajian.mods.dir} 系统属性。两者都没有时
 * 本能力不激活，{@link ModLoader} 连类都不会被加载（默认运行零输出）。</p>
 *
 * <p>依赖 {@code shadow-layer}：mixin 变换目标来自影子类树，必须先把影子层激活。</p>
 */
public final class FabricModsCapability implements Capability {

    /** 能力标识。 */
    public static final String ID = "fabric-mods";
    /** 模组目录环境变量（与 {@link ModLoader#ENV_MODS_DIR} 相同）。 */
    public static final String ENV_MODS_DIR = "MCCHAJIAN_MODS_DIR";
    /** 模组目录系统属性（与 {@link ModLoader#PROP_MODS_DIR} 相同）。 */
    public static final String PROP_MODS_DIR = "mcchajian.mods.dir";

    private volatile boolean active;
    private volatile int mods;

    @Override
    public String id() {
        return ID;
    }

    @Override
    public boolean isRequested() {
        return nonEmpty(System.getenv(ENV_MODS_DIR)) || nonEmpty(System.getProperty(PROP_MODS_DIR));
    }

    @Override
    public void activate() {
        try {
            mods = ModLoader.start();
        } catch (final Throwable t) {
            // 交给注册表统一记 [cap] ERROR 并继续；不阻断宿主。
            throw new IllegalStateException("模组加载器异常: " + t, t);
        }
        active = true;
    }

    @Override
    public void deactivate() {
        try {
            ModLoader.shutdownAll();
        } catch (final Throwable t) {
            throw new IllegalStateException("模组卸载异常: " + t, t);
        }
        active = false;
        mods = 0;
    }

    @Override
    public String status() {
        return active ? ("active(mods=" + mods + ")") : "inactive";
    }

    private static boolean nonEmpty(final String value) {
        return value != null && !value.trim().isEmpty();
    }
}
