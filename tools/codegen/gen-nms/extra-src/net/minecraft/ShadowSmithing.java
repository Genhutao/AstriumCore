package net.minecraft;

import java.util.Arrays;
import java.util.List;

/** 1.21.11 slot hints for both built-in template factories; labels use the actual Component API. */
final class ShadowSmithing {
    private ShadowSmithing() {}

    private static List<class_2960> slots(String... names) {
        return Arrays.stream(names).map(name -> class_2960.method_60656("container/slot/" + name)).toList();
    }
    private static final List<class_2960> ARMOR = slots("helmet", "chestplate", "leggings", "boots");
    private static final List<class_2960> MATERIALS = slots("ingot", "redstone_dust", "lapis_lazuli",
            "quartz", "diamond", "emerald", "amethyst_shard");
    private static final List<class_2960> UPGRADE = slots("helmet", "sword", "chestplate", "pickaxe",
            "leggings", "axe", "boots", "hoe", "shovel", "nautilus_armor", "spear");
    private static final List<class_2960> INGOT = List.of(MATERIALS.getFirst());

    static class_8052 template(class_1792.class_1793 properties, boolean upgrade) {
        String key = "item.minecraft.smithing_template." + (upgrade ? "netherite_upgrade." : "armor_trim.");
        return new class_8052(
                class_2561.method_43471(key + "applies_to").method_27692(class_124.field_1078),
                class_2561.method_43471(key + "ingredients").method_27692(class_124.field_1078),
                class_2561.method_43471(key + "base_slot_description"),
                class_2561.method_43471(key + "additions_slot_description"),
                upgrade ? UPGRADE : ARMOR, upgrade ? INGOT : MATERIALS, properties);
    }
}
