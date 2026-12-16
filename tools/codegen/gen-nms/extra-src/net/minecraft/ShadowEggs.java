package net.minecraft;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;

/** SpawnEggItem uses the item's prototype at registration and the effective stack at use time. */
public final class ShadowEggs {
    private ShadowEggs() {}

    // Only called by the static seed loader for actual Items.registerSpawnEgg instructions.
    public static class_1826 vanilla(String path, class_1299 type) {
        var key = class_5321.method_29179(class_7924.getField_41197(), class_2960.method_60656(path));
        return new class_1826(new class_1792.class_1793().method_72499(Objects.requireNonNull(type)).method_63686(key));
    }

    static void init(class_1826 egg, class_1792.class_1793 properties) {
        ShadowStacks.initItem(egg, properties);
        var data = (class_11580) egg.method_57347().method_58694(class_9334.field_49609);
        if (data != null) class_1826.field_8914.put((class_1299) data.method_72530(), egg);
    }

    static Map registered() {
        // Items is lazy in the intermediary loader. Querying by entity before first reading an
        // item must see the same vanilla entries, without forcing Items from an egg constructor.
        if (class_1802.field_8162 == null) throw new IllegalStateException("Items not initialized");
        return class_1826.field_8914;
    }

    static class_1299 type(class_1799 stack) {
        var data = (class_11580) stack.method_58694(class_9334.field_49609);
        return data == null ? null : (class_1299) data.method_72530();
    }

    static class_7699 features(class_1826 egg) {
        var data = (class_11580) egg.method_57347().method_58694(class_9334.field_49609);
        var type = data == null ? null : (class_1299) data.method_72530();
        var flags = type == null ? null : type.method_45322();
        return flags == null ? class_7699.method_45397() : flags;
    }

    static Map values(class_2487 tag) {
        return tag.field_11515 == null ? Map.of() : tag.field_11515;
    }

    static class_2487 copy(class_2487 tag) {
        Map<String, Object> result = new HashMap<>();
        values(tag).forEach((key, value) -> {
            // Primitive setters in this tree store immutable boxed values. Never silently
            // alias a mutable tag if its shadow does not yet implement Tag.copy().
            Object next;
            if (value instanceof class_2487 compound) next = copy(compound);
            else if (value instanceof class_2520 element) next = Objects.requireNonNull(element.method_10707());
            else if (value instanceof String || value instanceof Number || value instanceof Boolean) next = value;
            else throw new IllegalArgumentException("Unsupported compound value for " + key);
            result.put((String) key, next);
        });
        return new class_2487(result);
    }

    static class_2487 stripId(class_2487 tag) {
        if (!tag.method_10545("id")) return tag;
        var copy = copy(tag);
        copy.field_11515.remove("id");
        return copy;
    }
}
