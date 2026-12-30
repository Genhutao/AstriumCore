package com.mcchajian.rt.bukkit;

import com.mcchajian.rt.NativeBridge;
import org.bukkit.Chunk;
import org.bukkit.plugin.Plugin;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

/** Durable forced tickets live in the dimension store. Plugin tickets are owned
 * by one enabled plugin and are discarded on disable, even during a reload. */
final class ChunkTickets {
    private final McWorld world;
    private final Map<Plugin, LinkedHashSet<Long>> owners = new LinkedHashMap<>();

    ChunkTickets(McWorld world) { this.world = world; }

    private static void checkOwner(Plugin plugin) {
        if (plugin == null) throw new IllegalArgumentException("Missing plugin");
    }

    private Chunk handle(long key) {
        return world.chunkHandle((int) key, (int) (key >>> 32));
    }

    boolean forced(int x, int z) {
        return NativeBridge.worldChunkForced(world.dimensionId(), x, z);
    }

    void force(int x, int z, boolean enable) {
        if (!NativeBridge.worldSetChunkForced(world.dimensionId(), x, z, enable)) {
            throw new IllegalStateException("Cannot update forced chunk " + world.getName() + " " + x + "," + z);
        }
    }

    Collection<Chunk> forced() {
        long[] keys = NativeBridge.worldForcedChunks(world.dimensionId());
        if (keys == null) throw new IllegalStateException("Cannot read tickets for " + world.getName());
        List<Chunk> chunks = new ArrayList<>(keys.length);
        for (long key : keys) chunks.add(handle(key));
        return List.copyOf(chunks);
    }

    synchronized boolean add(int x, int z, Plugin plugin) {
        checkOwner(plugin);
        if (!plugin.isEnabled()) throw new IllegalStateException("Plugin is disabled");
        long key = Chunk.getChunkKey(x, z);
        var existing = owners.get(plugin);
        if (existing != null && existing.contains(key)) return false;
        if (!world.loadChunk(x, z, true)) return false;
        return owners.computeIfAbsent(plugin, ignored -> new LinkedHashSet<>()).add(key);
    }

    synchronized boolean remove(int x, int z, Plugin plugin) {
        checkOwner(plugin);
        var keys = owners.get(plugin);
        if (keys == null || !keys.remove(Chunk.getChunkKey(x, z))) return false;
        if (keys.isEmpty()) owners.remove(plugin);
        return true;
    }

    synchronized void removeAll(Plugin plugin) {
        checkOwner(plugin);
        owners.remove(plugin);
    }

    synchronized Collection<Plugin> owners(int x, int z) {
        long key = Chunk.getChunkKey(x, z);
        List<Plugin> result = new ArrayList<>();
        owners.forEach((plugin, keys) -> {
            if (keys.contains(key)) result.add(plugin);
        });
        return List.copyOf(result);
    }

    synchronized Map<Plugin, Collection<Chunk>> snapshot() {
        if (owners.isEmpty()) return Map.of();
        Map<Plugin, Collection<Chunk>> result = new LinkedHashMap<>();
        owners.forEach((plugin, keys) -> result.put(plugin, keys.stream().map(this::handle).toList()));
        return Collections.unmodifiableMap(result);
    }
}
