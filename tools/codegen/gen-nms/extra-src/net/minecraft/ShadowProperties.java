package net.minecraft;

import com.mojang.serialization.Codec;
import com.mojang.serialization.DataResult;
import it.unimi.dsi.fastutil.ints.IntImmutableList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.stream.IntStream;

/** Derived fields of the 1.21.11 Property constructors that cannot be inferred from PUTFIELD alone. */
@SuppressWarnings({"rawtypes", "unchecked"})
final class ShadowProperties {
    private ShadowProperties() {}

    private static void base(class_2769 property, String name, Class<?> type) {
        property.setField_24743(property.field_24743 = Objects.requireNonNull(name));
        property.setField_24742(property.field_24742 = Objects.requireNonNull(type));
        Codec<Comparable> codec = Codec.STRING.comapFlatMap(key -> {
            Optional<Comparable> value = property.method_11900(key);
            return value.map(DataResult::success).orElseGet(() ->
                    DataResult.error(() -> "Unknown value '" + key + "' for property " + name));
        }, property::method_11901);
        property.setField_24745(property.field_24745 = codec);
        property.setField_25670(property.field_25670 = codec.xmap(property::method_30042,
                class_2769.class_4933::comp_71));
    }

    static void init(class_2746 property, String name) {
        base(property, name, Boolean.class);
    }

    static void init(class_2758 property, String name, int min, int max) {
        if (min < 0 || max <= min) {
            throw new IllegalArgumentException("Invalid integer property " + name + ": " + min + ".." + max);
        }
        base(property, name, Integer.class);
        property.setField_37655(property.field_37655 = min);
        property.setField_37656(property.field_37656 = max);
        property.setField_12614(property.field_12614 = IntImmutableList.toList(IntStream.rangeClosed(min, max)));
    }

    static void init(class_2754 property, String name, Class<?> type, List<?> input) {
        if (!type.isEnum() || input.isEmpty()) {
            throw new IllegalArgumentException("Invalid enum property '" + name + "' for " + type);
        }
        List<?> values = List.copyOf(input);
        int[] indices = new int[type.getEnumConstants().length];
        Arrays.fill(indices, -1);
        Map<String, Enum<?>> names = new HashMap<>();
        for (int i = 0; i < values.size(); ++i) {
            Enum<?> value = (Enum<?>) type.cast(values.get(i));
            String key = Objects.requireNonNull(((class_3542) value).method_15434());
            if (names.putIfAbsent(key, value) != null) {
                throw new IllegalArgumentException("Duplicate value '" + key + "' for property " + name);
            }
            indices[value.ordinal()] = i;
        }
        base(property, name, type);
        property.setField_12595(property.field_12595 = values);
        property.setField_12596(property.field_12596 = Map.copyOf(names));
        property.setField_54329(property.field_54329 = indices);
    }

    static Optional<Boolean> parseBoolean(String text) {
        return switch (text) {
            case "true" -> Optional.of(true);
            case "false" -> Optional.of(false);
            default -> Optional.empty();
        };
    }

    static Optional<Integer> parseInteger(class_2758 property, String text) {
        try {
            int value = Integer.parseInt(text);
            if (value >= property.field_37655 && value <= property.field_37656) return Optional.of(value);
        } catch (NumberFormatException invalid) {
            // Invalid names are misses, not property construction failures.
        }
        return Optional.empty();
    }
}
