package com.mcchajian.rt.inventory;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
import org.bukkit.Material;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;

/** Standalone, no JNI. Publication is attempted only while the exact hand still owns a plain eye. */
@SuppressWarnings({"deprecation", "removal"})
public final class EnderEyeTest {
    private static ItemStack eyes(int count) {
        return new ItemStack(Material.ENDER_EYE, count);
    }

    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    private static boolean unexpected() {
        throw new AssertionError("Invalid hand reached native publication");
    }

    public static void main(String[] args) throws Exception {
        var inv = new PlayerInventoryImpl(null);
        inv.setItemInMainHand(eyes(8));
        inv.setItemInOffHand(eyes(6));
        var main = inv.targetedUseInHand(EquipmentSlot.HAND);
        var off = inv.targetedUseInHand(EquipmentSlot.OFF_HAND);
        check(main != null && off != null && inv.liquidContainerInHand(EquipmentSlot.HAND) == null,
                "wrong targeted item routing");
        check(!inv.commitEnderEye(main, true, () -> false) && inv.currentHandSlot(main),
                "native rejection consumed an eye");
        var failure = new IllegalStateException("publication failed");
        try {
            inv.commitEnderEye(off, true, () -> { throw failure; });
            throw new AssertionError("exception swallowed");
        } catch (IllegalStateException ex) {
            check(ex == failure && inv.currentHandSlot(off), "failed publication changed offhand");
        }
        check(inv.commitEnderEye(main, false, () -> true) && inv.currentHandSlot(main), "creative use");
        check(inv.commitEnderEye(off, true, () -> true) && inv.getItemInOffHand().getAmount() == 5
                && inv.currentHandSlot(main), "offhand debit");
        check(!inv.commitEnderEye(off, true, EnderEyeTest::unexpected), "stale replay");
        main.proposal().setAmount(1);
        check(inv.currentHandSlot(main), "event proposal was aliased");
        inv.setHeldItemSlot(1);
        inv.setItemInMainHand(eyes(8));
        check(!inv.commitEnderEye(main, true, EnderEyeTest::unexpected), "selected slot changed");
        check(!inv.commitEnderEye(inv.handSlot(0), true, EnderEyeTest::unexpected), "unheld slot");
        inv.setHeldItemSlot(0);
        inv.getItemInMainHand().setAmount(7);
        check(!inv.commitEnderEye(main, true, EnderEyeTest::unexpected), "listener changed amount");
        inv.setItemInMainHand(eyes(8));
        var named = eyes(8);
        var meta = named.getItemMeta();
        meta.setDisplayName("Preserve me");
        check(named.setItemMeta(meta), "name fixture");
        inv.setItemInMainHand(named);
        check(!inv.commitEnderEye(main, true, EnderEyeTest::unexpected), "listener changed components");
        check(!inv.commitEnderEye(inv.handSlot(-1), true, EnderEyeTest::unexpected), "named eye");
        check(named.equals(inv.getItemInMainHand()), "lost components");
        check(!PlayerInventoryImpl.plainEnderEye(ItemStack.modItem("example:eye", 3000, 1))
                && !PlayerInventoryImpl.plainEnderEye(null)
                && !PlayerInventoryImpl.plainEnderEye(new ItemStack(Material.ENDER_PEARL))
                && !PlayerInventoryImpl.plainEnderEye(eyes(0))
                && !PlayerInventoryImpl.plainEnderEye(eyes(eyes(1).getMaxStackSize() + 1)), "invalid stack");
        inv.setItemInMainHand(new ItemStack(Material.BUCKET));
        check(inv.liquidContainerInHand(EquipmentSlot.HAND) != null
                && !inv.commitEnderEye(inv.handSlot(-1), true, EnderEyeTest::unexpected), "bucket routing");
        inv.setItemInMainHand(eyes(1));
        check(inv.commitEnderEye(inv.handSlot(-1), true, () -> true)
                && inv.getItemInMainHand() == null, "last eye");
        inv.setItemInMainHand(eyes(8));
        check(inv.setLoadedOpaqueItem(0, "minecraft:ender_eye", Material.ENDER_EYE, 8)
                && inv.targetedUseInHand(EquipmentSlot.HAND) == null
                && !inv.commitEnderEye(main, true, EnderEyeTest::unexpected), "opaque projection");

        var gate = new CountDownLatch(1);
        var published = new AtomicInteger();
        var claimed = new AtomicInteger();
        var reservation = inv.handSlot(EquipmentSlot.OFF_HAND);
        Runnable contend = () -> {
            try {
                gate.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
            if (inv.commitEnderEye(reservation, true, () -> {
                published.incrementAndGet();
                return true;
            })) claimed.incrementAndGet();
        };
        var a = new Thread(contend);
        var b = new Thread(contend);
        a.start();
        b.start();
        gate.countDown();
        a.join();
        b.join();
        check(published.get() == 1 && claimed.get() == 1 && inv.getItemInOffHand().getAmount() == 4,
                "duplicate publication");
        System.out.println("PASS ender eye hand, rollback, components, stale slots, concurrent publication");
    }
}
