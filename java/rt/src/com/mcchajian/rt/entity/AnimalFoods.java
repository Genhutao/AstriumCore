package com.mcchajian.rt.entity;

import com.mcchajian.rt.command.RegistryTags;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.Locale;
import org.bukkit.Material;
import org.bukkit.entity.EntityType;
import org.bukkit.inventory.ItemStack;

/** Feeding support mirrors the native mob_breeding.h admission list. */
final class AnimalFoods {
    private AnimalFoods() {}

    private static final EnumMap<EntityType, EnumSet<Material>> FOODS = new EnumMap<>(EntityType.class);

    static {
        for (EntityType type : EnumSet.of(EntityType.ARMADILLO, EntityType.BEE, EntityType.CAMEL,
                EntityType.CHICKEN, EntityType.COW, EntityType.FOX, EntityType.GOAT, EntityType.OCELOT,
                EntityType.PIG, EntityType.RABBIT, EntityType.SHEEP, EntityType.STRIDER)) {
            String tag = type.getKey() + "_food";
            var items = EnumSet.noneOf(Material.class);
            for (String id : RegistryTags.builtinItems(tag)) {
                items.add(Material.valueOf(id.substring("minecraft:".length()).toUpperCase(Locale.ROOT)));
            }
            if (items.isEmpty()) throw new IllegalStateException("Missing animal food tag " + tag);
            FOODS.put(type, items);
        }
        FOODS.put(EntityType.MOOSHROOM, FOODS.get(EntityType.COW));
    }

    static boolean matches(EntityType type, Object value) {
        var items = FOODS.get(type);
        if (items == null) return false;
        if (value instanceof ItemStack stack) {
            return !stack.isEmpty() && items.contains(stack.getType());
        }
        return value instanceof Material material && items.contains(material);
    }
}
