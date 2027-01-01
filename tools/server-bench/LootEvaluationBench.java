import com.mcchajian.rt.command.CommandFunctions;
import com.mcchajian.rt.command.LootTables;
import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Supplier;
import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;

/** Isolated, deterministic loot hot-path check. Pass a fresh folder and an optional iteration count. */
public final class LootEvaluationBench {
    private static final com.sun.management.ThreadMXBean ALLOC =
            (com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean();

    private static void measure(String label, int n, Supplier<List<ItemStack>> roll, Material material, int count) {
        int checksum = 0;
        int warm = Math.min(2000, Math.max(300, n / 2));
        long start = 0, bytes = 0;
        for (int i = -warm; i < n; i++) {
            if (i == 0) {
                bytes = ALLOC.getCurrentThreadAllocatedBytes();
                start = System.nanoTime();
            }
            var result = roll.get();
            if (material == null) {
                if (result != null) throw new IllegalStateException("Expected a missing table, got " + result);
                checksum += 1;
            } else {
                if (result == null || result.size() != 1 || result.getFirst().getType() != material
                        || result.getFirst().getAmount() != count) {
                    throw new IllegalStateException("Unexpected " + label + " output " + result);
                }
                checksum += result.getFirst().getAmount();
            }
        }
        double ns = (System.nanoTime() - start) / (double) n;
        double allocations = (ALLOC.getCurrentThreadAllocatedBytes() - bytes) / (double) n;
        System.out.printf(Locale.ROOT, "%s n=%d ns/op=%.1f B/op=%.1f checksum=%d%n", label, n, ns, allocations, checksum);
    }

    private static void coldRead() throws Exception {
        // Concurrent first-time readers must all observe the same published resource.
        try (var workers = java.util.concurrent.Executors.newFixedThreadPool(8)) {
            var start = new java.util.concurrent.CyclicBarrier(8);
            List<java.util.concurrent.Future<String>> readers = new java.util.ArrayList<>();
            for (int i = 0; i < 8; i++) readers.add(workers.submit(() -> {
                start.await(10, java.util.concurrent.TimeUnit.SECONDS);
                return CommandFunctions.readResourceText("minecraft", "loot_table/blocks/stone.json");
            }));
            int found = 0;
            for (var reader : readers) if (reader.get() != null) found++;
            System.out.printf("bundle.concurrent_first_reads=%d/%d%n", found, readers.size());
            if (found != readers.size()) throw new IllegalStateException("Inconsistent initial bundle visibility");
        }
    }

    public static void main(String[] args) throws Exception {
        Path root = Files.createDirectory(Path.of(args[0]).toAbsolutePath());
        int n = args.length > 1 ? Integer.parseInt(args[1]) : 1000;
        if (n <= 0 || n > 1_000_000) throw new IllegalArgumentException("Iteration count 1..1000000 required");
        Path pack = root.resolve("probe/data/probe/loot_table");
        Files.createDirectories(pack.resolve("blocks"));
        Files.createDirectories(pack.resolve("entities"));
        Files.writeString(pack.resolve("blocks/ore.json"), """
                {"pools":[{"rolls":1,"entries":[{"type":"minecraft:item","name":"minecraft:diamond",
                  "conditions":[{"condition":"minecraft:block_state_property","block":"probe:ore",
                    "properties":{"facing":"west"}}],
                  "functions":[{"function":"minecraft:set_count","count":3}]}]}]}
                """);
        Files.writeString(pack.resolve("entities/test.json"), """
                {"pools":[{"entries":[{"type":"minecraft:loot_table","value":"probe:bonus"}]}]}
                """);
        Files.writeString(pack.resolve("bonus.json"), """
                {"pools":[{"entries":[{"type":"minecraft:item","name":"minecraft:emerald",
                  "conditions":[{"condition":"minecraft:killed_by_player"}]}]}]}
                """);
        System.setProperty("mcchajian.datapacks.dir", root.toString());
        CommandFunctions.invalidateTagCache();
        if (args.length < 3) coldRead();
        else if (!"--skip-cold".equals(args[2])) throw new IllegalArgumentException("Unknown option " + args[2]);
        var props = Map.of("facing", "west");
        measure("pack.block", n, () -> LootTables.evaluateBlock("probe:ore", props, null), Material.DIAMOND, 3);
        measure("pack.entity", n, () -> LootTables.evaluateEntity("probe:test", true, 0), Material.EMERALD, 1);
        measure("bundled.block", n, () -> LootTables.evaluateBlock("minecraft:stone"), Material.COBBLESTONE, 1);
        measure("missing.block", n, () -> LootTables.evaluateBlock("probe:missing"), null, 0);
        measure("manual.block", n, () -> LootTables.commandRoll(null, unused -> false,
                () -> LootTables.evaluateBlock("probe:ore", props, null)), Material.DIAMOND, 3);
    }
}
