package io.papermc.paper.registry.data;

public interface ChickenVariantRegistryEntry {
    io.papermc.paper.registry.data.client.ClientTextureAsset clientTextureAsset();
    io.papermc.paper.registry.data.ChickenVariantRegistryEntry.Model model();
    public interface Builder extends io.papermc.paper.registry.data.ChickenVariantRegistryEntry, io.papermc.paper.registry.RegistryBuilder<org.bukkit.entity.Chicken.Variant> {
        io.papermc.paper.registry.data.ChickenVariantRegistryEntry.Builder clientTextureAsset(io.papermc.paper.registry.data.client.ClientTextureAsset p0);
        io.papermc.paper.registry.data.ChickenVariantRegistryEntry.Builder model(io.papermc.paper.registry.data.ChickenVariantRegistryEntry.Model p0);
    }
    enum Model {
        NORMAL, COLD;
    }
}
