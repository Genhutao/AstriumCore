import java.io.OutputStream;
import java.io.PrintStream;
import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Locale;

import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.plugin.SimplePluginManager;

import com.mcchajian.rt.bukkit.McServer;
import com.mcchajian.rt.command.CommandFunctions;
import com.mcchajian.rt.command.CommandRegistry;

/**
 * Standalone Java 21 microbenchmark. Run in a fresh JVM with the runtime and dependencies
 * on the class path. The optional positional arguments are the warm-up and per-sample ticks.
 * Each body must dispatch one real command per tick. No world, native host or socket is involved.
 */
public final class FunctionTickBench {
    private static final int SAMPLES = 5;
    private static int invocations;

    public static void main(String[] args) throws Exception {
        int warmup = args.length > 0 ? Integer.parseInt(args[0]) : 500;
        int ticks = args.length > 1 ? Integer.parseInt(args[1]) : 1000;
        if (warmup < 1 || ticks < 1 || warmup + (long) ticks * SAMPLES > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("Invalid sample sizes");
        }
        Path root = Files.createTempDirectory("astrium-function-tick-");
        try {
            System.setProperty("mcchajian.datapacks.dir", root.toString());
            System.setProperty("mcchajian.storage.dir", root.resolve("storage").toString());
            SimplePluginManager manager = new SimplePluginManager();
            Bukkit.setServer(new McServer(manager, "function-tick-bench"));
            Bukkit.setPluginManager(manager);
            CommandRegistry.clear();
            CommandRegistry.commandMap().register("ticktest", new Command("tickcounter") {
                @Override public boolean execute(CommandSender sender, String label, String[] argv) {
                    invocations++;
                    return true;
                }
            });
            Path functions = Files.createDirectories(root.resolve("data/ticktest/function"));
            Path tags = Files.createDirectories(root.resolve("data/minecraft/tags/function"));
            Files.writeString(tags.resolve("tick.json"), "{\"values\":[\"ticktest:step\"]}");
            Files.writeString(functions.resolve("nested.mcfunction"), "tickcounter\n");
            for (boolean nested : new boolean[]{false, true}) {
                Files.writeString(functions.resolve("step.mcfunction"),
                        nested ? "function ticktest:nested\n" : "tickcounter\n");
                CommandFunctions.resetForTest();
                invocations = 0;
                benchmark(nested ? "nested" : "direct", warmup, ticks);
            }
        } finally {
            CommandFunctions.shutdown();
            try (var files = Files.walk(root)) {
                for (Path child : files.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(child);
            }
        }
    }

    private static void benchmark(String scenario, int warmup, int ticks) {
        var bean = ManagementFactory.getThreadMXBean() instanceof com.sun.management.ThreadMXBean extended
                && extended.isThreadAllocatedMemoryEnabled() ? extended : null;
        long[] times = new long[SAMPLES];
        long[] bytes = new long[SAMPLES];
        PrintStream out = System.out;
        try (PrintStream sink = new PrintStream(OutputStream.nullOutputStream())) {
            // Exclude terminal I/O in implementations that print per-function summaries.
            System.setOut(sink);
            for (int i = 0; i < warmup; i++) CommandFunctions.onTick(i);
            for (int sample = 0; sample < SAMPLES; sample++) {
                int start = warmup + sample * ticks;
                long baseline = bean == null ? 0 : bean.getCurrentThreadAllocatedBytes();
                long t0 = System.nanoTime();
                for (int i = 0; i < ticks; i++) CommandFunctions.onTick(start + i);
                times[sample] = System.nanoTime() - t0;
                bytes[sample] = bean == null ? -ticks : bean.getCurrentThreadAllocatedBytes() - baseline;
            }
        } finally {
            System.setOut(out);
        }
        if (invocations != warmup + SAMPLES * ticks || CommandFunctions.tickTagRunCount() != invocations) {
            throw new AssertionError("Mismatched tick count " + invocations);
        }
        Arrays.sort(times);
        Arrays.sort(bytes);
        out.printf(Locale.ROOT, "scenario=%s samples=%d ticks=%d invocations=%d median_ns/tick=%.1f median_B/tick=%.1f%n",
                scenario, SAMPLES, ticks, invocations, (double) times[SAMPLES / 2] / ticks,
                (double) bytes[SAMPLES / 2] / ticks);
    }
}
