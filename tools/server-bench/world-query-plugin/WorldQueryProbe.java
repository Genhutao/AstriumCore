package probe;

import io.papermc.paper.math.Position;
import io.papermc.paper.registry.RegistryAccess;
import io.papermc.paper.registry.RegistryKey;
import org.bukkit.Bukkit;
import org.bukkit.NamespacedKey;
import org.bukkit.Registry;
import org.bukkit.generator.structure.GeneratedStructure;
import org.bukkit.generator.structure.Structure;
import org.bukkit.generator.structure.StructureType;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.block.Biome;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.generator.BiomeProvider;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.util.BiomeSearchResult;

import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

/** Compiled solely against the Paper API. No implementation classes on javac's classpath. */
@SuppressWarnings({"deprecation", "removal"})
public final class WorldQueryProbe extends JavaPlugin {
    private int checks;

    private void check(boolean ok, String message) {
        ++checks;
        if (!ok) throw new AssertionError(message);
    }

    private void invalid(Runnable action) {
        try { action.run(); }
        catch (IllegalArgumentException expected) { ++checks; return; }
        throw new AssertionError("expected invalid argument");
    }

    private record Found(int x, int z, Biome biome) {}

    private static Found reference(BiomeProvider provider, Location start, int radius, int interval,
                                   Set<Biome> targets) {
        int x = start.getBlockX(), z = start.getBlockZ(), steps = 1, direction = 0, remaining = 1;
        int width = 2 * (radius / interval) + 1;
        for (int i = 0; i < width * width; i++) {
            Biome biome = provider.getBiome(start.getWorld(), x, start.getBlockY(), z);
            if (targets.contains(biome)) return new Found(x, z, biome);
            switch (direction % 4) {
                case 0 -> x += interval;
                case 1 -> z += interval;
                case 2 -> x -= interval;
                default -> z -= interval;
            }
            if (--remaining == 0) {
                if (++direction % 2 == 0) ++steps;
                remaining = steps;
            }
        }
        return null;
    }

    private void compare(Location start, int radius, int interval, Found expected, BiomeSearchResult actual) {
        World world = start.getWorld();
        String label = "origin=" + start + " radius=" + radius + " interval=" + interval;
        if (expected == null) {
            check(actual == null, "unexpected hit " + label);
            return;
        }
        check(actual != null && expected.biome == actual.getBiome(), "biome " + expected + " " + label);
        Location pos = actual.getLocation();
        int y = Math.clamp(start.getBlockY(), world.getMinHeight() + 1, world.getMaxHeight());
        check(pos.getWorld() == world && pos.getX() == expected.x && pos.getY() == y && pos.getZ() == expected.z,
                "position " + pos + " expected " + expected + " " + label);
    }

