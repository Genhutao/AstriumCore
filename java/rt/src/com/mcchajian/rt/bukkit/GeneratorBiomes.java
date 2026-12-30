package com.mcchajian.rt.bukkit;

import com.mcchajian.rt.NativeBridge;
import org.bukkit.Location;
import org.bukkit.block.Biome;
import org.bukkit.generator.BiomeProvider;
import org.bukkit.generator.WorldInfo;
import org.bukkit.util.BiomeSearchResult;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;

/** Immutable generator inputs. No store pointers or live chunk access after construction. */
final class GeneratorBiomes extends BiomeProvider {
    private final McWorld world;
    private final int dimension;
    private final long seed;
    private final List<Biome> possible;
    private final Biome[] byWire;

    GeneratorBiomes(McWorld world) {
        this.world = world;
        dimension = world.dimensionId();
        final long[] source = NativeBridge.worldBiomeSource(dimension);
        if (source == null || source.length < 2) {
            throw new UnsupportedOperationException("No reproducible biome generator for " + world.getName());
        }
        seed = source[0];
        final int highest = Math.toIntExact(Arrays.stream(source, 1, source.length).max().orElseThrow());
        byWire = new Biome[highest + 1];
        final ArrayList<Biome> all = new ArrayList<>(source.length - 1);
        for (int i = 1; i < source.length; ++i) {
            final int id = Math.toIntExact(source[i]);
            if (byWire[id] != null) continue;
            byWire[id] = McBiome.byKey(NativeBridge.worldBiomeWireKey(id));
            all.add(byWire[id]);
        }
        possible = List.copyOf(all);
    }

    @Override public List<Biome> getBiomes(WorldInfo info) { return possible; }

    @Override public Biome getBiome(WorldInfo info, int x, int y, int z) {
        if (possible.size() == 1) return possible.getFirst();
        final int wire = NativeBridge.worldSampleBiome(seed, dimension, x, z);
        if (wire < 0 || wire >= byWire.length || byWire[wire] == null) {
            throw new IllegalArgumentException("No generated biome at " + x + "," + y + "," + z);
        }
        return byWire[wire];
    }

    BiomeSearchResult find(Location origin, int radius, int horizontal, int vertical, Biome[] requested) {
        Objects.requireNonNull(origin, "origin").checkFinite();
        Objects.requireNonNull(requested, "biomes");
        if (radius < 0 || horizontal < 1 || vertical < 1) {
            throw new IllegalArgumentException("Radius must be nonnegative and search intervals positive");
        }
        final int x = origin.getBlockX(), z = origin.getBlockZ();
        if (x < -30_000_000 || x > 30_000_000 || z < -30_000_000 || z > 30_000_000) {
            throw new IllegalArgumentException("Search origin outside world bounds");
        }
        for (Biome candidate : requested) Objects.requireNonNull(candidate, "biome");
        final int[] ids = new int[possible.size()];
        int count = 0;
        for (int wire = 0; wire < byWire.length; ++wire) {
            final Biome biome = byWire[wire];
            if (biome == null) continue;
            for (Biome target : requested) {
                if (biome == target || biome.getKey().equals(target.getKey())) {
                    ids[count++] = wire;
                    break;
                }
            }
        }
        if (count == 0) return null;
        // In a column-constant generator the first vertical sample is always
        // decisive. Paper starts at the supplied Y clamped to these bounds.
        final int y = Math.clamp(origin.getBlockY(), world.getMinHeight() + 1, world.getMaxHeight());
        if (possible.size() == 1) return new Match(possible.getFirst(), new Location(world, x, y, z));
        final int[] found = NativeBridge.worldFindBiome(seed, dimension, x, z, radius, horizontal,
                Arrays.copyOf(ids, count));
        if (found == null) return null;
        return new Match(byWire[found[2]], new Location(world, found[0], y, found[1]));
    }

    private record Match(Biome biome, Location location) implements BiomeSearchResult {
        @Override public Biome getBiome() { return biome; }
        @Override public Location getLocation() { return location; }
    }
}
