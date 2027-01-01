package com.mcchajian.rt.bukkit;

import com.mcchajian.rt.command.RegistryTags;
import com.mcchajian.rt.command.builtin.BiomeTags;
import com.mcchajian.rt.world.StructureIndex;
import io.papermc.paper.registry.RegistryKey;
import io.papermc.paper.registry.TypedKey;
import io.papermc.paper.registry.tag.Tag;
import io.papermc.paper.registry.tag.TagKey;
import java.lang.reflect.Modifier;
import java.util.Collection;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Objects;
import java.util.function.Supplier;
import java.util.stream.Stream;
import org.bukkit.Keyed;
import org.bukkit.NamespacedKey;
import org.bukkit.Registry;

/**
 * Read-only, insertion-ordered views. The first access to one registry loads
 * only that registry. Iterators remain valid when custom biomes are appended.
 */
public final class McRegistry<T extends Keyed> implements Registry<T> {
    private record Index<T>(Map<NamespacedKey, T> values, Map<T, NamespacedKey> keys) {}
    private final Supplier<Stream<T>> source;
    private final RegistryKey<T> registry;
    private volatile Index<T> index;
    private volatile Map<String, Tag<T>> tags;
    private volatile ProjectedTags<T> projected;

    private record ProjectedTags<T extends Keyed>(RegistryTags.Snapshot source, Map<String, Tag<T>> tags) {}

    private McRegistry(RegistryKey<T> registry, Supplier<Stream<T>> source) {
        this.registry = registry;
        this.source = source;
    }

    public static <T extends Keyed> Registry<T> of(RegistryKey<T> registry, Supplier<T[]> values) {
        return new McRegistry<>(registry, () -> java.util.Arrays.stream(values.get()));
    }

    /** These API types publish a fixed set of named singletons but no values() method. */
    public static <T extends Keyed> Registry<T> constants(RegistryKey<T> registry, Class<T> type) {
        return new McRegistry<>(registry, () -> java.util.Arrays.stream(type.getFields())
                .filter(f -> f.getType() == type && Modifier.isStatic(f.getModifiers()))
                .map(f -> {
                    try {
                        return type.cast(f.get(null));
                    } catch (IllegalAccessException e) {
                        throw new IllegalStateException("Cannot read " + f, e);
                    }
                }));
    }

    private boolean current(Index<T> snapshot) {
        return snapshot != null && (registry != RegistryKey.BIOME
                || snapshot.values.size() == McBiomeRegistry.count());
    }

    private Index<T> entries() {
        var snapshot = index;
        if (current(snapshot)) return snapshot;
        synchronized (this) {
            if (current(index)) return index;
            var values = new LinkedHashMap<NamespacedKey, T>();
            var reverse = new IdentityHashMap<T, NamespacedKey>();
            source.get().forEach(value -> {
                NamespacedKey key = Objects.requireNonNull(value.getKey());
                T previous = values.putIfAbsent(key, value);
                if (previous != null && previous != value) {
                    throw new IllegalStateException("Conflicting registry entries for " + key);
                }
                reverse.put(value, key);
            });
            return index = new Index<>(Collections.unmodifiableMap(values),
                    Collections.unmodifiableMap(reverse));
        }
    }

    @Override public T get(NamespacedKey key) {
        if (key == null) throw new IllegalArgumentException("key cannot be null");
        return entries().values.get(key);
    }

    @Override public T get(TypedKey<T> key) {
        if (key == null) throw new IllegalArgumentException("typedKey cannot be null");
        return registry != null && registry != key.registryKey() ? null : get(key.key());
    }

    @Override public NamespacedKey getKey(T entry) { return entries().keys.get(entry); }
    @Override public Stream<T> stream() { return entries().values.values().stream(); }
    @Override public Stream<NamespacedKey> keyStream() { return entries().values.keySet().stream(); }
    @Override public int size() { return entries().values.size(); }
    @Override public Iterator<T> iterator() { return entries().values.values().iterator(); }

    private Map<String, Tag<T>> projected(String name) {
        var source = RegistryTags.current(name);
        var current = projected;
        if (current != null && current.source == source) return current.tags;
        var result = new LinkedHashMap<String, Tag<T>>();
        for (String key : source.names()) {
            try {
                var members = source.members(key).stream().map(registry::typedKey)
                        .filter(member -> get(member) != null).toList();
                result.put(key, new Members<>(registry.tagKey(key), members));
            } catch (IllegalArgumentException invalidTag) {
                // Invalid user definitions stay unavailable without hiding other tags.
            }
        }
        var complete = new ProjectedTags<>(source, Collections.unmodifiableMap(result));
        projected = complete;
        return complete.tags;
    }

    private Map<String, Tag<T>> tags() {
        if (registry == RegistryKey.ENTITY_TYPE) return projected("entity_types");
        if (registry == RegistryKey.FLUID) return projected("fluids");
        if (registry == RegistryKey.GAME_EVENT) return projected("game_events");
        if (registry == RegistryKey.DAMAGE_TYPE) return projected("damage_types");
        if (registry != RegistryKey.BIOME && registry != RegistryKey.STRUCTURE) return Map.of();
        var result = tags;
        if (result != null) return result;
        synchronized (this) {
            if (tags != null) return tags;
            var map = new LinkedHashMap<String, Tag<T>>();
            if (registry == RegistryKey.STRUCTURE) {
                StructureIndex.TAGS.forEach((tag, names) -> {
                    String key = "minecraft:" + tag;
                    var members = names.stream().map(id -> registry.typedKey("minecraft:" + id)).toList();
                    map.put(key, new Members<>(registry.tagKey(key), members));
                });
            } else {
                for (String name : BiomeTags.tagKeys()) {
                    var members = BiomeTags.members(name).stream().map(registry::typedKey).toList();
                    map.put(name, new Members<>(registry.tagKey(name), members));
                }
            }
            return tags = Collections.unmodifiableMap(map);
        }
    }

    @Override public boolean hasTag(TagKey<T> key) {
        return key.registryKey() == registry && tags().containsKey(key.key().asString());
    }

    @Override public Tag<T> getTag(TagKey<T> key) {
        if (!hasTag(key)) throw new NoSuchElementException("No tag " + key.key());
        return tags().get(key.key().asString());
    }

    @Override public Collection<Tag<T>> getTags() { return tags().values(); }

    private record Members<T extends Keyed>(TagKey<T> tagKey, List<TypedKey<T>> values)
            implements Tag<T> {
        @Override public RegistryKey<T> registryKey() { return tagKey.registryKey(); }
        @Override public int size() { return values.size(); }
        @Override public boolean isEmpty() { return values.isEmpty(); }
        @Override public Iterator<TypedKey<T>> iterator() { return values.iterator(); }
        @Override public boolean contains(TypedKey<T> key) {
            return key.registryKey() == registryKey()
                    && values.stream().anyMatch(k -> k.asString().equals(key.asString()));
        }
        @Override public Collection<T> resolve(Registry<T> registry) {
            return values.stream().map(registry::getOrThrow).toList();
        }
    }
}
