package net.minecraftforge.fml;

import net.minecraftforge.fml.config.IConfigSpec;
import net.minecraftforge.fml.config.ModConfig;

/**
 * mod 加载上下文（Forge 侧最小实现）。
 *
 * <p>构造期最常见的用法 {@code ModLoadingContext.get().getActiveContainer().getModId()} 可用；
 * <b>配置注册未实现</b>：{@link #registerConfig} 明确抛
 * {@link UnsupportedOperationException}（缺 ForgeConfigSpec/toml 配置加载），不静默接受。</p>
 */
public final class ModLoadingContext {

    private static final ModLoadingContext INSTANCE = new ModLoadingContext();

    private ModLoadingContext() {
    }

    public static ModLoadingContext get() {
        return INSTANCE;
    }

    public ModContainer getActiveContainer() {
        return com.mcchajian.rt.mod.forge.ForgeRuntime.currentForgeContainer();
    }

    public ModContainer getContainer() {
        return getActiveContainer();
    }

    public void registerConfig(final ModConfig.Type type, final IConfigSpec spec) {
        throw new UnsupportedOperationException("未实现 Forge 配置系统"
                + "（ModLoadingContext.registerConfig/ForgeConfigSpec/IConfigSpec）：本实现只覆盖启动生命周期"
                + " 与事件总线，配置加载未覆盖，请改用不依赖配置的初始化路径");
    }

    public void registerConfig(final ModConfig.Type type, final IConfigSpec spec, final String fileName) {
        throw new UnsupportedOperationException("未实现 Forge 配置系统"
                + "（ModLoadingContext.registerConfig/ForgeConfigSpec/IConfigSpec）：本实现只覆盖启动生命周期"
                + " 与事件总线，配置加载未覆盖，请改用不依赖配置的初始化路径");
    }
}
