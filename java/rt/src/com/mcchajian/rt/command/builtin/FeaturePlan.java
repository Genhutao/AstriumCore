package com.mcchajian.rt.command.builtin;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;
import java.util.random.RandomGenerator;

import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.command.CommandSender;

import com.mcchajian.rt.BlockRegistry;
import com.mcchajian.rt.command.builtin.BlockStates.Resolved;

/**
 * One /place feature operation. All reads (including height, chunk, soil and clearance checks)
 * and simulated writes precede the first event or world mutation. Nested features share budgets
 * and see the same tentative changes. No implicit chunk loads or access to block-entity payloads.
 */
final class FeaturePlan {
    @FunctionalInterface
    interface Feature {
        boolean generate(FeaturePlan plan, Pos at);
    }

    @FunctionalInterface
    interface Provider {
        Resolved sample(RandomGenerator random);
    }

    record Pos(int x, int y, int z) {
        Pos add(int dx, int dy, int dz) {
            return new Pos(x + dx, y + dy, z + dz);
        }
        Pos above() { return add(0, 1, 0); }
        Pos below() { return add(0, -1, 0); }
    }

    record Target(Set<String> blocks, Resolved output) {}
    record Range(int min, int max) {
        int sample(RandomGenerator random) { return random.nextInt(min, max + 1); }
    }

    record Tree(Provider trunk, Provider leaves, Provider soil, boolean forceDirt,
                int base, int first, int second, String shape, Range height,
                Range radius, Range offset, int limit, int lower, int upper, boolean ignoreVines) {}

    private static final int[][] FACES = {{0, -1, 0}, {0, 1, 0}, {-1, 0, 0}, {1, 0, 0},
            {0, 0, -1}, {0, 0, 1}};
    private static final Set<String> DIRT = Set.of("minecraft:grass_block", "minecraft:dirt",
            "minecraft:coarse_dirt", "minecraft:podzol", "minecraft:rooted_dirt",
            "minecraft:mycelium", "minecraft:moss_block", "minecraft:pale_moss_block",
            "minecraft:mud", "minecraft:muddy_mangrove_roots");
    private static final Set<String> PLANTS = Set.of("short_grass", "tall_grass", "fern", "large_fern",
            "azalea", "flowering_azalea", "poppy", "dandelion", "oxeye_daisy", "allium",
            "blue_orchid", "azure_bluet", "cornflower", "lily_of_the_valley", "lilac", "peony",
            "rose_bush", "sunflower", "torchflower", "pink_petals", "wildflowers", "bush");
    private static final Set<String> DOUBLE = Set.of("tall_grass", "large_fern", "lilac", "peony",
            "rose_bush", "sunflower");
    private final CommandBlocks.Sparse edits;
    private final Map<Integer, String> ids = new HashMap<>();
    private final Map<Integer, Resolved> upperHalves = new HashMap<>();
    private int remainingReads = 131072;
    private int remainingCalls = 4096;
    final RandomGenerator random = ThreadLocalRandom.current();

    FeaturePlan(World world, int dimension) {
        edits = new CommandBlocks.Sparse(world, dimension, "Feature");
    }

    void validateOrigin(Pos at) {
        edits.validateBox(at.x, at.y, at.z, 1, 1, 1);
    }

    boolean run(Feature feature, Pos at) {
        if (--remainingCalls < 0) throw new IllegalArgumentException("Feature execution limit exceeded");
        return feature.generate(this, at);
    }

    private int state(Pos at) {
        if (--remainingReads < 0) throw new IllegalArgumentException("Feature read limit exceeded");
        return edits.read(at.x, at.y, at.z);
    }

    String id(Pos at) {
        int value = state(at);
        return ids.computeIfAbsent(value, key -> {
            String found = BlockStates.blockIdOfState(key);
            return found == null ? "" : found;
        });
    }

    private boolean air(Pos at) { return BlockStates.isAir(state(at)); }

    private boolean solid(Pos at) {
        Material material = BlockRegistry.materialOfState(state(at));
        return material != null && material.isSolid();
    }

    private boolean put(Pos at, Resolved block) {
        if (state(at) == block.state) return false;
        edits.put(at.x, at.y, at.z, block.state, false);
        return true;
    }

