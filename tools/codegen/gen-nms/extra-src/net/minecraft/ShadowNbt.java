package net.minecraft;

/**
 * Map-backed {@code CompoundTag} (class_2487) implementation.
 *
 * <p>The generated shadow {@code class_2487} carries a {@code Map<String, Object> field_11515}
 * (constructor {@code (Map)}; {@link ShadowEggs} already treats it as the authoritative map) but
 * its NBT accessors were dispatch stubs. Mods building item component data during init
 * (fish-of-thieves: {@code CustomData.update(..., tag -> tag.putBoolean/putString)}) need real
 * put/get/contains/copy semantics. Values are stored as immutable boxed primitives / Strings /
 * nested shadow tags; nested compounds are copied recursively.
 */
public final class ShadowNbt {
    private ShadowNbt() {
    }

    @SuppressWarnings("unchecked")
    static java.util.Map<String, Object> map(class_2487 tag) {
        if (tag.field_11515 == null) {
            tag.field_11515 = new java.util.LinkedHashMap<String, Object>();
        }
        return tag.field_11515;
    }

    /** Public view for ShadowCustomData / diagnostics (never null). */
    public static java.util.Map<String, Object> mapOf(class_2487 tag) {
        return tag == null ? java.util.Map.of() : map(tag);
    }

    public static void putString(String key, String value, class_2487 tag) {
        map(tag).put(key, value);
    }

    public static void putBoolean(String key, boolean value, class_2487 tag) {
        map(tag).put(key, Boolean.valueOf(value));
    }

    public static void putInt(String key, int value, class_2487 tag) {
        map(tag).put(key, Integer.valueOf(value));
    }

    public static void putLong(String key, long value, class_2487 tag) {
        map(tag).put(key, Long.valueOf(value));
    }

    public static void putFloat(String key, float value, class_2487 tag) {
        map(tag).put(key, Float.valueOf(value));
    }

    public static void putDouble(String key, double value, class_2487 tag) {
        map(tag).put(key, Double.valueOf(value));
    }

    public static void putShort(String key, short value, class_2487 tag) {
        map(tag).put(key, Short.valueOf(value));
    }

    public static void putByte(String key, byte value, class_2487 tag) {
        map(tag).put(key, Byte.valueOf(value));
    }

    public static void putIntArray(String key, int[] value, class_2487 tag) {
        map(tag).put(key, value == null ? new int[0] : value.clone());
    }

    public static class_2520 putTag(String key, class_2520 value, class_2487 tag) {
        map(tag).put(key, value);
        return value;
    }

    public static boolean contains(String key, class_2487 tag) {
        return tag.field_11515 != null && tag.field_11515.containsKey(key);
    }

    public static class_2520 get(String key, class_2487 tag) {
        final Object value = tag.field_11515 == null ? null : tag.field_11515.get(key);
        return value instanceof class_2520 tagValue ? tagValue : null;
    }

    public static Object raw(String key, class_2487 tag) {
        return tag == null || tag.field_11515 == null ? null : tag.field_11515.get(key);
    }

    public static String getStringOr(String key, String fallback, class_2487 tag) {
        final Object value = raw(key, tag);
        return value instanceof String text ? text : fallback;
    }

    public static boolean getBooleanOr(String key, boolean fallback, class_2487 tag) {
        final Object value = raw(key, tag);
        return value instanceof Boolean flag ? flag.booleanValue() : fallback;
    }

    public static byte getByteOr(String key, byte fallback, class_2487 tag) {
        final Object value = raw(key, tag);
        return value instanceof Number number ? number.byteValue() : fallback;
    }

    public static short getShortOr(String key, short fallback, class_2487 tag) {
        final Object value = raw(key, tag);
        return value instanceof Number number ? number.shortValue() : fallback;
    }

    public static int getIntOr(String key, int fallback, class_2487 tag) {
        final Object value = raw(key, tag);
        return value instanceof Number number ? number.intValue() : fallback;
    }

    public static long getLongOr(String key, long fallback, class_2487 tag) {
        final Object value = raw(key, tag);
        return value instanceof Number number ? number.longValue() : fallback;
    }

    public static float getFloatOr(String key, float fallback, class_2487 tag) {
        final Object value = raw(key, tag);
        return value instanceof Number number ? number.floatValue() : fallback;
    }

    public static double getDoubleOr(String key, double fallback, class_2487 tag) {
        final Object value = raw(key, tag);
        return value instanceof Number number ? number.doubleValue() : fallback;
    }

    public static class_2487 getCompoundOrEmpty(String key, class_2487 tag) {
        final Object value = raw(key, tag);
        return value instanceof class_2487 compound ? compound : newCompound();
    }

    public static class_2487 newCompound() {
        return new class_2487(new java.util.LinkedHashMap<String, Object>());
    }

    public static int size(class_2487 tag) {
        return tag.field_11515 == null ? 0 : tag.field_11515.size();
    }

    public static boolean isEmpty(class_2487 tag) {
        return tag == null || tag.field_11515 == null || tag.field_11515.isEmpty();
    }

    public static java.util.Set<String> keySet(class_2487 tag) {
        return tag.field_11515 == null ? java.util.Set.of() : tag.field_11515.keySet();
    }

    public static java.util.Set<java.util.Map.Entry<String, Object>> entrySet(class_2487 tag) {
        return tag.field_11515 == null ? java.util.Set.of() : tag.field_11515.entrySet();
    }

    public static void forEach(java.util.function.BiConsumer consumer, class_2487 tag) {
        if (tag.field_11515 != null) {
            tag.field_11515.forEach(consumer);
        }
    }

    public static class_2520 remove(String key, class_2487 tag) {
        if (tag.field_11515 == null) {
            return null;
        }
        final Object removed = tag.field_11515.remove(key);
        return removed instanceof class_2520 tagValue ? tagValue : null;
    }

    /** Deep copy (nested compounds copied recursively; primitives are immutable). */
    public static class_2487 copy(class_2487 tag) {
        final class_2487 result = newCompound();
        if (tag == null || tag.field_11515 == null) {
            return result;
        }
        final java.util.Map<String, Object> source = map(tag);
        for (Object item : source.entrySet()) {
            @SuppressWarnings("unchecked")
            final java.util.Map.Entry<String, Object> entry =
                    (java.util.Map.Entry<String, Object>) item;
            final Object value = entry.getValue();
            Object next = value;
            if (value instanceof class_2487 nested) {
                next = copy(nested);
            } else if (value instanceof int[] array) {
                next = array.clone();
            }
            result.field_11515.put(entry.getKey(), next);
        }
        return result;
    }
}
