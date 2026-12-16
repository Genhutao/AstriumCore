package net.minecraft;

import com.mojang.datafixers.Products.P1;
import com.mojang.datafixers.Products.P4;
import com.mojang.serialization.Codec;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder.Instance;
import com.mojang.serialization.codecs.RecordCodecBuilder.Mu;
import java.util.List;
import java.util.function.Supplier;

/** Loot entry records use live registry lookups, not a codec snapshot taken before mod init. */
@SuppressWarnings({"rawtypes", "unchecked"})
final class ShadowLootFields {
    private ShadowLootFields() {}

    // Generated fields are in mapping order, not <clinit> order. Both static
    // views must already exist before the first literal or per-dye registration.
    static final java.util.Set<class_5321> LOCATIONS = new java.util.HashSet<>();
    static final java.util.Set<class_5321> LOCATION_VIEW = java.util.Collections.unmodifiableSet(LOCATIONS);

    static class_5321 register(class_5321 key) {
        if (!LOCATIONS.add(key)) {
            throw new IllegalArgumentException(key.method_29177() + " is already a registered built-in loot table");
        }
        return key;
    }

    static java.util.Map<class_1767, class_5321> dyeKeys(String base) {
        var values = new java.util.EnumMap<class_1767, class_5321>(class_1767.class);
        for (class_1767 dye : class_1767.values()) {
            values.put(dye, class_39.method_269(base + "/" + ShadowEnumValues.dye(dye.ordinal())));
        }
        return values;
    }

    private static <T> Codec<T> byName(Supplier<class_2378> registry, Class<T> kind) {
        return Codec.STRING.flatXmap(name -> {
            class_2960 id = class_2960.method_12829(name);
            Object type = id == null ? null : registry.get().method_63535(id);
            return kind.isInstance(type) ? DataResult.success(kind.cast(type))
                    : DataResult.error(() -> "Unknown loot type: " + name);
        }, type -> {
            class_2960 id = registry.get().method_10221(type);
            return id != null ? DataResult.success(id.toString())
                    : DataResult.error(() -> "Unregistered loot type: " + kind.getName());
        });
    }

    // Only consumer mod bytecode has its GETSTATIC rewritten to a registry lookup.
    // Helpers live in the shadow loader and must call the lazy getters explicitly.
    static final Codec<class_5341> TYPED_CONDITION = byName(class_7923::getField_41135, class_5342.class)
            .dispatch("condition", class_5341::method_29325, t -> (MapCodec<class_5341>) t.comp_1878());
    static final Codec<class_117> TYPED_FUNCTION = byName(class_7923::getField_41134, class_5339.class)
            .dispatch("function", class_117::method_29321, t -> (MapCodec<class_117>) t.comp_1858());
    static final Codec<class_8548> ALL_OF = TYPED_CONDITION.listOf().xmap(class_8548::new, c -> c.field_1246);
    static final Codec<class_5641> SEQUENCE = TYPED_FUNCTION.listOf().xmap(class_5641::new, f -> f.field_27904);
    static final Codec<class_5341> CONDITION = Codec.withAlternative(TYPED_CONDITION, ALL_OF);
    static final Codec<class_117> FUNCTION = Codec.withAlternative(TYPED_FUNCTION, SEQUENCE);

    static <T extends class_79> P1<Mu<T>, List<class_5341>> common(Instance<T> instance) {
        return instance.group(CONDITION.listOf().optionalFieldOf("conditions", List.of())
                .forGetter(entry -> entry.field_988));
    }

    static <T extends class_85> P4<Mu<T>, Integer, Integer, List<class_5341>, List<class_117>> singleton(Instance<T> instance) {
        return instance.group(Codec.INT.optionalFieldOf("weight", 1).forGetter((T e) -> e.field_995),
                        Codec.INT.optionalFieldOf("quality", 0).forGetter((T e) -> e.field_994))
                .and(common(instance).t1())
                .and(FUNCTION.listOf().optionalFieldOf("functions", List.of()).forGetter((T e) -> e.field_996));
    }
}
