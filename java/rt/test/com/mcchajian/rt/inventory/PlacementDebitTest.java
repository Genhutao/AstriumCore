package com.mcchajian.rt.inventory;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;

public final class PlacementDebitTest {
    private static final int A = 87011, B = 87012, SLOT = 8, STATE = 5109;
    private static final long PACKED = PlacementDebit.FLAG | ((long) SLOT << InventoryBridge.PLACE_SLOT_SHIFT) | STATE;
    private static final NamespacedKey KEY = new NamespacedKey("receipt", "test");

    private static void check(boolean ok, String detail) {
        if (!ok) throw new AssertionError(detail);
    }

    private static ItemStack table(int value) {
        var stack = new ItemStack(Material.CRAFTING_TABLE, 5);
        var meta = stack.getItemMeta();
        meta.getPersistentDataContainer().set(KEY, PersistentDataType.INTEGER, value);
        check(stack.setItemMeta(meta), "meta");
        return stack;
    }

    private static long debit(PlayerInventoryImpl inv, int actor, ItemStack value) {
        synchronized (inv) {
            check(PlacementDebit.stage(actor, inv, SLOT, STATE, value), "stage");
            check(InventoryBridge.takePlacementDebit(actor, PACKED + 1) == 0, "bad state");
            long id = InventoryBridge.takePlacementDebit(actor, PACKED);
            check(id > 0 && InventoryBridge.takePlacementDebit(actor, PACKED) == 0, "single claim");
            return id;
        }
    }

    private static int finish(long id, boolean refund) {
        return InventoryBridge.finishPlacementDebit(A, SLOT, STATE, id, refund);
    }

    public static void main(String[] args) throws Exception {
        var inv = new PlayerInventoryImpl(null);
        inv.setHeldItemSlot(SLOT);
        InventoryBridge.registerForPlayer(A, inv);
        var other = new PlayerInventoryImpl(null);
        InventoryBridge.registerForPlayer(B, other);
        try {
            var stack = table(12);
            var id = debit(inv, A, stack);
            stack.setItemMeta(null);
            InventoryBridge.placementSource(A, id).setItemMeta(null);
            check(InventoryBridge.placementSource(B, id) == null, "private source");
            check(InventoryBridge.finishPlacementDebit(B, SLOT, STATE, id, true) == 0, "wrong player");
            check(InventoryBridge.finishPlacementDebit(A, SLOT - 1, STATE, id, true) == 0, "wrong slot");
            check(InventoryBridge.finishPlacementDebit(A, SLOT, STATE - 1, id, true) == 0, "wrong state");
            check(finish(id, true) == 1 && finish(id, true) == 0, "single refund");
            check(inv.getItem(SLOT).getAmount() == 1 && inv.getItem(SLOT).isSimilar(table(12)), "snapshot");
            var first = debit(inv, A, table(12));
            var second = debit(inv, A, table(13));
            check(finish(second, true) == 2 && finish(first, true) == 1, "out of order");
            check(inv.getItem(0).isSimilar(table(13)) && inv.getItem(0).getAmount() == 1, "relocated");
            check(inv.getItem(SLOT).isSimilar(table(12)) && inv.getItem(SLOT).getAmount() == 2, "merged");
            long accepted = debit(inv, A, table(12));
            check(finish(accepted, false) == 1 && finish(accepted, true) == 0, "accepted once");
            inv.getItem(SLOT).setAmount(64);
            check(finish(debit(inv, A, table(12)), true) == 2 && inv.getItem(SLOT).getAmount() == 64, "cap");
            check(inv.getItem(1).getAmount() == 1, "spare slot");
            inv.clear();
            inv.setHeldItemSlot(0);
            check(finish(debit(inv, A, table(77)), true) == 2 && inv.getItem(SLOT).isSimilar(table(77)), "selected");
            inv.clear();
            inv.setHeldItemSlot(SLOT);
            inv.setLoadedOpaqueItem(SLOT, "mod:unknown", null, 4);
            check(finish(debit(inv, A, table(7)), true) == 2 && inv.commandItem(SLOT).count() == 4, "opaque");
            for (int i = 0; i < 36; ++i) inv.setItem(i, new ItemStack(Material.STONE, 64));
            long full = debit(inv, A, table(51));
            check(finish(full, true) == -1 && finish(full, true) == -1, "full inventory");
            check(inv.getItem(40) == null && inv.getItem(36) == null, "no equipment");
            inv.clear(1);
            check(finish(full, true) == 2 && inv.getItem(1).isSimilar(table(51)), "retry after space");
            inv.clear();
            long raced = debit(inv, A, table(100));
            CountDownLatch ready = new CountDownLatch(1);
            AtomicInteger success = new AtomicInteger();
            Runnable job = () -> {
                try { ready.await(); } catch (InterruptedException ex) { throw new AssertionError(ex); }
                if (finish(raced, true) == 1) success.incrementAndGet();
            };
            var t1 = new Thread(job);
            var t2 = new Thread(job);
            t1.start();
            t2.start();
            ready.countDown();
            t1.join();
            t2.join();
            check(success.get() == 1 && inv.getItem(SLOT).getAmount() == 1, "concurrent settle");
            var ids = new long[128];
            for (int i = 0; i < ids.length; ++i) ids[i] = debit(inv, A, table(i));
            synchronized (inv) {
                check(!PlacementDebit.stage(A, inv, SLOT, STATE, table(129)), "receipt cap");
            }
            for (long n : ids) check(finish(n, false) == 1, "release");
            long stale = debit(inv, A, table(2));
            InventoryBridge.registerForPlayer(A, other);
            check(finish(stale, true) == 0, "player replaced");
            InventoryBridge.registerForPlayer(A, inv);
            check(finish(stale, true) == 0, "unregistered tokens retired");
            System.out.println("PlacementDebitTest passed");
        } finally {
            InventoryBridge.unregisterForPlayer(A);
            InventoryBridge.unregisterForPlayer(B);
        }
    }
}
