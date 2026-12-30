import com.mcchajian.rt.inventory.BlockHarvest;
import java.lang.management.ManagementFactory;
import java.util.Arrays;

import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;

/** Standalone lookup benchmark. Use identical JVM options and this class with each runtime classpath. */
public final class BlockMaterialBench {
    private static final Material[] BLOCKS = {
            Material.STONE, Material.DIAMOND_ORE, Material.OAK_LEAVES, Material.BLUE_ICE,
            Material.SHORT_GRASS, Material.IRON_BLOCK, Material.OAK_WALL_SIGN, Material.GLOW_LICHEN,
            Material.COBWEB, Material.REDSTONE_WIRE, Material.OAK_LOG, Material.DECORATED_POT,
            Material.CHISELED_COPPER, Material.GRANITE, Material.OBSIDIAN, Material.OAK_STAIRS
    };
    private static final ItemStack[] TOOLS = Arrays.stream(new Material[]{
            Material.COPPER_AXE, Material.DIAMOND_PICKAXE, Material.SHEARS, Material.APPLE,
            Material.GOLDEN_HOE, Material.NETHERITE_SWORD, Material.IRON_SHOVEL, Material.WOODEN_PICKAXE
    }).map(ItemStack::new).toArray(ItemStack[]::new);
    private static volatile int sink;

    private static int sample(boolean tool, int n) {
        int sum = 1;
        if (tool) {
            for (int i = 0; i < n; i++) {
                var held = BlockHarvest.heldOf(TOOLS[i & 7]);
                sum = 31 * sum + held.vanillaName.hashCode() + held.tier;
            }
        } else {
            for (int i = 0; i < n; i++) {
                var key = BLOCKS[i & 15].getKey();
                sum = 31 * sum + key.getKey().hashCode();
            }
        }
        return sum;
    }

    public static void main(String[] args) {
        int count = args.length == 0 ? 200_000 : Integer.parseInt(args[0]);
        if (count < 1) throw new IllegalArgumentException("Count must be positive");
        var bean = (com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean();
        if (!bean.isThreadAllocatedMemorySupported()) throw new IllegalStateException("Allocation counters unavailable");
        if (!bean.isThreadAllocatedMemoryEnabled()) bean.setThreadAllocatedMemoryEnabled(true);
        for (boolean tool : new boolean[]{false, true}) {
            String name = tool ? "heldOf" : "getKey";
            for (int i = 0; i < 6; i++) sink = sample(tool, count);
            double[] ns = new double[11], bytes = new double[11];
            for (int i = 0; i < ns.length; i++) {
                long allocated = bean.getCurrentThreadAllocatedBytes(), start = System.nanoTime();
                int checksum = sample(tool, count);
                long end = System.nanoTime(), total = bean.getCurrentThreadAllocatedBytes();
                if (checksum != sink) throw new IllegalStateException("Unstable checksum");
                sink = checksum;
                ns[i] = (end - start) / (double) count;
                bytes[i] = (total - allocated) / (double) count;
            }
            Arrays.sort(ns);
            Arrays.sort(bytes);
            System.out.printf(java.util.Locale.ROOT,
                    "%s median_ns=%.3f bytes=%.3f count=%d checksum=%08x%n", name, ns[5], bytes[5], count, sink);
        }
    }
}
