package com.mcchajian.rt.inventory;

import java.util.Arrays;
import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.Damageable;

/** Compare the two JNI paths with one VM, alternating order after warmup. */
public final class InventoryWireBench {
    private static native long run(Class<?> bridge, int n, boolean bulk, boolean poll);
    private static final int ROUNDS = 3000;
    private static final int SAMPLES = 9;

    private static void measure(PlayerInventoryImpl inv, String caseName) {
        InventoryBridge.registerForPlayer(2048, inv);
        run(InventoryBridge.class, 0, true, false);
        for (boolean poll : new boolean[]{true, false}) {
            long[][] samples = new long[2][SAMPLES];
            long checksum = -1;
            for (int sample = -3; sample < SAMPLES; ++sample) {
                for (int pass = 0; pass < 2; ++pass) {
                    int variant = (pass + sample) & 1;
                    long start = System.nanoTime();
                    long result = run(InventoryBridge.class, ROUNDS, variant == 1, poll);
                    long nanos = System.nanoTime() - start;
                    if (checksum >= 0 && checksum != result) throw new AssertionError("different results");
                    checksum = result;
                    if (sample >= 0) samples[variant][sample] = nanos / ROUNDS;
                }
            }
            for (long[] times : samples) Arrays.sort(times);
            System.out.printf("%s %s individual=%dns snapshot=%dns samples=%d checksum=%d%n",
                caseName, poll ? "unchanged" : "full", samples[0][SAMPLES / 2],
                samples[1][SAMPLES / 2], SAMPLES, checksum);
        }
    }

    public static void main(String[] args) {
        System.load(args[0]);
        var inv = new PlayerInventoryImpl(null);
        inv.setHeldItemSlot(7);
        measure(inv, "empty");
        for (int i = 0; i < InventoryLayout.SIZE; ++i) {
            inv.setItem(i, new ItemStack(Material.STONE, i + 1));
        }
        measure(inv, "plain");
        for (int i = 0; i < InventoryLayout.SIZE; ++i) {
            var sword = new ItemStack(Material.IRON_SWORD);
            var meta = (Damageable) sword.getItemMeta();
            meta.setDamage(i + 9);
            sword.setItemMeta(meta);
            inv.setItem(i, sword);
        }
        measure(inv, "damaged");
        InventoryBridge.unregisterForPlayer(2048);
    }
}
