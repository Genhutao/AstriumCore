package net.minecraft;

import com.mojang.serialization.Codec;
import it.unimi.dsi.fastutil.objects.Object2ObjectArrayMap;
import it.unimi.dsi.fastutil.objects.Object2ObjectOpenHashMap;
import java.util.Map;

/** 1.21.11 CauldronInteraction map identities. Independent of generated field order. */
final class ShadowCauldrons {
    static final Map<String, class_5620.class_8821> BY_NAME = new Object2ObjectArrayMap<>();
    static final Codec<class_5620.class_8821> CODEC = Codec.stringResolver(
            class_5620.class_8821::comp_1981, BY_NAME::get);
    static final class_5620.class_8821 EMPTY = register("empty");
    static final class_5620.class_8821 WATER = register("water");
    static final class_5620.class_8821 LAVA = register("lava");
    static final class_5620.class_8821 POWDER_SNOW = register("powder_snow");

    static class_5620.class_8821 register(String name) {
        var map = new Object2ObjectOpenHashMap<class_1792, class_5620>();
        map.defaultReturnValue((state, level, pos, player, hand, stack) -> class_1269.field_52423);
        var result = new class_5620.class_8821(name, map);
        BY_NAME.put(name, result);
        return result;
    }

    private ShadowCauldrons() {}
}
