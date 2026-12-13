package net.minecraftforge.fml.config;

/**
 * Forge 配置类型（仅为 {@code ModLoadingContext#registerConfig} 签名存在；配置加载未实现）。
 */
public final class ModConfig {

    public enum Type {
        COMMON,
        CLIENT,
        SERVER,
        STARTUP
    }

    private ModConfig() {
    }
}
