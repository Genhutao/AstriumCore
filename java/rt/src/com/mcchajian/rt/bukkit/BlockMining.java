package com.mcchajian.rt.bukkit;

import java.util.Objects;

import org.bukkit.Material;
import org.bukkit.attribute.Attribute;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.potion.PotionEffectType;

import com.mcchajian.rt.inventory.BlockHarvest;

/** Bukkit views of the same tool rules used by native break progress and drop gating. */
public final class BlockMining {
    private BlockMining() {}

    static boolean preferred(Material block, ItemStack tool) {
        return BlockHarvest.isCorrectTool(block, BlockHarvest.heldOf(tool));
    }

    static float destroySpeed(Material block, ItemStack tool, boolean enchantments) {
        Objects.requireNonNull(tool, "tool");
        float speed = BlockHarvest.miningSpeed(block, BlockHarvest.heldOf(tool));
        return speed > 1f && enchantments ? speed + efficiency(tool, 0.0) : speed;
    }

    private static float efficiency(ItemStack tool, double base) {
        int level = tool != null && tool.hasItemMeta() ? tool.getEnchantmentLevel(Enchantment.EFFICIENCY) : 0;
        double bonus = level > 0 ? (double) level * level + 1 : 0;
        return (float) Math.clamp(base + bonus, 0.0, 1024.0);
    }

    private static int level(Player player, PotionEffectType type) {
        var effect = player.getPotionEffect(type);
        return effect == null ? 0 : effect.getAmplifier() + 1;
    }

    private static double attribute(Player player, Attribute type, double fallback) {
        if (player instanceof McPlayer local) return local.miningAttribute(type);
        var value = player.getAttribute(type);
        return value == null ? fallback : value.getValue();
    }

    static boolean water(int state) {
        return state >= 0 && state < com.mcchajian.rt.BlockRegistry.STATE_COUNT && BlockShapes.fluid(state) == 1;
    }

    static boolean eyeInWater(int state, int above, double eyeY) {
        if (!water(state)) return false;
        // Same fluid above fills the column even for a flowing state whose
        // ray trace shape does not expand. Fluid height is local to the block.
        if (water(above)) return true;
        float height = (float) BlockShapes.at(state, BlockShapes.FLUID, 0, 0).surfaceY();
        return (int) Math.floor(eyeY) + height > eyeY;
    }

    /** The network thread supplies the two states from its own dimension's store. */
    public static int expectedTicks(int state, McPlayer player, boolean ground, double eyeY,
                                    int eyeState, int aboveState) {
        Material material = com.mcchajian.rt.BlockRegistry.materialOfState(state);
        float progress = progress(material, player, ground, eyeInWater(eyeState, aboveState, eyeY));
        return BlockHarvest.ticksForProgress(progress);
    }

    /** Fraction broken in one tick. Hardness by itself is neither the speed nor the progress. */
    static float progress(Material block, Player player) {
        if (player == null) throw new IllegalArgumentException("Player is required");
        return progress(block, player, player.isOnGround(), player.isUnderWater());
    }

    private static float progress(Material block, Player player, boolean ground, boolean underwater) {
        float hardness = BlockHarvest.hardness(block);
        if (hardness < 0) return 0f;
        ItemStack tool = player.getInventory().getItemInMainHand();
        var held = BlockHarvest.heldOf(tool);
        float speed = BlockHarvest.miningSpeed(block, held);
        if (speed > 1f) speed += efficiency(tool, attribute(player, Attribute.MINING_EFFICIENCY, 0));
        int haste = Math.max(level(player, PotionEffectType.HASTE), level(player, PotionEffectType.CONDUIT_POWER));
        if (haste > 0) speed *= 1f + 0.2f * haste;
        int fatigue = level(player, PotionEffectType.MINING_FATIGUE);
        if (fatigue > 0) {
            speed *= switch (fatigue) {
                case 1 -> 0.3f;
                case 2 -> 0.09f;
                case 3 -> 0.0027f;
                default -> 0.00081f;
            };
        }
        speed *= (float) attribute(player, Attribute.BLOCK_BREAK_SPEED, 1);
        if (underwater) {
            double submerged = attribute(player, Attribute.SUBMERGED_MINING_SPEED, 0.2);
            ItemStack helmet = player.getInventory().getHelmet();
            if (helmet != null && helmet.hasItemMeta() && helmet.getEnchantmentLevel(Enchantment.AQUA_AFFINITY) > 0) {
                submerged = Math.min(20, submerged * 5);
            }
            speed *= (float) submerged;
        }
        if (!ground) speed /= 5;
        return speed / hardness / (BlockHarvest.isCorrectTool(block, held) ? 30f : 100f);
    }
}