    int publish(CommandSender sender) {
        return edits.publish(sender);
    }

    static Resolved with(Resolved base, String key, String value) {
        Map<String, String> props = new LinkedHashMap<>(base.requestedProps);
        props.put(key, value);
        StringBuilder token = new StringBuilder(base.blockId).append('[');
        for (Map.Entry<String, String> e : props.entrySet()) {
            if (token.charAt(token.length() - 1) != '[') token.append(',');
            token.append(e.getKey()).append('=').append(e.getValue());
        }
        return BlockStates.resolve(token.append(']').toString());
    }

    boolean simple(Pos at, Provider provider) {
        if (!air(at)) return false;
        Resolved block = provider.sample(random);
        String name = block.blockId;
        if ((PLANTS.contains(name) || name.endsWith("_sapling") || name.endsWith("_tulip"))
                && !DIRT.contains(id(at.below())) && !"minecraft:farmland".equals(id(at.below()))) {
            return false;
        }
        if ("spore_blossom".equals(name) && !solid(at.above())) return false;
        if ((name.endsWith("_carpet") || "snow".equals(name)) && !solid(at.below())) return false;
        if (DOUBLE.contains(name)) {
            if (!air(at.above())) return false;
            Resolved upper = upperHalves.computeIfAbsent(block.state, key -> with(block, "half", "upper"));
            put(at, with(block, "half", "lower"));
            return put(at.above(), upper);
        }
        return put(at, block);
    }

    boolean pile(Pos origin, Provider provider) {
        int rx = random.nextInt(2, 4);
        int rz = random.nextInt(2, 4);
        boolean placed = false;
        for (int y = 0; y <= 1; ++y) {
            for (int x = -rx; x <= rx; ++x) {
                for (int z = -rz; z <= rz; ++z) {
                    Pos at = origin.add(x, y, z);
                    if (!air(at) || !solid(at.below())) continue;
                    double d = (double) x * x / (rx * rx) + (double) z * z / (rz * rz);
                    if (d > (y == 0 ? 0.60 : 0.12) + random.nextDouble() * 0.55) continue;
                    placed |= put(at, provider.sample(random));
                }
            }
        }
        return placed;
    }

    boolean patch(Pos origin, Feature nested, int tries, int horizontal, int vertical) {
        boolean placed = false;
        for (int i = 0; i < tries; i++) {
            Pos at = origin.add(spread(horizontal), spread(vertical), spread(horizontal));
            placed |= run(nested, at);
        }
        return placed;
    }

    private int spread(int n) { return random.nextInt(n + 1) - random.nextInt(n + 1); }

    private boolean treeSpace(Pos at, boolean ignoreVines) {
        if (air(at)) return true;
        String id = id(at);
        if (!id.startsWith("minecraft:")) return false;
        return id.endsWith("_leaves") || id.endsWith("_sapling") || id.equals("minecraft:short_grass")
                || id.equals("minecraft:fern") || id.equals("minecraft:snow")
                || ignoreVines && id.equals("minecraft:vine");
    }

