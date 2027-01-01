package com.mcchajian.rt.inventory;

import java.util.Arrays;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;

public final class MobHeadSlotTest {
    private static final NamespacedKey MARK = new NamespacedKey("probe", "mark");

    private static void check(boolean value, String label) {
        if (!value) throw new AssertionError(label);
    }

    private static void reject(Runnable attempt) {
        try {
            attempt.run();
        } catch (IllegalArgumentException | IllegalStateException | java.io.UncheckedIOException expected) {
            return;
        }
        throw new AssertionError("accepted a malformed or unrepresentable head slot");
    }

    private static ItemStack helmet(int damage, boolean unbreakable, int size) {
        ItemStack item = new ItemStack(Material.IRON_HELMET);
        var meta = (ItemMetaImpl)item.getItemMeta();
        meta.getPersistentDataContainer().set(MARK, PersistentDataType.BYTE_ARRAY, new byte[size]);
        meta.setDamage(damage);
        meta.setUnbreakable(unbreakable);
        check(item.setItemMeta(meta), "meta");
        return item;
    }

    public static void main(String[] args) {
        check(Arrays.equals(MobHeadSlot.encode(null), new byte[]{0}), "null to empty");
        check(MobHeadSlot.decode(new byte[]{0}).isEmpty(), "explicit empty");
        check(MobHeadSlot.decode(null).isEmpty(), "stale view");
        ItemStack stone = new ItemStack(Material.STONE, 64);
        byte[] plain = MobHeadSlot.encode(stone);
        check(Arrays.equals(plain, new byte[]{64, 1, 0, 0}), "vanilla slot");
        check(stone.equals(MobHeadSlot.decode(plain)) && MobHeadSlot.damage(plain) == null, "non-damageable");
        ItemStack fresh = helmet(0, false, 200);
        byte[] mark = MobHeadSlot.encode(fresh);
        int durability = ItemComponentDefaults.maxDamage(Material.IRON_HELMET);
        check(durability > 1, "material defaults");
        for (int i = 1; i < durability; ++i) {
            mark = MobHeadSlot.damage(mark);
            check(MobHeadSlot.decode(mark).equals(helmet(i, false, 200)), "component retention at " + i);
        }
        check(Arrays.equals(MobHeadSlot.damage(mark), new byte[]{0}), "wear to empty");
        check(MobHeadSlot.damage(MobHeadSlot.encode(helmet(22, true, 6))) == null, "unbreakable");
        reject(() -> MobHeadSlot.encode(new ItemStack(Material.IRON_HELMET, 2)));
        reject(() -> MobHeadSlot.encode(new ItemStack(Material.STONE, 65)));
        reject(() -> MobHeadSlot.encode(helmet(-1, false, 0)));
        int overhead = MobHeadSlot.encode(helmet(127, false, 1)).length - 1;
        byte[] full = MobHeadSlot.encode(helmet(127, false, 32768 - overhead));
        check(full.length == 32768 && MobHeadSlot.damage(full) == null, "oversized wear is non-mutating");
        reject(() -> MobHeadSlot.encode(helmet(127, false, 32769 - overhead)));
        reject(() -> MobHeadSlot.encode(helmet(1, false, 32768)));
        reject(() -> MobHeadSlot.decode(new byte[]{0, 1, 0, 0}));
        reject(() -> MobHeadSlot.decode(new byte[]{1, 0, 0, 0}));
        reject(() -> MobHeadSlot.decode(new byte[]{1, 1, 0, 0, 0}));
        reject(() -> MobHeadSlot.decode(new byte[]{1, 1, 1, 0}));
        reject(() -> MobHeadSlot.decode(new byte[]{1, 1, 0}));
        reject(() -> MobHeadSlot.decode(new byte[32769]));
        System.out.println("PASS bounded mob head slot, empty, stack, components, unbreakable and " + durability + " wear steps");
    }
}
