package io.papermc.paper.registry.tag;

import io.papermc.paper.registry.RegistryKey;
import java.util.Objects;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.key.Keyed;

public interface TagKey<T> extends Keyed {
    RegistryKey<T> registryKey();

    static <T> TagKey<T> create(RegistryKey<T> registry, Key key) {
        return new RegistryTagKey<>(Objects.requireNonNull(registry), Objects.requireNonNull(key));
    }

    static <T> TagKey<T> create(RegistryKey<T> registry, String key) {
        return create(registry, Key.key(key));
    }
}

record RegistryTagKey<T>(RegistryKey<T> registryKey, Key key) implements TagKey<T> {}
