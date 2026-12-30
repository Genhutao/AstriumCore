package com.mcchajian.rt.command.builtin;

import java.util.LinkedHashMap;
import java.util.function.Supplier;

import com.mcchajian.rt.command.CommandFunctions;
import com.mcchajian.rt.command.CommandResults;

/** Bounded parsed programs. Never store a sender, a target, a random draw or a query result. */
final class CommandPrograms {
    private static final int MAX_ENTRIES = 64;
    private static final int MAX_BYTES = 4 * 1024 * 1024;
    private static final CommandPrograms AUTOMATIC = new CommandPrograms();

    record Plan<T>(T code, int sourceBytes, int nodes) {
        int weight(String id) { return id.length() * 2 + sourceBytes + nodes * 256; }
    }

    private record Key(Class<?> kind, String id) {}

    private final LinkedHashMap<Key, Plan<?>> entries = new LinkedHashMap<>(16, .75f, true);
    private long generation;
    private int weight;

    private CommandPrograms() {}

    static <T> T compile(Class<T> kind, String id, Supplier<Plan<T>> read) {
        long stamp = CommandFunctions.automaticGeneration();
        if (stamp != 0) {
            synchronized (AUTOMATIC) {
                return AUTOMATIC.get(kind, id, read, stamp);
            }
        }
        // A normal command observes the file as it exists at dispatch. Its sibling
        // branches can reuse the program until the root returns or a pack is reloaded.
        CommandPrograms fork = CommandResults.forkLocal(CommandPrograms.class, CommandPrograms::new);
        return fork == null ? read.get().code()
                : fork.get(kind, id, read, CommandFunctions.resourceGeneration());
    }

    private <T> T get(Class<T> kind, String id, Supplier<Plan<T>> read, long stamp) {
        if (generation != stamp) {
            generation = stamp;
            entries.clear();
            weight = 0;
        }
        Key key = new Key(kind, id);
        Plan<?> entry = entries.get(key);
        if (entry != null) return kind.cast(entry.code());
        Plan<T> program = read.get();
        int cost = program.weight(id);
        if (cost > MAX_BYTES) return program.code();
        while (entries.size() >= MAX_ENTRIES || weight + cost > MAX_BYTES) {
            var removed = entries.pollFirstEntry();
            weight -= removed.getValue().weight(removed.getKey().id());
        }
        entries.put(key, program);
        weight += cost;
        return program.code();
    }
}
