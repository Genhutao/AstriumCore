package com.mcchajian.rt.bukkit;

import org.bukkit.entity.EntityType;
import org.bukkit.potion.PotionEffectType;

public final class SkeletonArrowTest {
    private static void check(boolean condition, String name) {
        if (!condition) throw new AssertionError(name);
    }

    public static void main(String[] args) {
        var types = new EntityType[] {EntityType.SKELETON, EntityType.STRAY, EntityType.BOGGED, EntityType.PARCHED};
        var effects = new PotionEffectType[] {null, PotionEffectType.SLOWNESS, PotionEffectType.POISON, PotionEffectType.WEAKNESS};
        int[] rgb = {0, 9154528, 8889187, 4738376};
        for (int i = 0; i < types.length; ++i) {
            check(SkeletonArrows.kind(types[i]) == i, "kind " + i);
            long flags = ((long)i << 32) | ProjectileView.MOB_SHOT | ProjectileView.FIRE | (127 << 9);
            check(ProjectileView.tippedEffect(flags) == i, "mob " + i);
            check(ProjectileView.tippedEffect(flags & ~ProjectileView.MOB_SHOT) == 0, "player " + i);
            check(ProjectileView.tippedEffect(flags | ProjectileView.SPECTRAL) == 0, "spectral " + i);
            check(ProjectileView.tippedEffect(flags | ProjectileView.PEARL) == 0, "pearl " + i);
            var effect = SkeletonArrows.effect(i);
            if (i == 0) {
                check(effect == null, "ordinary");
                continue;
            }
            check(effect.getType() == effects[i] && effect.getAmplifier() == 0 &&
                    effect.getType().getColor().asRGB() == rgb[i] &&
                    effect.getDuration() == (i == 2 ? 100 : 600), "effect " + i);
        }
        check(SkeletonArrows.kind(EntityType.WITHER_SKELETON) == -1 &&
                SkeletonArrows.kind(EntityType.PLAYER) == -1 && SkeletonArrows.effect(4) == null,
                "unsupported kind");
        check(SkeletonArrows.validShot(-200, 65, 12, -1.9, .25, 0, 2), "valid");
        check(SkeletonArrows.validShot(30_000_000, -2048, -30_000_000, 16, -16, 0, 1_000_000) &&
                SkeletonArrows.validShot(1, 2048, 1, 0, 0, 0, 0) &&
                !SkeletonArrows.validShot(1, 2048.01, 1, 1, 1, 1, 1) &&
                !SkeletonArrows.validShot(1, -2048.01, 1, 1, 1, 1, 1), "native limits");
        check(!SkeletonArrows.validShot(Double.NaN, 1, 1, 1, 1, 1, 1) &&
                !SkeletonArrows.validShot(1, 1, 1, 17, 1, 1, 1) &&
                !SkeletonArrows.validShot(1, 1, 1, 1, 1, 1, Double.NEGATIVE_INFINITY), "nonfinite");
        System.out.println("Skeleton arrow types, duration, RGB, packed flags and bounds passed");
    }
}