    private void biomes(World world, boolean flat) throws Exception {
        BiomeProvider provider = world.vanillaBiomeProvider();
        List<Biome> possible = provider.getBiomes(world);
        int count = switch (world.getEnvironment()) {
            case NETHER -> 5;
            case THE_END -> 1;
            default -> flat ? 1 : 13;
        };
        check(possible.size() == count && Set.copyOf(possible).size() == count, "biome source " + possible);
        if (flat) check(possible.equals(List.of(Biome.PLAINS)), "flat provider");
        int loaded = world.getLoadedChunks().length;
        Location origin = new Location(world, -8102.25, 127.75, 4350.875, 25, 35);
        int ox = origin.getBlockX(), oz = origin.getBlockZ();
        check(!world.isChunkLoaded(ox >> 4, oz >> 4), "remote origin");
        Biome natural = provider.getBiome(world, ox, 127, oz);
        check(world.getBiome(ox, 127, oz) == natural, "unloaded sample");
        check(possible.contains(natural) && world.getBiomeProvider().getBiome(world, ox, 127, oz) == natural,
                "provider registry identity");
        check(world.locateNearestBiome(origin, 100, Biome.DEEP_DARK) == null, "impossible biome");
        check(world.locateNearestBiome(origin, 100, new Biome[0]) == null, "empty search");
        invalid(() -> world.locateNearestBiome(origin, 128, 0, 5, natural));
        invalid(() -> world.locateNearestBiome(origin, -1, natural));
        invalid(() -> world.locateNearestBiome(origin, 1, 4, 0, natural));
        for (int y : new int[]{-1000, 1000, 65}) {
            Location at = new Location(world, ox, y, oz);
            compare(at, 0, 32, new Found(ox, oz, natural), world.locateNearestBiome(at, 0, natural, natural));
        }
        int hits = 0, remote = 0;
        for (Biome target : possible) {
            for (int step : new int[]{3, 8, 13, 32}) {
                int radius = step == 3 ? 60 : 192;
                Found hit = reference(provider, origin, radius, step, Set.of(target));
                BiomeSearchResult result = world.locateNearestBiome(origin, radius, step, 7, target);
                compare(origin, radius, step, hit, result);
                if (hit != null) {
                    hits++;
                    if (hit.x != ox || hit.z != oz) ++remote;
                }
                if (step == 32) compare(origin, radius, step, hit, world.locateNearestBiome(origin, radius, target));
                if (step == 8 || step == 13) {
                    Location old = step == 8 ? world.locateNearestBiome(origin, target, radius)
                                             : world.locateNearestBiome(origin, target, radius, step);
                    check(Objects.equals(old, result == null ? null : result.getLocation()), "deprecated search");
                }
            }
        }
        check(hits > 0 && (count == 1 || remote > 0), "query coverage");
        if (count > 1) {
            var members = possible.stream().filter(b -> b != natural).toList();
            var expected = reference(provider, origin, 256, 11, Set.copyOf(members));
            compare(origin, 256, 11, expected,
                    world.locateNearestBiome(origin, 256, 11, 8, members.toArray(Biome[]::new)));
        }
        check(world.getLoadedChunks().length == loaded && !world.isChunkLoaded(ox >> 4, oz >> 4),
                "generator query loaded chunks");
        check(origin.getX() == -8102.25 && origin.getYaw() == 25, "search mutated the argument");
        final AtomicReference<Throwable> problem = new AtomicReference<>();
        Thread worker = new Thread(() -> {
            try {
                if (provider.getBiome(world, ox, 127, oz) != natural) throw new AssertionError("async biome");
            } catch (Throwable thrown) { problem.set(thrown); }
        });
        worker.start();
        worker.join(5000);
        check(!worker.isAlive() && problem.get() == null, "pure async sample " + problem.get());

        final int x = 6, y = 66, z = 6;
        check(world.loadChunk(0, 0, true), "load edit origin");
        Biome base = provider.getBiome(world, x, y, z);
        Biome original = world.getBiome(x, y, z);
        world.setBiome(x, y, z, Biome.DEEP_DARK);
        check(world.getBiome(x, y, z) == Biome.DEEP_DARK && world.getBlockAt(x, y, z).getBiome() == Biome.DEEP_DARK,
                "edited live quart");
        check(provider.getBiome(world, x, y, z) == base && world.locateNearestBiome(
                new Location(world, x, y, z), 0, Biome.DEEP_DARK) == null, "overlay affected generator");
        int changed = 0, blended = 0;
        for (int a = 2; a <= 10; ++a) for (int b = 62; b <= 70; ++b) for (int c = 2; c <= 10; ++c) {
            Biome sample = world.getComputedBiome(a, b, c);
            if (sample == Biome.DEEP_DARK) ++changed;
            if (sample != world.getBiome(a, b, c)) ++blended;
            check(sample == world.getBlockAt(a, b, c).getComputedBiome(), "block computed biome");
        }
        check(changed > 0 && blended > 0, "computed biome lost interpolation");
        world.setBiome(x, y, z, original);
        System.out.println("[world-query] " + world.getName() + " possible=" + count + " hits=" + hits
                + " remote=" + remote + " blended=" + blended);
    }

    private void registry() {
        check(Registry.STRUCTURE.size() == 34 && Registry.STRUCTURE_TYPE.size() == 16, "structure registry");
        check(RegistryAccess.registryAccess().getRegistry(RegistryKey.STRUCTURE) == Registry.STRUCTURE,
                "structure registry access");
        check(Bukkit.getRegistry(StructureType.class) == Registry.STRUCTURE_TYPE, "type registry access");
        check(Structure.VILLAGE_PLAINS.getStructureType() == StructureType.JIGSAW, "village type");
        check(Structure.TRIAL_CHAMBERS.getStructureType() == StructureType.JIGSAW, "chamber type");
        check(Structure.JUNGLE_PYRAMID.getStructureType() == StructureType.JUNGLE_TEMPLE, "temple type");
        check(Registry.STRUCTURE.getTags().size() == 20, "structure tag count");
        check(Registry.STRUCTURE.getTagValues(RegistryKey.STRUCTURE.tagKey("minecraft:village")).size() == 5,
                "village members");
        for (Structure entry : Registry.STRUCTURE) {
            check(Registry.STRUCTURE.get(entry.getKey()) == entry && entry.key().equals(entry.getKey()),
                    "registered singleton " + entry);
            StructureType type = entry.getStructureType();
            check(Registry.STRUCTURE_TYPE.get(type.getKey()) == type, "structure type " + type);
        }
        check(org.bukkit.StructureType.getStructureTypes().size() == 18 &&
                org.bukkit.StructureType.getStructureTypes().get("fortress") == org.bukkit.StructureType.NETHER_FORTRESS,
                "legacy structure lookup");
    }

