package com.mcchajian.rt.entity;

import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.zip.GZIPInputStream;
import net.kyori.adventure.key.Key;
import org.bukkit.attribute.Attributable;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.attribute.AttributeModifier;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;

/**
 * Immutable, versioned registry from tools/codegen/geometry/EntityProbe.
 * Keep lookups independent of server startup and do not create world entities here.
 */
public final class EntityDefaults {
    public record Entry(String symbol, String name, String apiClass, short typeId,
                        boolean spawnable, boolean alive, String translationKey,
                        float width, float height, float eyeHeight, Attributable defaults) {
        public Class<? extends Entity> entityClass() {
            if (apiClass == null) return null;
            try {
                return Class.forName(apiClass, false, EntityDefaults.class.getClassLoader()).asSubclass(Entity.class);
            } catch (ClassNotFoundException ex) {
                throw new IllegalStateException("Missing Bukkit entity interface " + apiClass, ex);
            }
        }
    }

    public record Definition(String key, String translationKey, String sentiment, int id,
                             double fallback, double min, double max) {}
    private static final Map<String, Definition> DEFINITIONS = new HashMap<>();
    private static final Entry[] TYPES = load();

    private EntityDefaults() {}

    public static Entry forType(EntityType type) {
        Entry entry = TYPES[type.ordinal()];
        if (!type.name().equals(entry.symbol)) throw new IllegalStateException("Entity registry mismatch " + type);
        return entry;
    }

    public static Definition definition(String key) {
        var definition = DEFINITIONS.get(key);
        if (definition == null) throw new IllegalArgumentException("Unknown attribute " + key);
        return definition;
    }

    private static Entry[] load() {
        try (InputStream file = EntityDefaults.class.getResourceAsStream("/entity-types.bin")) {
            if (file == null) throw new IOException("Missing entity-types.bin");
            try (var in = new DataInputStream(new BufferedInputStream(new GZIPInputStream(file)))) {
                if (in.readInt() != 0x454E5432 || in.readInt() != 158 || in.readInt() != 35) {
                    throw new IOException("Unexpected entity registry version");
                }
                var attributes = new Definition[35];
                for (int i = 0; i < attributes.length; i++) {
                    var definition = new Definition(in.readUTF(), in.readUTF(), in.readUTF(), in.readInt(),
                            in.readDouble(), in.readDouble(), in.readDouble());
                    if (definition.id != i || !definition.translationKey.equals("attribute.name." + definition.key)
                            || DEFINITIONS.put(definition.key, definition) != null) {
                        throw new IOException("Unexpected attribute " + definition.key);
                    }
                    attributes[i] = definition;
                }
                Entry[] entries = new Entry[158];
                for (int i = 0; i < entries.length; i++) {
                    String symbol = in.readUTF(), name = in.readUTF(), apiClass = in.readUTF();
                    short id = in.readShort();
                    boolean spawnable = in.readBoolean(), alive = in.readBoolean();
                    if (symbol.equals("UNKNOWN")) {
                        entries[i] = new Entry(symbol, null, null, id, spawnable, alive, null,
                                Float.NaN, Float.NaN, Float.NaN, null);
                        continue;
                    }
                    String translation = in.readUTF();
                    float width = in.readFloat(), height = in.readFloat(), eyes = in.readFloat();
                    Map<String, Value> values = new HashMap<>();
                    for (int index = in.readUnsignedByte(); index != 255; index = in.readUnsignedByte()) {
                        if (index >= attributes.length) throw new IOException("Invalid attribute index");
                        Definition def = attributes[index];
                        if (values.put(def.key, new Value(def, in.readDouble(), in.readDouble())) != null) {
                            throw new IOException("Duplicate attribute " + def.key);
                        }
                    }
                    Attributable defaults = values.isEmpty() ? null : new Defaults(Map.copyOf(values));
                    entries[i] = new Entry(symbol, name, apiClass, id, spawnable, alive, translation,
                            width, height, eyes, defaults);
                }
                if (in.read() != -1) throw new IOException("Trailing entity data");
                return entries;
            }
        } catch (IOException ex) {
            throw new ExceptionInInitializerError(ex);
        }
    }

    private record Defaults(Map<String, Value> values) implements Attributable {
        @Override public AttributeInstance getAttribute(Attribute attribute) {
            if (attribute == null) throw new IllegalArgumentException("Attribute cannot be null");
            var key = attribute.getKey();
            return "minecraft".equals(key.getNamespace()) ? values.get(key.getKey()) : null;
        }
        @Override public void registerAttribute(Attribute attribute) {
            throw new UnsupportedOperationException("Cannot register new attributes here");
        }
    }

    // The generator rejects modifiers. All 1.21.11 default suppliers have none.
    private record Value(Definition definition, double base, double value) implements AttributeInstance {
        @Override public Attribute getAttribute() { return Attribute.getAttribute(definition.key); }
        @Override public double getBaseValue() { return base; }
        @Override public double getValue() { return value; }
        @Override public double getDefaultValue() { return definition.fallback; }
        @Override public Collection<AttributeModifier> getModifiers() { return new ArrayList<>(); }
        @Override public AttributeModifier getModifier(Key key) { return null; }
        @Override public AttributeModifier getModifier(UUID id) { return null; }

        private static UnsupportedOperationException immutable() {
            return new UnsupportedOperationException("Cannot modify default attributes");
        }
        @Override public void setBaseValue(double value) { throw immutable(); }
        @Override public void addModifier(AttributeModifier modifier) { throw immutable(); }
        @Override public void addTransientModifier(AttributeModifier modifier) { throw immutable(); }
        @Override public void removeModifier(AttributeModifier modifier) { throw immutable(); }
        @Override public void removeModifier(Key key) { throw immutable(); }
        @Override public void removeModifier(UUID id) { throw immutable(); }
    }
}
