package com.mcchajian.rt.bukkit;

import com.mcchajian.rt.command.RegistryTags;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.bukkit.Fluid;
import org.bukkit.GameEvent;
import org.bukkit.Keyed;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Registry;
import org.bukkit.Tag;
import org.bukkit.damage.DamageType;
import org.bukkit.entity.EntityType;

/** Canonical Bukkit views over the same tag graph as command selectors. */
public final class BukkitTags {
    private BukkitTags() {}

    private record Resolved<T>(RegistryTags.Snapshot snapshot, Set<T> values) {}

    private static final class View<T extends Keyed> implements Tag<T> {
        private final Family<T> family;
        private final NamespacedKey key;
        private final String id;
        private volatile Resolved<T> resolved;

        View(Family<T> family, NamespacedKey key) {
            this.family = family;
            this.key = key;
            this.id = key.toString();
        }

        @Override public NamespacedKey getKey() { return key; }
        @Override public boolean isTagged(T value) { return getValues().contains(value); }

        @Override public Set<T> getValues() {
            RegistryTags.Snapshot snapshot = RegistryTags.current(family.name);
            Resolved<T> known = resolved;
            if (known != null && known.snapshot == snapshot) return known.values;
            Set<T> values = new LinkedHashSet<>();
            var members = snapshot.members(id);
            if (members != null) {
                for (String member : members) {
                    T value = family.resolve(member);
                    // Registered mod entries do not necessarily have a Bukkit handle.
                    if (value != null) values.add(value);
                }
            }
            known = new Resolved<>(snapshot, Collections.unmodifiableSet(values));
            resolved = known;
            return known.values;
        }

        @Override public String toString() { return "#" + key; }
    }

    private static final class Family<T extends Keyed> {
        private final String name;
        private final Class<T> valueType;
        private final Map<NamespacedKey, Tag<T>> builtins = new ConcurrentHashMap<>();

        Family(String name, Class<T> valueType) {
            this.name = name;
            this.valueType = valueType;
        }

        T resolve(String id) {
            if (!id.startsWith("minecraft:")) return null;
            String path = id.substring(10);
            Keyed entry = switch (name) {
                case "blocks", "items" -> Material.getMaterial(path.toUpperCase(Locale.ROOT));
                case "entity_types" -> EntityType.fromName(path);
                case "fluids" -> Registry.FLUID.get(NamespacedKey.minecraft(path));
                case "game_events" -> Registry.GAME_EVENT.get(NamespacedKey.minecraft(path));
                case "damage_types" -> Registry.DAMAGE_TYPE.get(NamespacedKey.minecraft(path));
                default -> throw new IllegalArgumentException("Unknown registry " + name);
            };
            if (entry == null) throw new IllegalStateException("Missing " + name + " member " + id);
            return valueType.cast(entry);
        }

        Tag<T> builtin(NamespacedKey key) {
            return builtins.computeIfAbsent(key, k -> new View<>(this, k));
        }

        Tag<T> lookup(RegistryTags.Snapshot current, NamespacedKey key) {
            if (!current.names().contains(key.toString())) return null;
            // Do not permanently intern arbitrary names from reloadable packs.
            return current.builtin(key.toString()) ? builtin(key) : new View<>(this, key);
        }
    }

    private static final Map<String, Family<?>> FAMILIES = Map.of(
            "blocks", new Family<>("blocks", Material.class),
            "items", new Family<>("items", Material.class),
            "entity_types", new Family<>("entity_types", EntityType.class),
            "fluids", new Family<>("fluids", Fluid.class),
            "game_events", new Family<>("game_events", GameEvent.class),
            "damage_types", new Family<>("damage_types", DamageType.class));

    @SuppressWarnings("unchecked")
    private static <T extends Keyed> Family<T> family(String registry, Class<T> type) {
        if (registry == null) throw new IllegalArgumentException("registry cannot be null");
        if (type == null) throw new IllegalArgumentException("Class clazz cannot be null");
        Family<?> family = FAMILIES.get(registry);
        if (family == null) throw new IllegalArgumentException("Unknown tag registry: " + registry);
        if (family.valueType != type) {
            throw new IllegalArgumentException(registry + " requires " + family.valueType.getName());
        }
        return (Family<T>) family;
    }

    /** Static API initialization needs no active server or world. */
    public static <T extends Keyed> Tag<T> constant(String registry, String name, Class<T> type) {
        return family(registry, type).builtin(NamespacedKey.minecraft(name));
    }

    static <T extends Keyed> Tag<T> get(String registry, NamespacedKey key, Class<T> type) {
        if (key == null) throw new IllegalArgumentException("NamespacedKey tag cannot be null");
        return family(registry, type).lookup(RegistryTags.current(registry), key);
    }

    static <T extends Keyed> List<Tag<T>> all(String registry, Class<T> type) {
        Family<T> family = family(registry, type);
        RegistryTags.Snapshot current = RegistryTags.current(registry);
        return current.names().stream().map(NamespacedKey::fromString).map(key -> family.lookup(current, key)).toList();
    }
}