    boolean tree(Pos root, Tree t) {
        int h = t.base + random.nextInt(t.first + 1) + random.nextInt(t.second + 1);
        int radius = t.radius.sample(random);
        int depth = t.height.sample(random);
        int offset = t.offset.sample(random);
        boolean spruce = "spruce_foliage_placer".equals(t.shape);
        boolean pine = "pine_foliage_placer".equals(t.shape);
        if (spruce) depth = Math.max(1, h - depth);
        if (pine) radius += random.nextInt(depth + 1);
        int top = h + offset;
        int bottom = Math.max(0, top - depth);
        Pos soil = root.below();
        String ground = id(soil);
        if (!DIRT.contains(ground) && !"minecraft:farmland".equals(ground)) return false;
        for (int y = 0; y <= h + 1; ++y) {
            int clearance = y < t.limit ? t.lower : t.upper;
            for (int x = -clearance; x <= clearance; ++x) {
                for (int z = -clearance; z <= clearance; ++z) {
                    if (!treeSpace(root.add(x, y, z), t.ignoreVines)) return false;
                }
            }
        }
        // Compute the entire canopy before staging trunk/soil. A blocked tree inside a random
        // patch must leave no changes for another attempt to observe.
        List<Pos> leaves = new ArrayList<>();
        for (int y = top; y >= bottom; --y) {
            int belowTop = top - y;
            int size;
            if (spruce) size = Math.min(radius, (belowTop + 1) / 2) - (belowTop > 2 && belowTop % 2 == 1 ? 1 : 0);
            else if (pine) size = Math.min(radius, belowTop) - (belowTop == depth && depth > 1 ? 1 : 0);
            else size = radius - 1 + belowTop / 2;
            size = Math.max(0, size);
            for (int x = -size; x <= size; ++x) {
                for (int z = -size; z <= size; ++z) {
                    if (x == 0 && z == 0 && y < h) continue;
                    if (size > 0 && Math.abs(x) == size && Math.abs(z) == size
                            && (belowTop == 0 || spruce || pine || random.nextBoolean())) continue;
                    Pos at = root.add(x, y, z);
                    if (!treeSpace(at, t.ignoreVines)) return false;
                    leaves.add(at);
                }
            }
        }
        if (t.forceDirt || ground.equals("minecraft:grass_block") || ground.equals("minecraft:farmland")
                || ground.equals("minecraft:mycelium")) put(soil, t.soil.sample(random));
        for (int y = 0; y < h; ++y) put(root.add(0, y, 0), t.trunk.sample(random));
        Map<Long, Resolved> distances = new HashMap<>();
        for (Pos at : leaves) {
            Resolved leaf = t.leaves.sample(random);
            if (leaf.blockId.endsWith("_leaves") && !leaf.blockId.contains(":")) {
                int distance = Math.min(7, Math.abs(at.x - root.x) + Math.abs(at.z - root.z)
                        + Math.max(0, at.y - root.y - h + 1));
                long cacheKey = ((long) leaf.state << 3) | distance;
                Resolved sampled = leaf;
                leaf = distances.computeIfAbsent(cacheKey, key ->
                        with(sampled, "distance", Integer.toString(distance)));
            }
            put(at, leaf);
        }
        return true;
    }

    /** Grow a connected, bounded vein, never crossing a non-matching block. */
    boolean ore(Pos origin, int size, double discard, List<Target> targets) {
        List<Pos> frontier = new ArrayList<>();
        Set<Pos> seen = new HashSet<>();
        frontier.add(origin);
        seen.add(origin);
        boolean changed = false;
        int matched = 0;
        while (matched < size && !frontier.isEmpty()) {
            int index = random.nextInt(frontier.size());
            Pos at = frontier.get(index);
            frontier.set(index, frontier.get(frontier.size() - 1));
            frontier.remove(frontier.size() - 1);
            String id = id(at);
            for (Target target : targets) {
                if (!target.blocks.contains(id)) continue;
                matched++;
                if (discard == 0 || random.nextDouble() >= discard || !exposed(at)) {
                    changed |= put(at, target.output);
                }
                if (matched < size) {
                    for (int[] d : FACES) {
                        Pos next = at.add(d[0], d[1], d[2]);
                        if (seen.add(next)) frontier.add(next);
                    }
                }
                break;
            }
        }
        return changed;
    }

    private boolean exposed(Pos at) {
        for (int[] d : FACES) {
            if (air(at.add(d[0], d[1], d[2]))) return true;
        }
        return false;
    }

    boolean rock(Pos origin, Resolved stone, Set<String> ground) {
        Pos at = origin;
        int floor = edits.minHeight();
        while (at.y > floor + 2 && air(at.below())) at = at.below();
        if (at.y <= floor + 2 || !ground.contains(id(at.below()))) return false;
        boolean placed = false;
        for (int i = 0; i < 3; ++i) {
            int rx = random.nextInt(2), ry = random.nextInt(2), rz = random.nextInt(2);
            for (int x = -rx; x <= rx; ++x) {
                for (int y = -ry; y <= ry; ++y) {
                    for (int z = -rz; z <= rz; ++z) {
                        Pos p = at.add(x, y, z);
                        if (x * x + y * y + z * z <= 2 && (air(p) || ground.contains(id(p)))) {
                            placed |= put(p, stone);
                        }
                    }
                }
            }
            at = at.add(spread(1), -random.nextInt(2), spread(1));
        }
        return placed;
    }
}
