package com.mcchajian.rt.command;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.IdentityHashMap;
import java.util.concurrent.atomic.AtomicReferenceArray;

/**
 * Parsed input only. An evaluation owns all random state, source context, work counters and output.
 * A direct-mapped cache bounds retention even when every requested ID is missing or distinct.
 */
final class LootDefinition {
    static final int MAX_WORK = 65_536;
    static final int MAX_TEXT = 1024 * 1024;
    private static final int SLOTS = 512;
    private static final AtomicReferenceArray<Entry> HOT = new AtomicReferenceArray<>(SLOTS);
    private record Entry(long generation, String id, LootDefinition value) {}
    private static final class Fork {
        final Entry[] slots = new Entry[32];
    }

    final JsonObject root;
    final int characters;
    final int work;
    private final IdentityHashMap<JsonElement, Integer> costs = new IdentityHashMap<>(8);

    private LootDefinition(String id, String text) {
        characters = text.length();
        if (characters > MAX_TEXT) throw new IllegalArgumentException("Loot table input limit exceeded at " + id);
        JsonElement json = ResourceJson.parse(text, "Loot table", id);
        if (!json.isJsonObject()) throw new IllegalArgumentException("Loot table " + id + " must be a JSON object");
        root = json.getAsJsonObject();
        work = measure(root, 0, id);
    }

    /** Keep direct command reads live. Only links and reparse points require canonical resolution. */
    static String readPack(Path pack, Path file, String relativePath) throws IOException {
        Path root = pack.toAbsolutePath().normalize();
        Path target = file.toAbsolutePath().normalize();
        if (!target.startsWith(root)) throw outside(relativePath);
        BasicFileAttributes attrs = Files.readAttributes(target, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        long length = attrs.size();
        for (Path node = target; !node.equals(root); node = node.getParent()) {
            if (!node.equals(target)) {
                attrs = Files.readAttributes(node, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            }
            if (!attrs.isSymbolicLink() && !attrs.isOther()) continue;
            target = target.toRealPath();
            if (!target.startsWith(root.toRealPath())) throw outside(relativePath);
            length = Files.size(target);
            break;
        }
        if (length > MAX_TEXT) throw new IllegalArgumentException("Loot table input limit exceeded at " + relativePath);
        byte[] bytes = new byte[(int) length + 1];
        try (var input = Files.newInputStream(target, LinkOption.NOFOLLOW_LINKS)) {
            int count = input.readNBytes(bytes, 0, bytes.length);
            if (count != length) throw new IllegalArgumentException("Loot table changed while reading " + relativePath);
            return new String(bytes, 0, count, StandardCharsets.UTF_8);
        }
    }

    private static IllegalArgumentException outside(String relativePath) {
        return new IllegalArgumentException("Loot table escapes its data pack: " + relativePath);
    }

    static LootDefinition read(String id, long generation) {
        Fork fork = generation == 0 ? CommandResults.forkLocal(Fork.class, Fork::new) : null;
        if (fork != null) generation = CommandFunctions.resourceGeneration();
        boolean cache = generation != 0 && id.length() <= 256;
        int hash = id.hashCode();
        int slot = (hash ^ (hash >>> 16)) & ((fork == null ? SLOTS : fork.slots.length) - 1);
        if (cache) {
            Entry entry = fork == null ? HOT.get(slot) : fork.slots[slot];
            if (entry != null && entry.generation == generation && entry.id.equals(id)) return entry.value;
        }
        String text = LootTables.readTableText(id);
        LootDefinition value = text == null ? null : new LootDefinition(id, text);
        // No blocking I/O or JSON parsing under a shared lock. Duplicate cold parses
        // are harmless. A generation change makes both present and missing entries stale.
        if (cache && (value == null || value.characters <= 4096 && value.work <= 256)
                && generation == CommandFunctions.resourceGeneration()) {
            Entry entry = new Entry(generation, id, value);
            if (fork == null) HOT.set(slot, entry);
            else fork.slots[slot] = entry;
        }
        return value;
    }

    int cost(JsonElement node) { return costs.getOrDefault(node, 1); }

    private int measure(JsonElement json, int depth, String id) {
        if (depth > 64) throw new IllegalArgumentException("Loot table JSON nesting too deep at " + id);
        int size = 1;
        if (json.isJsonArray()) {
            for (JsonElement child : json.getAsJsonArray()) size += measure(child, depth + 1, id);
        } else if (json.isJsonObject()) {
            JsonObject object = json.getAsJsonObject();
            for (var entry : object.entrySet()) {
                int nodes = measure(entry.getValue(), depth + 1, id);
                size += entry.getKey().length() / 128 + nodes;
                if ("functions".equals(entry.getKey()) && entry.getValue().isJsonArray()) {
                    costs.put(entry.getValue(), nodes);
                }
            }
            if (object.has("entries")) costs.put(object, size);
        } else if (json.isJsonPrimitive() && json.getAsJsonPrimitive().isString()) {
            size += json.getAsString().length() / 128;
        }
        if (size > MAX_WORK) throw new IllegalArgumentException("Loot table work limit exceeded at " + id);
        return size;
    }
}
