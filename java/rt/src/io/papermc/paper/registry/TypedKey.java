package io.papermc.paper.registry;

import java.util.Objects;
import net.kyori.adventure.key.Key;

public interface TypedKey<T> extends Key {
    Key key();
    RegistryKey<T> registryKey();

    static <T> TypedKey<T> create(RegistryKey<T> registry, Key key) {
        return new EntryKey<>(Objects.requireNonNull(registry), Objects.requireNonNull(key));
    }

    static <T> TypedKey<T> create(RegistryKey<T> registry, String key) {
        return create(registry, Key.key(key));
    }
}

record EntryKey<T>(RegistryKey<T> registryKey, Key key) implements TypedKey<T> {
    @Override public String namespace() { return key.namespace(); }
    @Override public String value() { return key.value(); }
    @Override public String asString() { return key.asString(); }
    @Override public String toString() { return asString(); }
}
