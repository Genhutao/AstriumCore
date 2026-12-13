package io.papermc.paper.registry.data;

public interface BannerPatternRegistryEntry {
    net.kyori.adventure.key.Key assetId();
    java.lang.String translationKey();
    public interface Builder extends io.papermc.paper.registry.data.BannerPatternRegistryEntry, io.papermc.paper.registry.RegistryBuilder<org.bukkit.block.banner.PatternType> {
        io.papermc.paper.registry.data.BannerPatternRegistryEntry.Builder assetId(net.kyori.adventure.key.Key p0);
        io.papermc.paper.registry.data.BannerPatternRegistryEntry.Builder translationKey(java.lang.String p0);
    }
}
