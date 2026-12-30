package com.mcchajian.rt.inventory;

import io.papermc.paper.datacomponent.DataComponentTypes;
import io.papermc.paper.datacomponent.item.ItemEnchantments;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.Map;
import org.bukkit.Material;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.EnchantmentStorageMeta;

/** Exercises the public Bukkit view, disk/wire conversions and both repair menus without a JVM host. */
public final class GrindstoneRulesSelfTest {
    private static int checks;

    private GrindstoneRulesSelfTest() {}

    private static void check(boolean ok, String label) {
        if (!ok) throw new AssertionError(label);
        ++checks;
    }

    private record Preview(ItemStack stack, int cost, int used) {}

    private static int id(ItemStack item) {
        return item == null ? 0 : ItemRegistryIds.idOf(item.getType());
    }

    private static byte[] payload(ItemStack item) {
        return item == null ? null : ContainerStackCodec.encodeDiskStack(item);
    }

    private static Preview evaluate(ItemStack a, ItemStack b, boolean anvil, String rename) {
        int count = b == null ? 0 : b.getAmount();
        byte[] bytes = anvil
                ? InventoryBridge.anvilEvaluate(id(a), payload(a), id(b), payload(b), count, rename, rename != null, false)
                : InventoryBridge.grindstoneEvaluate(id(a), payload(a), id(b), payload(b), count);
        if (bytes == null || bytes.length < 13) throw new AssertionError("invalid preview header");
        final var data = ByteBuffer.wrap(bytes);
        int id = data.getInt(), cost = data.getInt(), used = data.getInt(), flags = data.get();
        if (id == 0) {
            check(cost == -1 && used == 0 && data.remaining() == 0, "empty preview is free");
            return new Preview(null, cost, used);
        }
        final String key = ItemRegistryIds.nameOf(id).toLowerCase(java.util.Locale.ROOT);
        final var item = ContainerStackCodec.decodeDiskStack(key, (flags & 2) == 0 ? 1 : 2,
                Arrays.copyOfRange(bytes, 13, bytes.length));
        return new Preview(item, cost, used);
    }

    private static Preview grind(ItemStack a, ItemStack b) {
        return evaluate(a, b, false, null);
    }

    private static ItemStack sword(int damage) {
        var item = new ItemStack(Material.DIAMOND_SWORD);
        item.setDurability((short) damage);
        return item;
    }

    private static int penalty(ItemStack item) {
        return ((ItemMetaImpl) item.getItemMeta()).getRepairCost();
    }

