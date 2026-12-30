package com.mcchajian.rt.inventory;

import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;
import org.bukkit.potion.PotionType;

/** Build and identify only registered water potions via the live slot component codec. */
public final class WaterBottles {
    private WaterBottles() {}

    public static ItemStack filled() {
        var bottle = new ItemStack(Material.POTION);
        var meta = new ItemMetaImpl();
        meta.potionContents = new BasePotionContents(PotionType.WATER);
        if (!bottle.setItemMeta(meta)) throw new IllegalStateException("Cannot encode water potion");
        return bottle;
    }

    public static boolean isWater(ItemStack bottle) {
        return bottle != null && bottle.getType() == Material.POTION
                && bottle.getItemMeta() instanceof ItemMetaImpl meta
                && meta.potionContents != null && meta.potionContents.potion() == PotionType.WATER;
    }
}
