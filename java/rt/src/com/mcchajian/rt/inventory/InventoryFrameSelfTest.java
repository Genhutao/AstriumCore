package com.mcchajian.rt.inventory;

import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicReference;
import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.Damageable;

/** Decode the internal frame independently, using the former individual getters
 * as an oracle only while writers are stopped. No native library required. */
public final class InventoryFrameSelfTest {
    private static int checks;

    private static void check(boolean condition, String reason) {
        ++checks;
        if (!condition) throw new AssertionError(reason);
    }

    private static ItemStack sword(int damage) {
        var item = new ItemStack(Material.DIAMOND_SWORD);
        var meta = (Damageable) item.getItemMeta();
        meta.setDamage(damage);
        item.setItemMeta(meta);
        return item;
    }

    private static long verify(PlayerInventoryImpl inv, int selector) {
        var bytes = inv.wireSnapshot(selector, 0);
        var in = ByteBuffer.wrap(bytes);
        long version = in.getLong();
        int held = in.get() & 255;
        long occupied = in.getLong();
        check(selector == InventoryFrame.ALL ? version > 0 : version == 0, "revision");
        check(held == inv.getHeldItemSlot(), "selection");
        int requested = selector == InventoryFrame.SELECTED ? held : selector;
        for (int i = 0; i < InventoryLayout.SIZE; ++i) {
            int id = InventoryBridge.networkItemId(2048, i);
            boolean expected = (requested < 0 || requested == i) && id > 0;
            check(((occupied & 1L << i) != 0) == expected, "slot occupancy");
            if (!expected) continue;
            check(in.getInt() == id && in.getInt() == InventoryBridge.itemCount(2048, i), "stack");
            int size = in.getInt();
            var patch = new byte[size];
            in.get(patch);
            check(Arrays.equals(patch, InventoryBridge.itemComponents(2048, i)), "patch");
        }
        check(!in.hasRemaining(), "trailing data");
        return version;
    }

    private static void install(PlayerInventoryImpl inventory, ItemStack[] items, int selected) {
        synchronized (inventory) {
            inventory.setContents(items);
            inventory.setHeldItemSlot(selected);
        }
    }

    private static void races(PlayerInventoryImpl inv) throws InterruptedException {
        var first = new ItemStack[InventoryLayout.SIZE];
        var second = new ItemStack[InventoryLayout.SIZE];
        first[0] = sword(11);
        first[17] = new ItemStack(Material.BREAD, 42);
        second[0] = new ItemStack(Material.STONE, 13);
        second[8] = sword(37);
        second[40] = sword(1000);
        install(inv, first, 0);
        byte[] a = inv.wireSnapshot(InventoryFrame.ALL, 0);
        install(inv, second, 8);
        byte[] b = inv.wireSnapshot(InventoryFrame.ALL, 0);
        var failure = new AtomicReference<Throwable>();
        var start = new CountDownLatch(1);
        var writer = Thread.ofPlatform().start(() -> {
            try {
                start.await();
                for (int i = 0; i < 12000; ++i) {
                    if ((i & 1) == 0) install(inv, first, 0);
                    else install(inv, second, 8);
                }
            } catch (Throwable error) {
                failure.set(error);
            }
        });
        start.countDown();
        try {
            for (int i = 0; i < 12000; ++i) {
                byte[] value = inv.wireSnapshot(InventoryFrame.ALL, 0);
                check(Arrays.equals(value, 8, value.length, a, 8, a.length)
                    || Arrays.equals(value, 8, value.length, b, 8, b.length), "torn inventory");
            }
        } finally {
            writer.join();
        }
        if (failure.get() != null) throw new AssertionError(failure.get());
    }

    public static void main(String[] args) throws InterruptedException {
        var inv = new PlayerInventoryImpl(null);
        InventoryBridge.registerForPlayer(2048, inv);
        try {
            long rev = verify(inv, InventoryFrame.ALL);
            check(inv.wireSnapshot(InventoryFrame.ALL, rev).length == 0, "empty revision");
            for (int i = 0; i < InventoryLayout.SIZE; ++i) {
                inv.setItem(i, (i & 1) == 0 ? sword(i + 1) : new ItemStack(Material.STONE, i + 1));
            }
            for (int held = 0; held < InventoryLayout.HOTBAR_SIZE; ++held) {
                inv.setHeldItemSlot(held);
                check(inv.wireSnapshot(InventoryFrame.ALL, rev).length != 0, "changed selection");
                rev = verify(inv, InventoryFrame.ALL);
                verify(inv, InventoryFrame.SELECTED);
            }
            for (int i = 0; i < InventoryLayout.SIZE; ++i) verify(inv, i);
            check(inv.wireSnapshot(InventoryFrame.ALL, rev).length == 0, "single read displaced image");
            byte[] original = inv.wireSnapshot(InventoryFrame.ALL, 0);
            byte[] saved = original.clone();
            var alias = inv.getItem(0);
            alias.setItemMeta(sword(555).getItemMeta());
            check(inv.wireSnapshot(InventoryFrame.ALL, rev).length != 0, "alias damage");
            check(Arrays.equals(original, saved), "modified published image");
            rev = verify(inv, InventoryFrame.ALL);
            inv.getItem(1).setAmount(25);
            check(inv.wireSnapshot(InventoryFrame.ALL, rev).length != 0, "alias amount");
            check(inv.wireSnapshot(41, 0) == null && inv.wireSnapshot(-3, 0) == null, "out of range");
            check(new PlayerInventoryImpl(null).wireSnapshot(InventoryFrame.ALL, rev).length != 0,
                  "cross player acknowledgement");
            races(inv);
            System.out.println("PASS inventory frame checks=" + checks);
        } finally {
            InventoryBridge.unregisterForPlayer(2048);
        }
    }
}
