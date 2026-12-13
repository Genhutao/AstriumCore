package io.papermc.paper.registry.data;

public interface PaintingVariantRegistryEntry {
    int width();
    int height();
    net.kyori.adventure.text.Component title();
    net.kyori.adventure.text.Component author();
    net.kyori.adventure.key.Key assetId();
    public interface Builder extends io.papermc.paper.registry.data.PaintingVariantRegistryEntry, io.papermc.paper.registry.RegistryBuilder<org.bukkit.Art> {
        io.papermc.paper.registry.data.PaintingVariantRegistryEntry.Builder width(int p0);
        io.papermc.paper.registry.data.PaintingVariantRegistryEntry.Builder height(int p0);
        io.papermc.paper.registry.data.PaintingVariantRegistryEntry.Builder title(net.kyori.adventure.text.Component p0);
        io.papermc.paper.registry.data.PaintingVariantRegistryEntry.Builder author(net.kyori.adventure.text.Component p0);
        io.papermc.paper.registry.data.PaintingVariantRegistryEntry.Builder assetId(net.kyori.adventure.key.Key p0);
    }
}
