package com.mcchajian.rt.bukkit;

import com.mcchajian.rt.bukkit.PlayerBlockItems.Exchange;
import com.mcchajian.rt.inventory.WaterBottles;
import org.bukkit.Material;
import org.bukkit.Sound;
import org.bukkit.block.data.BlockData;
import org.bukkit.block.data.Levelled;
import org.bukkit.event.block.CauldronLevelChangeEvent.ChangeReason;
import org.bukkit.inventory.ItemStack;

/** Choose an exchange from the prior cauldron fill and the actual hand item. */
final class PlayerCauldrons {
    private PlayerCauldrons() {}

    private static int state(Material material, int level) {
        if (level == 0) return BukkitBridge.stateOfMaterial(Material.CAULDRON);
        var data = material.createBlockData();
        if (data instanceof Levelled layered) layered.setLevel(level);
        return BukkitBridge.stateOfData(data);
    }

    static boolean cauldron(Material type) {
        return type == Material.CAULDRON || type == Material.WATER_CAULDRON ||
                type == Material.LAVA_CAULDRON || type == Material.POWDER_SNOW_CAULDRON;
    }

    static Exchange resolve(BlockData old, ItemStack item) {
        var type = old.getMaterial();
        if (!cauldron(type)) return null;
        int level = old instanceof Levelled layered ? layered.getLevel() : type == Material.CAULDRON ? 0 : 3;
        return switch (item.getType()) {
            case BUCKET -> level != 3 ? null : new Exchange(ChangeReason.BUCKET_FILL, state(type, 0),
                    new ItemStack(type == Material.WATER_CAULDRON ? Material.WATER_BUCKET :
                            type == Material.LAVA_CAULDRON ? Material.LAVA_BUCKET : Material.POWDER_SNOW_BUCKET),
                    type == Material.WATER_CAULDRON ? Sound.ITEM_BUCKET_FILL :
                            type == Material.LAVA_CAULDRON ? Sound.ITEM_BUCKET_FILL_LAVA : Sound.ITEM_BUCKET_FILL_POWDER_SNOW);
            case WATER_BUCKET -> new Exchange(ChangeReason.BUCKET_EMPTY, state(Material.WATER_CAULDRON, 3),
                    new ItemStack(Material.BUCKET), Sound.ITEM_BUCKET_EMPTY);
            case LAVA_BUCKET -> new Exchange(ChangeReason.BUCKET_EMPTY, state(Material.LAVA_CAULDRON, 3),
                    new ItemStack(Material.BUCKET), Sound.ITEM_BUCKET_EMPTY_LAVA);
            case POWDER_SNOW_BUCKET -> new Exchange(ChangeReason.BUCKET_EMPTY, state(Material.POWDER_SNOW_CAULDRON, 3),
                    new ItemStack(Material.BUCKET), Sound.ITEM_BUCKET_EMPTY_POWDER_SNOW);
            case GLASS_BOTTLE -> type != Material.WATER_CAULDRON ? null :
                    new Exchange(ChangeReason.BOTTLE_FILL, state(type, level - 1),
                            WaterBottles.filled(), Sound.ITEM_BOTTLE_FILL);
            case POTION -> level >= 3 || (type != Material.CAULDRON && type != Material.WATER_CAULDRON)
                    || !WaterBottles.isWater(item) ? null :
                    new Exchange(ChangeReason.BOTTLE_EMPTY, state(Material.WATER_CAULDRON, level + 1),
                            new ItemStack(Material.GLASS_BOTTLE), Sound.ITEM_BOTTLE_EMPTY);
            default -> null;
        };
    }
}
