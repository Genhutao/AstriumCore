package com.mcchajian.rt.inventory;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.lang.reflect.Proxy;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.List;
import org.bukkit.Material;
import org.bukkit.entity.HumanEntity;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.Damageable;

/** Tests the storage and private bridge contract without a server or socket. */
public final class EnderChestSelfTest {
    private static int checks;
    private static void check(boolean ok) {
        if (!ok) throw new AssertionError("check " + (checks + 1));
        ++checks;
    }

    private static ItemStack stone(int count) { return new ItemStack(Material.STONE, count); }

    private static HumanEntity owner() {
        return (HumanEntity) Proxy.newProxyInstance(HumanEntity.class.getClassLoader(),
                new Class<?>[] {HumanEntity.class}, (proxy, method, args) -> switch (method.getName()) {
                    case "getWorld" -> null;
                    case "hashCode" -> 1;
                    case "equals" -> proxy == args[0];
                    case "toString" -> "test-owner";
                    default -> throw new AssertionError(method.toString());
                });
    }

    private static byte[] list(Nbt.CompoundTag... values) {
        return Nbt.toNamedBytes(new Nbt.ListTag(Nbt.TAG_COMPOUND, List.of(values)), "EnderItems");
    }

    private static Nbt.CompoundTag row(int index) {
        return new Nbt.CompoundTag().putString("id", "minecraft:stone").putByte("Slot", (byte) index);
    }

    private static byte[] edit(int slot, int amount) throws Exception {
        var bytes = new ByteArrayOutputStream();
        try (var out = new DataOutputStream(bytes)) {
            out.writeByte(slot);
            out.writeByte(amount);
            if (amount != 0) {
                out.writeUTF("minecraft:stone");
                out.writeInt(0);
            }
        }
        return bytes.toByteArray();
    }

    private static void checkCommandEdits(EnderChestInventory protectedChest) throws Exception {
        var chest = new EnderChestInventory(owner());
        check(chest.commandEntries().values().isEmpty());
        check(chest.restore(list(row(1), row(26).putInt("count", 4)), true));
        var live = chest.getItem(1);
        var copy = chest.commandCopy(1);
        copy.setAmount(42);
        var view = chest.commandEntries();
        ((Nbt.CompoundTag) view.values().getFirst()).putInt("count", 61);
        check(live.getAmount() == 1 && chest.commandCopy(1).equals(stone(1)));
        long rev = ByteBuffer.wrap(chest.open(0, 0, 0)).getLong();
        var stack = stone(9);
        chest.replaceCommandSlots(24, 3, List.of(stack, stone(3)));
        stack.setAmount(21);
        check(chest.commandCopy(24).equals(stone(9)) && chest.commandCopy(25).equals(stone(3))
                && chest.commandCopy(26) == null && !chest.commit(rev, edit(1, 0)));
        check(live == chest.getItem(1));
        check(((Nbt.CompoundTag) chest.commandEntries().values().getFirst()).get("count") == null);
        live.setAmount(2);
        check(((Nbt.IntTag) ((Nbt.CompoundTag) chest.commandEntries().values().getFirst()).get("count")).value() == 2);
        byte[] saved = chest.save();
        for (Runnable invalid : List.<Runnable>of(
                () -> chest.replaceCommandSlots(26, 2, List.of(stone(2))),
                () -> chest.replaceCommandSlots(2, Integer.MAX_VALUE, List.of(stone(1))),
                () -> chest.replaceCommandSlots(3, 2, List.of(stone(1), stone(65))))) {
            try {
                invalid.run();
                throw new AssertionError("accepted an invalid command batch");
            } catch (IllegalArgumentException expected) {
                check(Arrays.equals(saved, chest.save()));
            }
        }
        for (Runnable unavailable : List.<Runnable>of(protectedChest::commandEntries,
                () -> protectedChest.commandCopy(1),
                () -> protectedChest.replaceCommandSlots(1, 1, List.of(stone(4))))) {
            try {
                unavailable.run();
                throw new AssertionError("accessed protected EnderItems");
            } catch (IllegalStateException expected) {
                check(protectedChest.save() == null);
            }
        }
    }