    private GeneratedStructure one(World world, int x, int z, Structure type) {
        var selected = world.getStructures(x, z, type);
        check(selected.size() == 1, world.getName() + " missing " + type + " in " + x + "," + z);
        var target = selected.iterator().next();
        check(target.getStructure() == type && world.getChunkAt(x, z).getStructures().contains(target)
                && world.getChunkAt(x, z).getStructures(type).contains(target), "chunk owner lookup");
        var bounds = target.getBoundingBox();
        var original = bounds.clone();
        bounds.shift(5, 2, 1);
        check(original.equals(target.getBoundingBox()), "shared structure box");
        var first = target.getPieces().iterator().next();
        var piece = first.getBoundingBox();
        piece.shift(1, 2, 3);
        check(!first.getBoundingBox().equals(piece), "shared piece box");
        invalid(() -> world.getStructures(x, z, null));
        return target;
    }

    private void locate(World w, boolean restart) {
        Structure type;
        StructureType category;
        org.bukkit.StructureType legacy;
        int cx, cz;
        switch (w.getEnvironment()) {
            case NORMAL -> {
                type = Structure.VILLAGE_SAVANNA; category = StructureType.JIGSAW;
                legacy = org.bukkit.StructureType.VILLAGE;
                cx = -32; cz = -35;
            }
            case NETHER -> {
                type = Structure.FORTRESS; category = StructureType.FORTRESS;
                legacy = org.bukkit.StructureType.NETHER_FORTRESS;
                cx = 0; cz = 0;
            }
            case THE_END -> {
                type = Structure.END_CITY; category = StructureType.END_CITY;
                legacy = org.bukkit.StructureType.END_CITY;
                cx = 6; cz = 6;
            }
            default -> throw new AssertionError(w);
        }
        Location at = new Location(w, 16 * cx, 0, 16 * cz);
        Location here = new Location(w, at.getX() + 1.25, 48.75, at.getZ() + 1.25);
        Location adjacent = new Location(w, at.getX() - 0.25, 80.25, at.getZ());
        int before = w.getLoadedChunks().length;
        if (cx != 0) check(!w.isChunkLoaded(cx, cz), "expected cold search");
        invalid(() -> w.locateNearestStructure(here, type, -1, false));
        check(w.locateNearestStructure(adjacent, type, 0, false) == null, "radius spill");
        var result = w.locateNearestStructure(adjacent, type, 1, false);
        check(result != null && result.getStructure() == type && at.equals(result.getLocation()),
                "expected " + type + " in next chunk, got " + result);
        check(at.equals(w.locateNearestStructure(here, type, 0, false).getLocation()), "origin chunk");
        check(w.locateNearestStructure(here, category, 4, false).getStructure() == type, "grouped locate");
        check(at.equals(w.locateNearestStructure(here, legacy, 1, false)), "legacy locate");
        check(w.locateNearestStructure(here, Structure.NETHER_FOSSIL, 1, false) == null, "unexpected hit");
        check(w.getLoadedChunks().length == before, "read-only search loaded terrain");
        var first = w.locateNearestStructure(here, type, 0, true);
        check(restart ? first == null : first != null && at.equals(first.getLocation()), "reference state");
        check(w.locateNearestStructure(here, type, 0, true) == null, "already referenced");
        check(w.locateNearestStructure(here, type, 0, false).getStructure() == type, "include explored");
        check(w.isChunkLoaded(cx, cz) || restart, "claim did not load its owner");
        if (type == Structure.VILLAGE_SAVANNA) {
            check(w.locateNearestStructure(here, type, 32, true) == null, "second start too far");
            var next = w.locateNearestStructure(here, type, 33, true);
            check(restart ? next == null : next != null && next.getLocation().getBlockX() == -65 * 16,
                    "next eligible start");
        }
    }

