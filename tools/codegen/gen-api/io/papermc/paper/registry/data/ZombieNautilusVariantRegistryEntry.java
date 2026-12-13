package io.papermc.paper.registry.data;

public interface ZombieNautilusVariantRegistryEntry {
    io.papermc.paper.registry.data.client.ClientTextureAsset clientTextureAsset();
    io.papermc.paper.registry.data.ZombieNautilusVariantRegistryEntry.Model model();
    public interface Builder extends io.papermc.paper.registry.data.ZombieNautilusVariantRegistryEntry, io.papermc.paper.registry.RegistryBuilder<org.bukkit.entity.ZombieNautilus.Variant> {
        io.papermc.paper.registry.data.ZombieNautilusVariantRegistryEntry.Builder clientTextureAsset(io.papermc.paper.registry.data.client.ClientTextureAsset p0);
        io.papermc.paper.registry.data.ZombieNautilusVariantRegistryEntry.Builder model(io.papermc.paper.registry.data.ZombieNautilusVariantRegistryEntry.Model p0);
    }
    enum Model {
        NORMAL, WARM;
    }
}
