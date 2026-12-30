package com.mcchajian.rt.bukkit;

import java.util.Set;
import java.util.function.Function;
import org.bukkit.FeatureFlag;
import org.bukkit.GameRule;
import org.bukkit.NamespacedKey;

/** A registry value, or a legacy view of the same underlying game rule. */
public final class McGameRule<T> extends GameRule<T> {
    private final NamespacedKey key;
    private final Class<T> type;
    private final T defaultValue;
    private final Function<String, T> decode;
    private final Function<T, String> encode;

    public McGameRule(String path, Class<T> type, T defaultValue,
                      Function<String, T> decode, Function<T, String> encode) {
        this.key = NamespacedKey.minecraft(path);
        this.type = type;
        this.defaultValue = defaultValue;
        this.decode = decode;
        this.encode = encode;
    }

    @Override public String getName() { return key.toString(); }
    @Override public NamespacedKey getKey() { return key; }
    @Override public NamespacedKey key() { return key; }
    @Override public String translationKey() { return "gamerule.minecraft." + key.getKey(); }
    @Override public Class<T> getType() { return type; }
    @Override public Set<FeatureFlag> requiredFeatures() {
        return "max_minecart_speed".equals(key.getKey())
                ? Set.of(FeatureFlag.MINECART_IMPROVEMENTS) : Set.of();
    }
    @Override public String toString() { return getName(); }

    T defaultValue() { return defaultValue; }
    T fromStorage(String text) {
        if (text == null) return defaultValue;
        try {
            return decode.apply(text);
        } catch (IllegalArgumentException malformed) {
            return defaultValue;
        }
    }
    String toStorage(T value) {
        if (!type.isInstance(value)) {
            throw new IllegalArgumentException("Expected " + type.getSimpleName() + " for " + key);
        }
        return encode.apply(value);
    }

    static <T> McGameRule<T> require(GameRule<T> rule) {
        if (rule instanceof McGameRule<T> entry) return entry;
        throw new IllegalArgumentException("Unknown game rule " + rule);
    }
}