    private void structures(World w, boolean restart) {
        registry();
        locate(w, restart);
        var prior = new NamespacedKey("other", "prior");
        var key = new NamespacedKey("probe", "structure");
        GeneratedStructure start;
        GeneratedStructure adjacent;
        switch (w.getEnvironment()) {
            case NORMAL -> {
                int x = -32 * 16, z = -35 * 16;
                adjacent = one(w, -33, -35, Structure.VILLAGE_SAVANNA);
                start = one(w, -32, -35, Structure.VILLAGE_SAVANNA);
                check(w.getStructures(-32, -35, Structure.VILLAGE_PLAINS).isEmpty(), "filter mismatch");
                check(start.getPieces().size() == 2, "saved pieces");
                var box = start.getBoundingBox();
                check(box.getMinX() == x - 15 && box.getMaxY() == 82 && box.getMaxZ() == z + 23, "terrain padding");
                check(w.hasStructureAt(Position.block(x - 3, 65, z + 4), Structure.VILLAGE_SAVANNA)
                        && w.hasStructureAt(Position.block(x + 8, 70, z + 11), Structure.VILLAGE_SAVANNA),
                        "inclusive edges");
                check(!w.hasStructureAt(Position.block(x + 4, 65, z + 8), Structure.VILLAGE_SAVANNA), "piece gap");
                check(!w.hasStructureAt(Position.block(x - 3, 65, z + 4), Structure.VILLAGE_DESERT), "wrong type");
                check(start.getPersistentDataContainer().get(prior, PersistentDataType.INTEGER) == 73,
                        "imported structure values");
            }
            case NETHER -> {
                adjacent = one(w, 4, 0, Structure.FORTRESS);
                start = one(w, 0, 0, Structure.FORTRESS);
                check(start.getPieces().size() == 22, "bridge, nine piers, two ramps, two halls and eight supports");
                for (int side : new int[]{-1, 1}) {
                    int x = side * 48, z = 8 + 21 * side;
                    check(one(w, x >> 4, z >> 4, Structure.FORTRESS) == start, "hall start identity");
                    check(w.hasStructureAt(Position.block(x, 66, 8 + 8 * side), Structure.FORTRESS),
                            "bridge ramp");
                    check(w.hasStructureAt(Position.block(x + 5, 67, z), Structure.FORTRESS)
                            && w.hasStructureAt(Position.block(x - 6, 20, z - 5 * side), Structure.FORTRESS),
                            "wart beds and supports");
                    check(!w.hasStructureAt(Position.block(x, 48, z), Structure.FORTRESS)
                            && !w.hasStructureAt(Position.block(x + 5, 66, 8 + 8 * side), Structure.FORTRESS),
                            "gaps between fortress pieces");
                }
                check(start.getBoundingBox().getMinX() == -96 && start.getBoundingBox().getMaxX() == 96, "bridge span");
                check(w.hasStructureAt(Position.block(65, 64, 8), Structure.FORTRESS)
                        && w.hasStructureAt(Position.block(-96, 40, 9), Structure.FORTRESS), "bridge structure");
                check(!w.hasStructureAt(Position.block(65, 50, 8), Structure.FORTRESS), "gap between supports");
                check(!w.hasStructureAt(Position.block(96, 66, 8), Structure.FORTRESS), "above bridge");
                one(w, 5, 5, Structure.BASTION_REMNANT);
            }
            case THE_END -> {
                adjacent = one(w, 7, 6, Structure.END_CITY);
                start = one(w, 6, 6, Structure.END_CITY);
                check(start.getPieces().size() == 2, "tower and ship");
                check(w.hasStructureAt(Position.block(120, 63, 97), Structure.END_CITY), "ship");
                check(w.hasStructureAt(Position.block(104, 63, 104), Structure.END_CITY), "tower");
                check(!w.hasStructureAt(Position.block(111, 63, 104), Structure.END_CITY), "gap between pieces");
            }
            default -> throw new AssertionError(w);
        }
        var values = start.getPersistentDataContainer();
        check(start == adjacent && values == adjacent.getPersistentDataContainer(), "cross-chunk identity");
        if (restart) {
            check(w.getName().equals(values.get(key, PersistentDataType.STRING)), "reloaded " + w.getName());
            values.remove(key);
        } else {
            check(!values.has(key), "fresh metadata");
            adjacent.getPersistentDataContainer().set(key, PersistentDataType.STRING, w.getName());
            check(w.getName().equals(values.get(key, PersistentDataType.STRING)), "write through reference");
        }
        w.save();
    }

    @Override public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        // The command channel can legitimately return "pending" before an
        // expensive synchronous save finishes. Send the actual result to the
        // connected player after the checks, independently of command capture.
        var player = Objects.requireNonNull(Bukkit.getPlayerExact(sender.getName()));
        getServer().getScheduler().runTask(this, () -> runChecks(player, args));
        return true;
    }

    private void runChecks(CommandSender sender, String[] args) {
        try {
            check(Bukkit.isPrimaryThread(), "world queries must run on the tick thread");
            World world = Objects.requireNonNull(Bukkit.getWorld(args[1]), "world " + args[1]);
            switch (args[0]) {
                case "flat", "biomes" -> biomes(world, args[0].equals("flat"));
                case "starts", "removed" -> structures(world, args[0].equals("removed"));
                default -> throw new IllegalArgumentException(args[0]);
            }
            sender.sendMessage("WQ " + args[0] + " " + args[1] + " ok " + checks);
        } catch (Throwable problem) {
            problem.printStackTrace();
            sender.sendMessage("PROBE ERROR " + problem);
        }
    }
}
