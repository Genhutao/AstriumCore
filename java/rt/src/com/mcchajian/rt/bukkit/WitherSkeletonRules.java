package com.mcchajian.rt.bukkit;

import com.mcchajian.rt.entity.MobPotionEffects;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ThreadLocalRandom;
import java.util.random.RandomGenerator;
import org.bukkit.Material;
import org.bukkit.event.entity.EntityPotionEffectEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;

/** Melee and missing-table defaults for the Nether fortress swordsman. */
final class WitherSkeletonRules {
    private WitherSkeletonRules() {}

    static void onStrike(McPlayer player) {
        if (!player.isValid() || player.isDead()) return;
        PotionEffect before = player.getPotionEffect(PotionEffectType.WITHER);
        if (before != null && (before.isInfinite() || before.getAmplifier() > 0 || before.getDuration() >= 200))
            return;
        MobPotionEffects.give(player, new PotionEffect(PotionEffectType.WITHER, 200, 0),
                EntityPotionEffectEvent.Cause.ATTACK);
    }

    // Data packs take precedence, including intentionally empty tables. Split
    // command-level Looting bonuses so a large roll is never an illegal stack.
    static List<ItemStack> fallback(boolean playerKill, int looting) {
        return fallback(playerKill, looting, ThreadLocalRandom.current());
    }

    static List<ItemStack> fallback(boolean playerKill, int looting, RandomGenerator random) {
        int level = playerKill ? Math.clamp(looting, 0, 255) : 0;
        List<ItemStack> out = new ArrayList<>(3);
        add(out, Material.COAL, Math.max(0, random.nextInt(-1, 2)), level, random);
        add(out, Material.BONE, random.nextInt(3), level, random);
        if (playerKill && random.nextDouble() < .025 + .01 * level)
            out.add(new ItemStack(Material.WITHER_SKELETON_SKULL));
        return out;
    }

    private static void add(List<ItemStack> out, Material item, int count, int level, RandomGenerator random) {
        if (level != 0) count += Math.round(level * random.nextFloat());
        for (; count > 0; count -= 64) out.add(new ItemStack(item, Math.min(count, 64)));
    }
}
