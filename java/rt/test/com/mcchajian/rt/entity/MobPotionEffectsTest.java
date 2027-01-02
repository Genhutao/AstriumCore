package com.mcchajian.rt.entity;

import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;

/** Validate every accepted flag, signed duration and unsigned amplifier without loading a world. */
public final class MobPotionEffectsTest {
    private static int checks;

    private static void check(boolean condition) {
        if (!condition) throw new AssertionError("mob potion check " + checks);
        checks++;
    }

    public static void main(String[] args) {
        int accepted = 0;
        PotionEffectType[] types = PotionEffectType.values();
        for (int id = 0; id < types.length; ++id) {
            var type = types[id];
            if (MobPotionEffects.pack(new PotionEffect(type, 1, 0)) < 0) continue;
            ++accepted;
            for (int duration : new int[]{-1, 1, 9600, 65536, 20_000_000, Integer.MAX_VALUE}) {
                for (int amp : new int[]{0, 5, 127, 128, 255}) {
                    for (int flags = 0; flags <= 7; ++flags) {
                        var value = new PotionEffect(type, duration, amp,
                                (flags & 1) != 0, (flags & 2) != 0, (flags & 4) != 0);
                        long row = MobPotionEffects.pack(value);
                        check(row == ((long)id << 48 | (long)flags << 40 | (long)amp << 32 |
                                Integer.toUnsignedLong(duration)));
                        check(value.equals(MobPotionEffects.unpack(row)));
                    }
                }
            }
        }
        check(accepted == 23);
        check(MobPotionEffects.pack(null) == 0);
        check(MobPotionEffects.unpack(0) == null);
        check(MobPotionEffects.unpack(-1) == null);
        check(MobPotionEffects.unpack((8L << 40) | 1) == null);
        check(MobPotionEffects.unpack(8L << 40).getDuration() == 0);
        check(MobPotionEffects.unpack(Integer.toUnsignedLong(-2)) == null);
        var speed = PotionEffectType.SPEED;
        check(MobPotionEffects.pack(new PotionEffect(speed, 0, 0)) == -1);
        check(MobPotionEffects.pack(new PotionEffect(speed, -2, 0)) == -1);
        check(MobPotionEffects.pack(new PotionEffect(speed, 300, -1)) == -1);
        check(MobPotionEffects.pack(new PotionEffect(speed, 300, 256)) == -1);
        check(MobPotionEffects.pack(new PotionEffect(speed, 300, 3, false, true, true,
                new PotionEffect(speed, 2000, 1))) == -1);
        System.out.println("PASS " + checks + " mob potion codec checks");
    }
}
