package net.minecraft;

import com.google.common.collect.BiMap;
import com.google.common.collect.HashBiMap;
import com.mojang.serialization.Codec;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import net.minecraft.class_176.class_177;
import static net.minecraft.class_181.*;

/** The identity of a ContextKey, not just its name, controls which conditions can run. */
@SuppressWarnings({"unchecked", "rawtypes"})
final class ShadowLootContexts {
    private ShadowLootContexts() {}
    static final BiMap<class_2960, class_176> REGISTRY = HashBiMap.create();
    static final Codec<class_176> CODEC = Codec.STRING.flatXmap(path -> {
        class_2960 id = class_2960.method_12829(path);
        class_176 value = id == null ? null : REGISTRY.get(id);
        return value == null ? DataResult.error(() -> "No parameter set exists with id: '" + path + "'")
                : DataResult.success(value);
    }, value -> {
        var id = REGISTRY.inverse().get(value);
        return id == null ? DataResult.error(() -> "Unregistered parameter set") : DataResult.success(id.toString());
    });

    static class_176 register(String name, Consumer<class_177> build) {
        class_177 b = new class_177();
        build.accept(b);
        class_176 params = b.method_782();
        var id = class_2960.method_60656(name);
        if (REGISTRY.putIfAbsent(id, params) != null) throw new IllegalStateException("Loot table parameter set " + id + " is already registered");
        return params;
    }
    static class_177 add(class_177 b, class_169 key, boolean required) {
        if ((required ? b.field_1217 : b.field_1218).contains(key)) {
            throw new IllegalArgumentException("Parameter " + key.method_746() + " is already " + (required ? "optional" : "required"));
        }
        (required ? b.field_1218 : b.field_1217).add(key);
        return b;
    }
    static String describe(class_176 params) {
        Set<class_169> allowed = params.field_54892;
        return allowed.stream().map(k -> (params.field_1216.contains(k) ? "!" : "") + k.method_746())
                .collect(Collectors.joining(", ", "[", "]"));
    }

    // Vanilla LootContextParamSets (1.21.11). Resolve fields via class_181, so a
    // mod's key of the same name does not grant access to a vanilla parameter.
    static {
        var self = field_1226; var player = field_1233; var origin = field_24424;
        var source = field_1231; var attacking = field_1230; var direct = field_1227;
        var block = field_1224; var entity = field_1228; var tool = field_1229;
        var radius = field_1225; var level = field_51805; var active = field_51806;
        var interacting = field_61499; var target = field_61500;
        put("empty", Set.of());
        put("chest", Set.of(origin), self);
        put("command", Set.of(origin), self);
        put("selector", Set.of(origin, self));
        put("fishing", Set.of(origin, tool), self);
        put("entity", Set.of(self, origin, source), attacking, direct, player);
        put("equipment", Set.of(origin, self));
        put("archaeology", Set.of(origin, self, tool));
        put("gift", Set.of(origin, self));
        put("barter", Set.of(self));
        put("vault", Set.of(origin), self, tool);
        put("advancement_reward", Set.of(self, origin));
        put("advancement_entity", Set.of(self, origin));
        put("advancement_location", Set.of(self, origin, tool, block));
        put("block_use", Set.of(self, origin, block));
        put("generic", Set.of(self, player, source, attacking, direct, origin, block, entity, tool, radius));
        put("block", Set.of(block, origin, tool), self, entity, radius);
        put("shearing", Set.of(origin, self, tool));
        put("entity_interact", Set.of(target, tool), interacting);
        put("block_interact", Set.of(block), entity, interacting, tool);
        put("enchanted_damage", Set.of(self, level, origin, source), direct, attacking);
        put("enchanted_item", Set.of(tool, level));
        put("enchanted_location", Set.of(self, level, origin, active));
        put("enchanted_entity", Set.of(self, level, origin));
        put("hit_block", Set.of(self, level, origin, block));
    }
    private static void put(String name, Set<class_169> required, class_169... optional) {
        REGISTRY.put(class_2960.method_60656(name), new class_176(required, Set.of(optional)));
    }
    static class_176 vanilla(String name) {
        return java.util.Objects.requireNonNull(REGISTRY.get(class_2960.method_60656(name)), name);
    }
    static Codec<class_5341> conditionCodec(class_176 params) {
        return ShadowLootFields.CONDITION.validate(c -> {
            var missing = forbidden(c, params);
            return missing == null ? DataResult.success(c) : DataResult.error(() ->
                    "Validation error in enchantment effect condition: Parameters " + missing + " are not provided in this context");
        });
    }
    private static Set<?> forbidden(class_5341 condition, class_176 params) {
        if (condition instanceof class_186 composite) {
            for (Object term : composite.field_1246) {
                var mismatch = forbidden((class_5341)term, params);
                if (mismatch != null) return mismatch;
            }
        }
        Set<?> used = condition.method_293();
        if (used.isEmpty()) return null;
        var missing = new java.util.HashSet<>(used);
        missing.removeAll(params.method_777());
        return missing.isEmpty() ? null : missing;
    }
    static Codec<class_9698> codec(Codec<Object> effect, class_176 params) {
        return RecordCodecBuilder.create(i -> i.group(
                effect.fieldOf("effect").forGetter((class_9698 e) -> e.comp_2680),
                conditionCodec(params).optionalFieldOf("requirements").forGetter((class_9698 e) -> (Optional<class_5341>)e.comp_2681)
        ).apply(i, class_9698::new));
    }
    static boolean matches(class_9698 effect, class_47 context) {
        return effect.comp_2681.isEmpty() || test((class_5341)effect.comp_2681.get(), context);
    }
    static boolean test(class_5341 condition, class_47 context) {
        if (condition instanceof class_8548 || condition instanceof class_8551) {
            boolean all = condition instanceof class_8548;
            for (Object part : ((class_186)condition).field_1246) {
                if (test((class_5341)part, context) != all) return !all;
            }
            return all;
        }
        if (condition instanceof Predicate<?> p) return ((Predicate<class_47>)p).test(context);
        throw new UnsupportedOperationException("No LootContext predicate for " + condition.getClass().getName());
    }
}
