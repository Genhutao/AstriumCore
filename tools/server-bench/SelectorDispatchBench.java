import java.lang.management.ManagementFactory;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

import org.bukkit.Bukkit;
import org.bukkit.Server;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.plugin.SimplePluginManager;

import com.mcchajian.rt.bukkit.McServer;
import com.mcchajian.rt.command.CommandFunctions;
import com.mcchajian.rt.command.CommandRegistry;
import com.mcchajian.rt.command.CommandResults;
import com.mcchajian.rt.inventory.PlayerInventoryImpl;

/**
 * Real Java command dispatch and directory-backed predicates with synthetic online players.
 * Optional arguments are the player count, warm-up commands, commands per sample and scenario.
 * Choose all, rank, name, predicate or modifier. Each modifier sample includes resetting the target stacks.
 */
public final class SelectorDispatchBench {
    private static final int SAMPLES = 5;
    private static String last;

    private static CommandSender sender(int count) {
        var players = new ArrayList<Player>(count);
        var loader = SelectorDispatchBench.class.getClassLoader();
        var server = (Server) Proxy.newProxyInstance(loader, new Class<?>[]{Server.class}, (p, m, args) ->
                switch (m.getName()) {
                    case "getOnlinePlayers" -> players;
                    case "getWorlds" -> List.of();
                    default -> throw new UnsupportedOperationException(m.getName());
                });
        for (int i = 0; i <= count; i++) {
            boolean console = i == count;
            String name = console ? "Console" : "Player" + i;
            var inventory = console ? null : new PlayerInventoryImpl(null);
            var position = new org.bukkit.Location(null, (i * 73) % count, 64, (i * 23) % 29);
            var actor = (CommandSender) Proxy.newProxyInstance(loader,
                    new Class<?>[]{console ? CommandSender.class : Player.class}, (p, m, args) ->
                    switch (m.getName()) {
                        case "getServer" -> server;
                        case "getName" -> name;
                        case "getWorld" -> null;
                        case "getInventory" -> inventory;
                        case "getLocation" -> position;
                        case "isOp", "hasPermission" -> true;
                        case "sendMessage" -> { last = String.valueOf(args[0]); yield null; }
                        default -> throw new UnsupportedOperationException(m.getName());
                    });
            if (console) return actor;
            players.add((Player) actor);
        }
        throw new AssertionError();
    }

    public static void main(String[] args) throws Exception {
        int count = args.length > 0 ? Integer.parseInt(args[0]) : 12;
        int warmup = args.length > 1 ? Integer.parseInt(args[1]) : 10;
        int iterations = args.length > 2 ? Integer.parseInt(args[2]) : 24;
        String scenario = args.length > 3 ? args[3] : "all";
        if (!List.of("all", "name", "predicate", "modifier", "rank").contains(scenario)
                || count < 2 || count > 128 || warmup < 1 || warmup > 100_000
                || iterations < 1 || iterations > 100_000) {
            throw new IllegalArgumentException("Invalid sample size");
        }
        var root = Files.createTempDirectory("astrium-selector-bench-");
        try {
            System.setProperty("mcchajian.datapacks.dir", root.toString());
            System.setProperty("mcchajian.storage.dir", root.resolve("storage").toString());
            var manager = new SimplePluginManager();
            Bukkit.setServer(new McServer(manager, "selector-dispatch-bench"));
            Bukkit.setPluginManager(manager);
            CommandRegistry.clear();
            Path tests = Files.createDirectories(root.resolve("data/selectorbench/predicate"));
            Files.writeString(tests.resolve("candidate.json"), """
                    {"condition":"entity_properties","entity":"this","predicate":{"type":"player"}}
                    """);
            Files.writeString(tests.resolve("ready.json"), """
                    [{"condition":"reference","name":"selectorbench:candidate"},
                     {"condition":"value_check","value":2,"range":{"min":1,"max":4}}]
                    """);
            var caller = sender(count);
            if (scenario.equals("rank") || scenario.equals("all")) {
                String select = "execute positioned 32 64 8 if entity ";
                benchmark(caller, "nearest", select + "@p[name=!Absent]", 1, warmup, iterations);
                benchmark(caller, "furthest8", select + "@a[sort=furthest,limit=8]",
                        Math.min(count, 8), warmup, iterations);
                benchmark(caller, "random", select + "@r[name=!Absent]", 1, warmup, iterations);
                benchmark(caller, "arbitrary", select + "@a[name=!Absent]", count, warmup, iterations);
            }
            if (scenario.equals("name") || scenario.equals("all")) {
                benchmark(caller, "name", "execute as @a if entity @a[name=!Nobody]", count * count, warmup, iterations);
            }
            if (scenario.equals("predicate") || scenario.equals("all")) {
                String selected = "if entity @a[predicate=selectorbench:ready]";
                benchmark(caller, "single", "execute " + selected, count, warmup, iterations);
                benchmark(caller, "fork", "execute as @a " + selected, count * count, warmup, iterations);
                benchmark(caller, "nested", "execute as @a run execute " + selected, count * count, warmup, iterations);
            }
            if (scenario.equals("modifier") || scenario.equals("all")) {
                Path modifiers = Files.createDirectories(root.resolve("data/selectorbench/item_modifier"));
                Files.writeString(modifiers.resolve("ready.json"), """
                        {"function":"set_count","count":2,
                         "conditions":[{"condition":"reference","name":"selectorbench:ready"}]}
                        """);
                benchmark(caller, "modifier", "execute as @a run item modify entity @s mainhand selectorbench:ready",
                        count, warmup, iterations);
            }
        } finally {
            CommandFunctions.shutdown();
            try (var files = Files.walk(root)) {
                for (Path child : files.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(child);
            }
        }
    }

    private static void dispatch(CommandSender caller, String line, int expected) {
        if (line.startsWith("execute as @a run item modify")) {
            dispatch(caller, "item replace entity @a mainhand with apple", expected);
        }
        if (!CommandRegistry.dispatch(caller, line) || !CommandResults.lastSuccess()
                || CommandResults.lastOrDefault(false) != expected) {
            throw new AssertionError(line + " expected " + expected + ", got " + CommandResults.last() + " " + last);
        }
    }

    private static void benchmark(CommandSender caller, String name, String command, int expected,
                                  int warmup, int iterations) {
        var bean = ManagementFactory.getThreadMXBean() instanceof com.sun.management.ThreadMXBean b
                && b.isThreadAllocatedMemoryEnabled() ? b : null;
        long[] ns = new long[SAMPLES], allocations = new long[SAMPLES];
        for (int i = 0; i < warmup; i++) dispatch(caller, command, expected);
        for (int sample = 0; sample < SAMPLES; sample++) {
            long bytes = bean == null ? 0 : bean.getCurrentThreadAllocatedBytes();
            long start = System.nanoTime();
            for (int j = 0; j < iterations; j++) dispatch(caller, command, expected);
            ns[sample] = System.nanoTime() - start;
            allocations[sample] = bean == null ? -iterations : bean.getCurrentThreadAllocatedBytes() - bytes;
        }
        Arrays.sort(ns);
        Arrays.sort(allocations);
        System.out.printf(Locale.ROOT, "scenario=%s checks=%d result=%d median_ns/command=%.1f median_B/command=%.1f%n",
                name, warmup + iterations * SAMPLES, expected, (double) ns[SAMPLES / 2] / iterations,
                (double) allocations[SAMPLES / 2] / iterations);
    }
}
