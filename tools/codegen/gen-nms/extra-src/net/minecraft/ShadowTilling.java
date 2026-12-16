package net.minecraft;

import com.mojang.datafixers.util.Pair;
import java.util.HashMap;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Predicate;

/** The mutable HoeItem action table is also the backing store of Fabric's TillableBlockRegistry. */
final class ShadowTilling {
    private ShadowTilling() {}

    static Map<class_2248, Pair<Predicate<class_1838>, Consumer<class_1838>>> defaults() {
        Map<class_2248, Pair<Predicate<class_1838>, Consumer<class_1838>>> actions = new HashMap<>();
        Predicate<class_1838> clear = class_1794::method_36987;
        for (class_2248 soil : new class_2248[]{class_2246.field_10219, class_2246.field_10194, class_2246.field_10566}) {
            actions.put(soil, Pair.of(clear, change(class_2246.field_10362.method_9564(), null)));
        }
        actions.put(class_2246.field_10253, Pair.of(clear, change(class_2246.field_10566.method_9564(), null)));
        actions.put(class_2246.field_28685, Pair.of(ctx -> true, change(class_2246.field_10566.method_9564(), class_1802.field_28656)));
        return actions;
    }

    static Consumer<class_1838> change(class_2680 target, class_1935 drop) {
        return ctx -> {
            var level = ctx.method_8045();
            var pos = ctx.method_8037();
            level.method_8652(pos, target, 11);
            level.method_43276(class_5712.field_28733, pos, class_5712.class_7397.method_43286(ctx.method_8036(), target));
            if (drop != null) class_2248.method_36992(level, pos, ctx.method_8038(), new class_1799(drop));
        };
    }
}
