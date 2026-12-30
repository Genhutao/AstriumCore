package com.mcchajian.rt.bukkit;

import com.mcchajian.rt.inventory.PlayerInventoryImpl;
import java.util.List;
import java.util.Map;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityDamageEvent.DamageModifier;
import java.util.Random;
import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;

/** Run against the packaged runtime. Expected costs are accumulated independently. */
public final class ExperiencePointsSelfTest {
    private static void check(boolean condition, Object context) {
        if (!condition) throw new AssertionError(context);
    }

    private static void points(int value) {
        final ExperiencePoints got = ExperiencePoints.fromPoints(value);
        check(got.total() == value && got.level() >= 0 && got.progress() >= 0f && got.progress() < 1f, got);
        check(ExperiencePoints.total(got.level(), got.progress()) == value, got);
        final ExperiencePoints empty = ExperiencePoints.add(got.level(), got.progress(), got.total(), -value);
        check(empty.equals(new ExperiencePoints(0, 0f, 0)), empty);
    }

    private static void damageModifiers() {
        final Map<DamageModifier, java.util.function.Function<Double, Double>> functions = Map.of(
                DamageModifier.BASE, amount -> 0.0,
                DamageModifier.ARMOR, amount -> -amount / 4,
                DamageModifier.RESISTANCE, amount -> -amount / 2);
        final var event = new EntityDamageEvent(null, EntityDamageEvent.DamageCause.CUSTOM,
                Map.of(DamageModifier.BASE, 16.0, DamageModifier.ARMOR, -4.0,
                        DamageModifier.RESISTANCE, -6.0), functions);
        check(event.getFinalDamage() == 6 && !event.isApplicable(DamageModifier.MAGIC), "final damage");
        event.setDamage(DamageModifier.ARMOR, -3);
        event.setDamage(8);
        check(event.getDamage() == 8 && event.getDamage(DamageModifier.ARMOR) == -1
                && event.getDamage(DamageModifier.RESISTANCE) == -3
                && event.getOriginalDamage(DamageModifier.ARMOR) == -4
                && event.getOriginalDamage(DamageModifier.BASE) == 16
                && event.getFinalDamage() == 4, "damage recalculation");
        try {
            event.setDamage(DamageModifier.MAGIC, -1);
            throw new AssertionError("unsupported modifier");
        } catch (UnsupportedOperationException expected) { }
        System.out.println("PASS Bukkit modifier evaluation, original values and plugin edits");
    }

    private static void leatherArmor() {
        final var armor = new PlayerInventoryImpl(null);
        armor.setVerifiedItem(0, new ItemStack(Material.LEATHER_BOOTS));
        armor.setVerifiedItem(40, new ItemStack(Material.LEATHER_HELMET));
        check(!armor.hasFreezeProtection(), "holding armor is not wearing it");
        int slot = 36;
        for (Material type : List.of(Material.LEATHER_BOOTS, Material.LEATHER_LEGGINGS,
                Material.LEATHER_CHESTPLATE, Material.LEATHER_HELMET)) {
            final ItemStack leather = new ItemStack(type);
            leather.setDurability((short) 7);
            armor.setVerifiedItem(slot, leather);
            check(armor.hasFreezeProtection() && armor.isContainerItemReliable(slot), "worn " + type);
            armor.setVerifiedItem(slot++, new ItemStack(Material.IRON_BOOTS));
            check(!armor.hasFreezeProtection(), "iron armor");
        }
        check(armor.setLoadedItem(38, Material.LEATHER_CHESTPLATE, 1, false), "opaque leather setup");
        check(armor.hasFreezeProtection() && !armor.isContainerItemReliable(38), "opaque leather armor");
        System.out.println("PASS leather protection checks armor only, preserving slot metadata and ownership");
    }

    public static void main(String[] args) {
        leatherArmor();
        damageModifiers();
        long threshold = 0;
        int level = 0;
        while (threshold <= Integer.MAX_VALUE) {
            final int v = (int) threshold;
            final var actual = ExperiencePoints.fromPoints(v);
            check(actual.level() == level && actual.progress() == 0f, actual);
            if (v != 0) {
                final var up = ExperiencePoints.fromPoints(v - 1);
                check(ExperiencePoints.add(up.level(), up.progress(), v - 1, 1).equals(actual), up);
                points(v - 1);
            }
            points(v);
            if (v != Integer.MAX_VALUE) points(v + 1);
            final long cost = level >= 30 ? 112L + (level - 30L) * 9L
                    : level >= 15 ? 37L + (level - 15L) * 5L : 7L + 2L * level;
            check(ExperiencePoints.next(level) == cost, level);
            threshold += cost;
            level++;
        }
        final var rng = new Random(236);
        for (int i = 0; i < 100_000; i++) points(rng.nextInt(Integer.MAX_VALUE));
        points(Integer.MAX_VALUE);
        final var large = ExperiencePoints.add(Integer.MAX_VALUE, 0f, Integer.MAX_VALUE, Integer.MAX_VALUE);
        check(large.level() == Integer.MAX_VALUE && large.total() == Integer.MAX_VALUE, large);
        final int cap = (int) ((Integer.MAX_VALUE + 158L) / 9);
        for (int i = cap - 1; i <= cap + 1; ++i) {
            final var plus = ExperiencePoints.add(i, 0f, 0, ExperiencePoints.next(i));
            check(plus.level() == i + 1 && plus.progress() == 0f, plus);
        }
        final var award = ExperiencePoints.add(3, 0f, 41, 2);
        check(award.level() == 3 && award.total() == 43 && award.progress() == 2f / 13f, award);
        final var fractional = ExperiencePoints.add(0, 0.5f, 5, 4);
        check(fractional.level() == 1 && Math.abs(fractional.progress() - 0.5f / 9f) < 1e-6, fractional);
        final var under = ExperiencePoints.add(3, 0f, 1000, -28);
        check(under.equals(new ExperiencePoints(0, 0f, 0)), under);
        System.out.println("PASS XP " + level + " level boundaries, 100000 random totals, saturation and fractional bars");
        final var inv = new PlayerInventoryImpl(null);
        check(inv.setLoadedOpaqueItem(0, "custom:legacy", null, 2), "opaque setup");
        inv.setVerifiedItem(1, new ItemStack(Material.APPLE, 4));
        inv.setVerifiedItem(2, new ItemStack(Material.APPLE, 4));
        final var before = inv.deathSnapshot();
        check(before[0] == null && before[2].getAmount() == 4, "snapshot");
        before[2].setAmount(7);
        check(inv.deathSnapshot()[2].getAmount() == 4, "snapshot alias");
        inv.clearForDeath(List.of(before[1], new ItemStack(Material.DIAMOND, 2)));
        check(inv.getSavedItem(0).id().equals("custom:legacy") && inv.getSavedItem(0).count() == 2, "opaque lost");
        check(inv.deathSnapshot()[1].getAmount() == 4 && inv.deathSnapshot()[2].getType() == Material.DIAMOND, "keep");
        System.out.println("PASS death inventory cloning, duplicate selection and opaque slot retention");
    }
}
