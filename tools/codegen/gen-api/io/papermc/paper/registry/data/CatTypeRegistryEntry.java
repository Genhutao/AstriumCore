package io.papermc.paper.registry.data;

public interface CatTypeRegistryEntry {
    io.papermc.paper.registry.data.client.ClientTextureAsset clientTextureAsset();
    public interface Builder extends io.papermc.paper.registry.data.CatTypeRegistryEntry, io.papermc.paper.registry.RegistryBuilder<org.bukkit.entity.Cat.Type> {
        io.papermc.paper.registry.data.CatTypeRegistryEntry.Builder clientTextureAsset(io.papermc.paper.registry.data.client.ClientTextureAsset p0);
    }
}
