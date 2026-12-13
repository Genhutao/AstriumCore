package io.papermc.paper.registry.tag;

public interface Tag<T extends org.bukkit.Keyed> extends io.papermc.paper.registry.set.RegistryKeySet<T> {
    io.papermc.paper.registry.tag.TagKey<T> tagKey();
}
