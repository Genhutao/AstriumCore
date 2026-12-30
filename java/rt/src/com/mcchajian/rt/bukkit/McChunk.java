package com.mcchajian.rt.bukkit;

import com.mcchajian.rt.NativeBridge;
import org.bukkit.Chunk;
import org.bukkit.ChunkSnapshot;
import org.bukkit.block.Biome;
import org.bukkit.block.Block;
import org.bukkit.block.BlockState;
import org.bukkit.block.data.BlockData;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.generator.structure.GeneratedStructure;
import org.bukkit.generator.structure.Structure;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.plugin.Plugin;

import java.util.Collection;
import java.util.Objects;
import java.util.function.Predicate;

/** A coordinate handle, never a pointer into the store. */
final class McChunk implements Chunk {
    private final McWorld world;
    private final int x, z;

    McChunk(McWorld world, int x, int z) {
        this.world = world;
        this.x = x;
        this.z = z;
    }

    @Override public McWorld getWorld() { return world; }
    @Override public int getX() { return x; }
    @Override public int getZ() { return z; }
    @Override public boolean isLoaded() { return world.isChunkLoaded(x, z); }
    @Override public boolean isGenerated() { return world.isChunkGenerated(x, z); }
    @Override public boolean load() { return load(true); }
    @Override public boolean load(boolean generate) { return world.loadChunk(x, z, generate); }
    @Override public boolean unload() { return unload(true); }
    @Override public boolean unload(boolean save) { return world.unloadChunk(x, z, save); }

    @Override public Block getBlock(int localX, int y, int localZ) {
        McChunkSnapshot.checkPosition(localX, y, localZ, world.getMinHeight(), world.getMaxHeight());
        return world.getBlockAt(x * 16 + localX, y, z * 16 + localZ);
    }

    @Override public ChunkSnapshot getChunkSnapshot(boolean height, boolean biomes,
                                                    boolean climate, boolean light) {
        return McChunkSnapshot.capture(this, height, biomes || climate, light);
    }

    @Override public boolean contains(BlockData data) {
        return getChunkSnapshot(false, false, false, false).contains(data);
    }
    @Override public boolean contains(Biome biome) {
        return getChunkSnapshot(false, true, false, false).contains(biome);
    }

    @Override public boolean isEntitiesLoaded() { return isLoaded(); }
    @Override public Entity[] getEntities() {
        McWorld.requireEntityThread();
        if (!isEntitiesLoaded()) return new Entity[0];
        return world.getEntities().stream().filter(entity -> {
            final var location = entity.getLocation();
            return location.getWorld() == world && (location.getBlockX() >> 4) == x
                    && (location.getBlockZ() >> 4) == z;
        }).toArray(Entity[]::new);
    }
    @Override public BlockState[] getTileEntities(boolean useSnapshot) {
        return getTileEntities(block -> true, useSnapshot).toArray(BlockState[]::new);
    }
    @Override public Collection<BlockState> getTileEntities(Predicate<? super Block> filter, boolean useSnapshot) {
        return McChunkSnapshot.capture(this, false, false, false)
                .tiles(this, Objects.requireNonNull(filter), useSnapshot);
    }

    @Override public Collection<Player> getPlayersSeeingChunk() { return world.getPlayersSeeingChunk(x, z); }
    @Override public LoadLevel getLoadLevel() {
        if (!isLoaded()) return LoadLevel.UNLOADED;
        final int distance = world.getSimulationDistance();
        for (Player viewer : getPlayersSeeingChunk()) {
            final var pos = viewer.getLocation();
            if (Math.abs((pos.getBlockX() >> 4) - x) <= distance
                    && Math.abs((pos.getBlockZ() >> 4) - z) <= distance) return LoadLevel.ENTITY_TICKING;
        }
        return LoadLevel.BORDER;
    }

    @Override public boolean isSlimeChunk() {
        // The int products deliberately wrap before promotion to long.
        long salt = world.getSeed() + x * x * 4987142 + x * 5947611
                + (long) (z * z) * 4392871L + z * 389711;
        return new java.util.Random(salt ^ 987234911L).nextInt(10) == 0;
    }

    @Override public boolean isForceLoaded() { return world.isChunkForceLoaded(x, z); }
    @Override public void setForceLoaded(boolean value) { world.setChunkForceLoaded(x, z, value); }
    @Override public boolean addPluginChunkTicket(Plugin plugin) { return world.addPluginChunkTicket(x, z, plugin); }
    @Override public boolean removePluginChunkTicket(Plugin plugin) { return world.removePluginChunkTicket(x, z, plugin); }
    @Override public Collection<Plugin> getPluginChunkTickets() { return world.getPluginChunkTickets(x, z); }

    @Override public long getInhabitedTime() {
        requireResident();
        long ticks = NativeBridge.worldChunkInhabitedTime(world.dimensionId(), x, z);
        if (ticks < 0) throw new IllegalStateException("Invalid InhabitedTime in " + this);
        return ticks;
    }

    @Override public void setInhabitedTime(long ticks) {
        if (ticks < 0) throw new IllegalArgumentException("Negative inhabited time");
        requireResident();
        if (!NativeBridge.worldSetChunkInhabitedTime(world.dimensionId(), x, z, ticks)) {
            throw new IllegalStateException("Cannot set InhabitedTime in " + this);
        }
    }

    @Override public PersistentDataContainer getPersistentDataContainer() {
        requireResident();
        return world.chunkData(x, z);
    }

    private void requireResident() {
        if (!isLoaded() && !load(false)) throw new IllegalStateException("Missing " + this);
    }

    @Override public Collection<GeneratedStructure> getStructures() { return world.getStructures(x, z); }
    @Override public Collection<GeneratedStructure> getStructures(Structure type) {
        return world.getStructures(x, z, type);
    }

    @Override public int hashCode() {
        return (System.identityHashCode(world) * 31 + x) * 31 + z;
    }
    @Override public boolean equals(Object obj) {
        return obj instanceof McChunk other && world == other.world && x == other.x && z == other.z;
    }
    @Override public String toString() {
        return "Chunk[" + world.getName() + ", " + x + ", " + z + "]";
    }
}