    public static void main(String[] args) {
        final var sharp = Enchantment.SHARPNESS;
        final var curse = Enchantment.VANISHING_CURSE;
        var book = new ItemStack(Material.ENCHANTED_BOOK);
        check(book.editMeta(EnchantmentStorageMeta.class, m -> m.addStoredEnchant(sharp, 2, false)),
                "storage meta available");
        check(!new ItemStack(Material.BOOK).editMeta(EnchantmentStorageMeta.class, m -> {}),
                "regular book has no storage view");
        var meta = (EnchantmentStorageMeta) book.getItemMeta();
        check(!meta.addStoredEnchant(sharp, 2, false) && !meta.addStoredEnchant(sharp, 6, false),
                "unchanged and unsafe levels");
        check(meta.hasConflictingStoredEnchant(Enchantment.SMITE)
                && !meta.hasConflictingStoredEnchant(Enchantment.UNBREAKING), "exclusive set");
        check(sharp.canEnchantItem(sword(0)) && !sharp.canEnchantItem(new ItemStack(Material.DIRT)),
                "supported items");
        var copy = meta.clone();
        check(copy.removeStoredEnchant(sharp) && meta.hasStoredEnchant(sharp), "independent clone");
        check(book.getEnchantments().isEmpty() && book.getData(DataComponentTypes.STORED_ENCHANTMENTS)
                .enchantments().equals(Map.of(sharp, 2)), "stored enchantments are inactive");
        check(ItemStack.deserialize(book.serialize()).isSimilar(book), "serialized map");
        var wire = book.componentPatchBytes();
        check(Arrays.equals(wire, new byte[] {1, 0, 41, 1, 33, 2}), "exact 774 stored patch");
        check(Arrays.equals(wire, ContainerStackCodec.decodeDiskStack("enchanted_book", 1,
                payload(book)).componentPatchBytes()), "disk and network round trip");
        var named = book.clone();
        named.editMeta(m -> m.setDisplayName("Old Knowledge"));
        var plain = grind(null, named);
        check(plain.stack.getType() == Material.BOOK && plain.cost == 12 && plain.used == 1,
                "right slot stored sharpness II -> book, minimum cost 12");
        check("Old Knowledge".equals(plain.stack.getItemMeta().getDisplayName()), "book custom name");
        check(!((ItemMetaImpl) plain.stack.getItemMeta()).hasRepairCost(), "no prior work on a plain book");
        var builder = ItemEnchantments.itemEnchantments().add(curse, 1).add(sharp, 2);
        book.setData(DataComponentTypes.STORED_ENCHANTMENTS, builder);
        builder.add(Enchantment.MENDING, 1);
        check(book.getData(DataComponentTypes.STORED_ENCHANTMENTS).enchantments().size() == 2,
                "builder snapshots are immutable");
        var cursed = grind(book, null);
        check(cursed.stack.getType() == Material.ENCHANTED_BOOK && penalty(cursed.stack) == 1
                && cursed.cost == 12 && cursed.used == 0, "curse survives and sets penalty");
        check(((EnchantmentStorageMeta) cursed.stack.getItemMeta()).getStoredEnchants().equals(Map.of(curse, 1)),
                "only the stored curse survives");
        check(grind(cursed.stack, null).cost == 0, "curses cannot farm XP");
        check(grind(null, null).stack == null && grind(sword(400), null).stack == null,
                "empty or one unenchanted input");
        check(grind(sword(100), new ItemStack(Material.IRON_SWORD)).stack == null,
                "cannot combine different tools");
        check(grind(book, book).stack == null, "cannot duplicate unstackable books");
        var a = sword(1350);
        var b = sword(1450);
        a.addUnsafeEnchantment(sharp, 2);
        a.addUnsafeEnchantment(curse, 1);
        b.addUnsafeEnchantment(Enchantment.BINDING_CURSE, 1);
        b.addUnsafeEnchantment(Enchantment.UNBREAKING, 1);
        a.editMeta(m -> {
            m.setDisplayName("Keepsake");
            ((ItemMetaImpl) m).setRepairCost(31);
        });
        var repaired = grind(a, b);
        check(repaired.stack.getDurability() == 1161 && repaired.used == 1, "five percent durability bonus");
        check(repaired.cost == 17 && penalty(repaired.stack) == 3, "XP from both inputs, two curses");
        check(repaired.stack.getEnchantments().equals(Map.of(curse, 1, Enchantment.BINDING_CURSE, 1))
                && "Keepsake".equals(repaired.stack.getItemMeta().getDisplayName()), "curse merge and name");
        check(penalty(a) == 31 && a.getDurability() == 1350 && b.getDurability() == 1450,
                "preview leaves inputs untouched");
        var stackable = new ItemStack(Material.STONE);
        stackable.addUnsafeEnchantment(sharp, 1);
        var pair = grind(stackable, stackable.clone());
        check(pair.stack.getAmount() == 2 && pair.stack.getEnchantments().isEmpty() && pair.cost == 2,
                "two matching stackable items yield two");
        var other = stackable.clone();
        other.editMeta(m -> m.setDisplayName("different"));
        check(grind(stackable, other).stack == null, "unequal components");
        other.setAmount(2);
        check(grind(stackable, other).stack == null, "reject input stack");
        var upgraded = evaluate(sword(100), book, true, null);
        check(upgraded.stack.getEnchantmentLevel(sharp) == 2 && penalty(upgraded.stack) == 1,
                "anvil transfers stored enchantments");
        var next = evaluate(upgraded.stack, new ItemStack(Material.DIAMOND), true, null);
        check(next.cost == 2 && penalty(next.stack) == 3, "prior work penalty increases");
        var renamed = evaluate(next.stack, null, true, "Test");
        check(renamed.cost == 4 && penalty(renamed.stack) == 3, "name-only operation keeps prior work");
        var expensive = sword(500);
        expensive.setData(DataComponentTypes.REPAIR_COST, Integer.MAX_VALUE);
        check(evaluate(expensive, new ItemStack(Material.DIAMOND), true, null).stack == null,
                "repair penalty never wraps around");
        check(evaluate(expensive, null, true, "Test").cost == 39, "name-only price cap");
        System.out.println("[grindstone-selftest] PASS " + checks + "/" + checks);
    }
}