    public static void main(String[] args) throws Exception {
        var chest = new EnderChestInventory(owner());
        check(chest.getSize() == 27 && chest.getMaxStackSize() == 64 && chest.isEmpty());
        check(chest.snapshot(0) == null && chest.save().length == 0);
        var stack = stone(4);
        chest.setItem(3, stack);
        stack.setAmount(9);
        check(chest.contains(stone(4)) && !chest.contains(stone(9)));
        check(chest.addItem(stone(65)).isEmpty());
        check(chest.getItem(3).equals(stone(64)) && chest.getItem(0).equals(stone(5)));
        check(chest.first(stone(5)) == 0 && chest.firstEmpty() == 1);
        check(chest.containsAtLeast(stone(1), 69) && !chest.containsAtLeast(stone(1), 70));
        check(chest.contains(Material.STONE, 69) && !chest.contains(stone(64), 2));
        check(chest.all(Material.STONE).size() == 2 && chest.all(stone(64)).size() == 1);
        check(chest.removeItem(stone(72)).get(0).equals(stone(3)) && chest.isEmpty());
        chest.setMaxStackSize(2);
        check(chest.addItem(stone(55)).get(0).getAmount() == 1 && chest.firstEmpty() == -1);
        check(chest.contains(stone(2), 27));
        var it = chest.iterator(-1);
        check(!it.hasNext() && it.previous().equals(stone(2)));
        it.set(null);
        check(chest.firstEmpty() == 26);
        chest.remove(Material.STONE);
        check(chest.isEmpty());
        chest.setMaxStackSize(64);

        var original = list(row(2));
        check(chest.restore(original, true));
        check(chest.getItem(2).equals(stone(1)) && Arrays.equals(chest.save(), original));
        var sword = new ItemStack(Material.DIAMOND_SWORD);
        var meta = (Damageable) sword.getItemMeta();
        meta.setDamage(31);
        sword.setItemMeta(meta);
        chest.setItem(26, sword);
        var saved = chest.save();
        var parsed = (Nbt.ListTag) new Nbt.BoundedReader(8192, 64, 1024, 1024).read(saved, true);
        // A default count omitted on import stays omitted even when changing a neighbor.
        check(((Nbt.CompoundTag) parsed.values().get(0)).get("count") == null);
        var reload = new EnderChestInventory(owner());
        check(reload.restore(saved, true) && reload.getItem(26).equals(sword));
        var live = reload.getItem(26);
        var state = reload.open(1, 2, 3);
        long rev = ByteBuffer.wrap(state).getLong();
        check(rev > 0 && ByteBuffer.wrap(state).getInt(8) == 64);
        check(reload.snapshot(rev).length == 0);
        meta.setDamage(42);
        live.setItemMeta(meta);
        check(!reload.commit(rev, edit(26, 0)));
        check(((Damageable) reload.getItem(26).getItemMeta()).getDamage() == 42);
        rev = ByteBuffer.wrap(reload.snapshot(rev)).getLong();
        for (byte[] invalid : List.of(new byte[] {2}, new byte[] {2, 0, 2, 0},
                new byte[] {2, 0, 19, 1, 0}, edit(27, 0), edit(2, 65), edit(256 - 1, 4))) {
            check(!reload.commit(rev, invalid));
            check(reload.snapshot(rev).length == 0 && reload.getItem(2).getAmount() == 1);
        }
        var valid = edit(2, 6);
        for (int i = 1; i < valid.length; ++i) check(!reload.commit(rev, Arrays.copyOf(valid, i)));
        check(reload.commit(rev, valid) && !reload.commit(rev, valid) && reload.getItem(2).getAmount() == 6);
        check(reload.close() == 1 && reload.close() == 0 && reload.snapshot(0) == null);
        check(!reload.commit(rev, valid));

        for (byte[] invalid : List.of(list(row(27)), list(row(-1)), list(row(1), row(1)),
                list(row(0).putInt("count", 0)), list(row(0).putInt("count", 65)),
                list(row(0).putInt("foreign", 1)), list(row(0).putString("id", "minecraft:unknown")),
                Arrays.copyOf(original, original.length - 1), Arrays.copyOf(original, original.length + 1))) {
            check(!chest.restore(invalid, false));
            check(Arrays.equals(chest.save(), saved));
        }
        var foreign = new EnderChestInventory(owner());
        check(!foreign.restore(list(row(3).putInt("unhandled", 9)), true));
        check(foreign.save() == null && foreign.open(0, 0, 0) == null);
        try {
            foreign.clear();
            throw new AssertionError("accepted write to protected data");
        } catch (IllegalStateException expected) {
            check(foreign.save() == null);
        }
        var old = reload.getItem(2);
        reload.setItem(2, stone(7));
        old.setAmount(23);
        check(reload.getItem(2).equals(stone(7)));
        reload.getItem(2).setAmount(0);
        saved = reload.save();
        check(reload.getItem(2) == null && reload.restore(saved, false) && reload.getItem(2) == null);
        reload.getItem(26).setAmount(2);
        reload.clear();
        check(reload.isEmpty());
        checkCommandEdits(foreign);
        System.out.println("PASS ender chest checks=" + checks);
    }
}
