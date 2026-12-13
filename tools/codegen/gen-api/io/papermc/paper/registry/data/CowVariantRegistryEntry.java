package io.papermc.paper.registry.data;

public interface CowVariantRegistryEntry {
    io.papermc.paper.registry.data.client.ClientTextureAsset clientTextureAsset();
    io.papermc.paper.registry.data.CowVariantRegistryEntry.Model model();
    public interface Builder extends io.papermc.paper.registry.data.CowVariantRegistryEntry, io.papermc.paper.registry.RegistryBuilder<org.bukkit.entity.Cow.Variant> {
        io.papermc.paper.registry.data.CowVariantRegistryEntry.Builder clientTextureAsset(io.papermc.paper.registry.data.client.ClientTextureAsset p0);
        io.papermc.paper.registry.data.CowVariantRegistryEntry.Builder model(io.papermc.paper.registry.data.CowVariantRegistryEntry.Model p0);
    }
    enum Model {
        NORMAL, COLD, WARM;
    }
}
