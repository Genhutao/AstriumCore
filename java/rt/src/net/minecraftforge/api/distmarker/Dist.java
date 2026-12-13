package net.minecraftforge.api.distmarker;

/**
 * 物理端（Forge 侧最小实现；服务端侧 {@code @OnlyIn} 判定用）。
 */
public enum Dist {
    CLIENT,
    DEDICATED_SERVER
}
