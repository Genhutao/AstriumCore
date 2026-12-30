package com.mcchajian.rt.inventory;

import java.util.ArrayList;
import java.util.List;

import org.bukkit.persistence.ListPersistentDataType;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;

/** Bridges the primitive side of Bukkit data adapters and the NBT type system. */
final class PersistentTagCodec {
    private PersistentTagCodec() {}

    private static byte id(final PersistentDataType<?, ?> type) {
        final Class<?> primitive = type.getPrimitiveType();
        if (primitive == Byte.class) return Nbt.TAG_BYTE;
        if (primitive == Short.class) return Nbt.TAG_SHORT;
        if (primitive == Integer.class) return Nbt.TAG_INT;
        if (primitive == Long.class) return Nbt.TAG_LONG;
        if (primitive == Float.class) return Nbt.TAG_FLOAT;
        if (primitive == Double.class) return Nbt.TAG_DOUBLE;
        if (primitive == String.class) return Nbt.TAG_STRING;
        if (primitive == byte[].class) return Nbt.TAG_BYTE_ARRAY;
        if (primitive == int[].class) return Nbt.TAG_INT_ARRAY;
        if (primitive == long[].class) return Nbt.TAG_LONG_ARRAY;
        if (primitive == PersistentDataContainer.class) return Nbt.TAG_COMPOUND;
        if (primitive == PersistentDataContainer[].class || type instanceof ListPersistentDataType<?, ?>) {
            return Nbt.TAG_LIST;
        }
        throw new IllegalArgumentException("Unsupported PDC primitive " + primitive);
    }

    private static PersistentDataType<?, ?> elementType(final PersistentDataType<?, ?> type) {
        return type instanceof ListPersistentDataType<?, ?> list
                ? list.elementType() : PersistentDataType.TAG_CONTAINER;
    }

    static boolean matches(final PersistentDataType<?, ?> type, final Nbt.Tag tag) {
        if (tag == null || tag.id() != id(type)) return false;
        return !(tag instanceof Nbt.ListTag list) || list.values().isEmpty()
                || id(elementType(type)) == list.elementId();
    }

    // The caller already invoked toPrimitive, including all nested list conversions.
    static Nbt.Tag encode(final PersistentDataType<?, ?> type, final Object value) {
        if (value == null || !type.getPrimitiveType().isInstance(value)) {
            throw new IllegalArgumentException("Invalid PDC primitive for " + type);
        }
        return switch (id(type)) {
            case Nbt.TAG_BYTE -> new Nbt.ByteTag((Byte) value);
            case Nbt.TAG_SHORT -> new Nbt.ShortTag((Short) value);
            case Nbt.TAG_INT -> new Nbt.IntTag((Integer) value);
            case Nbt.TAG_LONG -> new Nbt.LongTag((Long) value);
            case Nbt.TAG_FLOAT -> new Nbt.FloatTag((Float) value);
            case Nbt.TAG_DOUBLE -> new Nbt.DoubleTag((Double) value);
            case Nbt.TAG_STRING -> new Nbt.StringTag((String) value);
            case Nbt.TAG_BYTE_ARRAY -> new Nbt.ByteArrayTag(((byte[]) value).clone());
            case Nbt.TAG_INT_ARRAY -> new Nbt.IntArrayTag(((int[]) value).clone());
            case Nbt.TAG_LONG_ARRAY -> new Nbt.LongArrayTag(((long[]) value).clone());
            case Nbt.TAG_COMPOUND -> {
                if (!(value instanceof McPersistentDataContainer nested)) {
                    throw new IllegalArgumentException("Create nested data with the adapter context");
                }
                yield nested.snapshot();
            }
            case Nbt.TAG_LIST -> {
                final PersistentDataType<?, ?> element = elementType(type);
                final List<?> entries = value instanceof PersistentDataContainer[] array
                        ? java.util.Arrays.asList(array) : (List<?>) value;
                final List<Nbt.Tag> tags = new ArrayList<>(entries.size());
                for (final Object entry : entries) tags.add(encode(element, entry));
                yield new Nbt.ListTag(entries.isEmpty() ? Nbt.TAG_END : id(element), tags);
            }
            default -> throw new IllegalArgumentException("Unknown PDC primitive");
        };
    }

    static Object decode(final PersistentDataType<?, ?> type, final Nbt.Tag tag) {
        if (!matches(type, tag)) {
            throw new IllegalArgumentException("Stored NBT type " + tag.id()
                    + " cannot be read as " + type.getPrimitiveType());
        }
        return switch (tag.id()) {
            case Nbt.TAG_BYTE -> ((Nbt.ByteTag) tag).value();
            case Nbt.TAG_SHORT -> ((Nbt.ShortTag) tag).value();
            case Nbt.TAG_INT -> ((Nbt.IntTag) tag).value();
            case Nbt.TAG_LONG -> ((Nbt.LongTag) tag).value();
            case Nbt.TAG_FLOAT -> ((Nbt.FloatTag) tag).value();
            case Nbt.TAG_DOUBLE -> ((Nbt.DoubleTag) tag).value();
            case Nbt.TAG_STRING -> ((Nbt.StringTag) tag).value();
            case Nbt.TAG_BYTE_ARRAY -> ((Nbt.ByteArrayTag) tag).value().clone();
            case Nbt.TAG_INT_ARRAY -> ((Nbt.IntArrayTag) tag).value().clone();
            case Nbt.TAG_LONG_ARRAY -> ((Nbt.LongArrayTag) tag).value().clone();
            case Nbt.TAG_COMPOUND -> new McPersistentDataContainer(Nbt.copyCompound((Nbt.CompoundTag) tag));
            case Nbt.TAG_LIST -> {
                final PersistentDataType<?, ?> element = elementType(type);
                final List<Nbt.Tag> entries = ((Nbt.ListTag) tag).values();
                final List<Object> values = new ArrayList<>(entries.size());
                for (final Nbt.Tag entry : entries) values.add(decode(element, entry));
                yield type instanceof ListPersistentDataType<?, ?>
                        ? values : values.toArray(PersistentDataContainer[]::new);
            }
            default -> throw new IllegalArgumentException("Unknown PDC tag");
        };
    }
}
