package io.papermc.paper.registry.data;

public interface PigVariantRegistryEntry {
    io.papermc.paper.registry.data.client.ClientTextureAsset clientTextureAsset();
    io.papermc.paper.registry.data.PigVariantRegistryEntry.Model model();
    public interface Builder extends io.papermc.paper.registry.data.PigVariantRegistryEntry, io.papermc.paper.registry.RegistryBuilder<org.bukkit.entity.Pig.Variant> {
        io.papermc.paper.registry.data.PigVariantRegistryEntry.Builder clientTextureAsset(io.papermc.paper.registry.data.client.ClientTextureAsset p0);
        io.papermc.paper.registry.data.PigVariantRegistryEntry.Builder model(io.papermc.paper.registry.data.PigVariantRegistryEntry.Model p0);
    }
    enum Model {
        NORMAL, COLD;
    }
}
