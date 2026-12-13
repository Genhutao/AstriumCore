package com.mcchajian.rt.mod;

/**
 * 模组加载器种类（由元数据来源判定）。
 */
enum ModLoaderType {

    /** Fabric：根目录 {@code fabric.mod.json}。 */
    FABRIC("fabric"),

    /** Forge：{@code META-INF/mods.toml}。 */
    FORGE("forge"),

    /** NeoForge：{@code META-INF/neoforge.mods.toml}。 */
    NEOFORGE("neoforge");

    private final String displayName;

    ModLoaderType(final String displayName) {
        this.displayName = displayName;
    }

    String displayName() {
        return displayName;
    }
}
