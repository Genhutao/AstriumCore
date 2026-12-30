package com.mcchajian.rt.inventory;

import java.lang.management.ManagementFactory;
import java.lang.reflect.Proxy;
import java.util.Arrays;
import org.bukkit.Material;
import org.bukkit.entity.HumanEntity;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.Damageable;

/** Change one quantity, then read the full UI snapshot and the disk checkpoint.
 * All other slots retain their damage components. No JNI or sockets here. */
public final class EnderBench {
    private static final int BATCH = 48;
    private static long checksum;
    private static long round(EnderChestInventory chest) {
        long sum = 0;
        for (int i = 0; i < BATCH; ++i) {
            chest.setItem(0, new ItemStack(Material.STONE, (i & 15) + 1));
            byte[] snapshot = chest.snapshot(0);
            byte[] save = chest.save();
            sum += save.length + snapshot.length + snapshot[13];
        }
        checksum += sum;
        return sum;
    }
    public static void main(String[] args) {
        var owner = (HumanEntity) Proxy.newProxyInstance(HumanEntity.class.getClassLoader(),
                new Class<?>[] {HumanEntity.class}, (object, method, values) -> null);
        var chest = new EnderChestInventory(owner);
        for (int i = 1; i < 27; ++i) {
            var tool = new ItemStack(Material.DIAMOND_SWORD);
            var meta = (Damageable) tool.getItemMeta();
            meta.setDamage(i * 7);
            tool.setItemMeta(meta);
            chest.setItem(i, tool);
        }
        if (chest.open(1, 64, 2) == null) throw new AssertionError();
        long expected = round(chest);
        for (int i = 0; i < 24; ++i) if (round(chest) != expected) throw new AssertionError();
        var bean = (com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean();
        long[] time = new long[41], bytes = time.clone();
        for (int i = 0; i < time.length; ++i) {
            long mem = bean.getCurrentThreadAllocatedBytes();
            long start = System.nanoTime();
            if (round(chest) != expected) throw new AssertionError();
            time[i] = (System.nanoTime() - start) / BATCH;
            bytes[i] = (bean.getCurrentThreadAllocatedBytes() - mem) / BATCH;
        }
        Arrays.sort(time);
        Arrays.sort(bytes);
        System.out.printf("ns=%d p95=%d bytes=%d sum=%d snapshot=%d save=%d%n",
                time[20], time[38], bytes[20], checksum, Arrays.hashCode(chest.snapshot(0)),
                Arrays.hashCode(chest.save()));
    }
}
