package net.minecraft;

import java.util.List;
import java.util.Objects;
import java.util.function.Predicate;

/** Intermediary ItemStack operations. The item and its component prototype survive
 * setCount(0). Empty views expose AIR and DataComponentMap.EMPTY, not the original. */
final class ShadowStacks {
    private ShadowStacks() {}

    static void initItem(class_1792 item, class_1792.class_1793 props) {
        class_2960 model = props.method_63691();
        class_9323 base = model == null ? validate(props.field_49265.method_57838())
                : props.method_58406(class_2561.method_43471(props.method_63689()), model);
        item.setField_49263(item.field_49263 = base);
    }

    static class_9323 validate(class_9323 map) {
        if (map.method_57832(class_9334.field_49629) && (Integer)map.method_58695(class_9334.field_50071, 1) > 1) {
            throw new IllegalStateException("Item cannot have both durability and be stackable");
        }
        return map;
    }

    static void init(class_1799 stack, Object src, int count, Object components) {
        if (src instanceof class_6880 holder) src = Objects.requireNonNull(holder.comp_349());
        class_1792 item = src == null ? null : Objects.requireNonNull(((class_1935)src).method_8389());
        class_9335 map;
        if (components instanceof class_9335 patched) {
            map = patched;
        } else {
            class_9323 base = item == null ? class_9323.field_49584 : item.method_57347();
            map = components == null ? new class_9335(base) : class_9335.method_57935(base, (class_9326)components);
        }
        stack.setField_8038(stack.field_8038 = item);
        stack.setField_8031(stack.field_8031 = count);
        stack.setField_49270(stack.field_49270 = map);
    }

    static class_1799 copy(class_1799 stack, int count) {
        if (stack.method_7960()) return class_1799.field_8037;
        var result = new class_1799(stack.method_7909(), count, stack.field_49270.method_57941());
        result.method_7912(stack.method_7965());
        return result;
    }

    static class_1799 transmute(class_1799 stack, class_1935 replacement, int count) {
        if (stack.method_7960()) return class_1799.field_8037;
        var base = replacement.method_8389().method_57347();
        return new class_1799(replacement, count, class_9335.method_57935(base, stack.method_57380()));
    }

    static boolean matchesIgnoring(class_1799 a, class_1799 b, Predicate<class_9331> ignore) {
        if (a == b) return true;
        if (a.method_7947() != b.method_7947() || !class_1799.method_7984(a, b)) return false;
        if (a.method_7960() && b.method_7960()) return true;
        if (a.field_49270.method_57835() != b.field_49270.method_57835()) return false;
        for (Object k : a.field_49270.method_57831()) {
            class_9331 type = (class_9331)k;
            Object x = a.method_58694(type), y = b.method_58694(type);
            if (x == null || y == null || (!x.equals(y) && !ignore.test(type))) return false;
        }
        return true;
    }

    static int hashList(List<class_1799> stacks) {
        int h = 0;
        for (var stack : stacks) h = h * 31 + class_1799.method_57355(stack);
        return h;
    }
}
