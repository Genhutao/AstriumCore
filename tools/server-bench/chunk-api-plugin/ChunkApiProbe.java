package probe;

import io.papermc.paper.math.Position;
import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.ChunkSnapshot;
import org.bukkit.HeightMap;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.NamespacedKey;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.block.Biome;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.util.BoundingBox;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;

/** Compiled with the Paper API only. Assertions run inside a real plugin. */
public final class ChunkApiProbe extends JavaPlugin {
    private ChunkSnapshot before, neighbor;
    private String originalData;
    private final AtomicInteger async = new AtomicInteger();
    private final AtomicInteger checks = new AtomicInteger();
    private volatile Throwable failure;
    private static final int MISSING_X = 613, MISSING_Z = -393;

    private void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
        checks.incrementAndGet();
    }

    private void fails(Class<? extends RuntimeException> type, Runnable job) {
        try {
            job.run();
        } catch (RuntimeException error) {
            check(type.isInstance(error), "unexpected " + error);
            return;
        }
        throw new AssertionError("expected " + type);
    }

    private void view(Player p, String id, int requested) {
        World world = p.getWorld();
        Set<Long> sent = p.getSentChunkKeys();
        Set<Chunk> chunks = p.getSentChunks();
        check(!sent.isEmpty() && sent.size() == chunks.size(), "inconsistent sent chunk keys");
        check(sent.equals(chunks.stream().map(Chunk::getChunkKey).collect(Collectors.toSet())), "sent chunk keys");
        check(p.getChunk().equals(p.getLocation().getChunk()) && chunks.contains(p.getChunk()), "player chunk");
        check(world.getViewDistance() == Bukkit.getViewDistance() && world.getSimulationDistance() == Bukkit.getSimulationDistance(),
                "server distances");
        check(p.getSendViewDistance() == p.getViewDistance() && p.getViewDistance() > 0
                && p.getSimulationDistance() == world.getSimulationDistance(), "effective distances");
        if (requested > 0) check(p.getClientViewDistance() == requested, "client view " + p.getClientViewDistance());
        for (Chunk c : chunks) {
            check(c.getWorld() == world && p.isChunkSent(c) && p.isChunkSent(c.getChunkKey()), "sent chunk membership " + c);
            check(world.getPlayersSeeingChunk(c).contains(p), "viewer list " + c);
        }
        for (World other : Bukkit.getWorlds()) {
            if (other == world) continue;
            Chunk foreign = other.getChunkAt(p.getChunk().getChunkKey(), false);
            check(!p.isChunkSent(foreign) && !world.getPlayersSeeingChunk(foreign).contains(p), "foreign viewer");
        }
        check(!p.isChunkSent(Chunk.getChunkKey(Integer.MIN_VALUE, Integer.MAX_VALUE)), "extreme coordinates");
        fails(UnsupportedOperationException.class, sent::clear);
        fails(UnsupportedOperationException.class, chunks::clear);
        System.out.println("[chunk-api] view " + id + " " + world.getName() + " " + p.getViewDistance() + " "
                + sent.stream().sorted().map(Object::toString).collect(Collectors.joining(",")));
    }

    private final Set<World> ticketWorlds = new HashSet<>();

    private void tickets(World world, boolean restart) {
        final int dim = switch (world.getEnvironment()) {
            case NORMAL -> 0;
            case NETHER -> 1;
            case THE_END -> 2;
            default -> throw new AssertionError(world);
        };
        Chunk remote = world.getChunkAt(-37, 43, false);
        if (restart || dim != 2) {
            check(remote.isLoaded() && remote.isForceLoaded(), "forced chunk was not restored at startup");
        } else {
            check(!remote.isForceLoaded(), "unexpected new-world ticket");
            remote.setForceLoaded(true);
        }
        check(world.getPluginChunkTickets().isEmpty(), "stale plugin tickets");
        Chunk local = world.getChunkAt(0, 0);
        check(!local.isForceLoaded(), "unrelated force-load");
        final var before = world.getForceLoadedChunks();
        check(before.contains(remote), "forced list");
        fails(UnsupportedOperationException.class, before::clear);
        local.setForceLoaded(true);
        check(!before.contains(local) && world.isChunkForceLoaded(0, 0), "detached force snapshot");
        local.setForceLoaded(false);
        if (restart) remote.setForceLoaded(false);

        fails(IllegalArgumentException.class, () -> remote.addPluginChunkTicket(null));
        check(remote.addPluginChunkTicket(this), "new plugin ticket");
        check(!remote.addPluginChunkTicket(this), "duplicate plugin ticket");
        check(world.addPluginChunkTicket(0, 0, this), "second plugin ticket");
        final var owners = remote.getPluginChunkTickets();
        final var chunks = world.getPluginChunkTickets();
        check(owners.size() == 1 && owners.contains(this) && chunks.get(this).size() == 2
                && chunks.get(this).contains(remote), "plugin tickets lookup");
        fails(UnsupportedOperationException.class, owners::clear);
        fails(UnsupportedOperationException.class, chunks::clear);
        fails(UnsupportedOperationException.class, chunks.get(this)::clear);
        check(remote.removePluginChunkTicket(this) && !remote.removePluginChunkTicket(this), "remove once");
        check(owners.contains(this) && chunks.get(this).size() == 2 && remote.getPluginChunkTickets().isEmpty(),
                "detached plugin snapshots");
        world.removePluginChunkTickets(this);
        check(local.getPluginChunkTickets().isEmpty() && world.getPluginChunkTickets().isEmpty(), "remove all");
        check(remote.isForceLoaded() == !restart, "force and plugin tickets independent");
        check(local.addPluginChunkTicket(this), "ticket until disconnect");
        ticketWorlds.add(world);
    }

    @Override public void onDisable() {
        for (World world : ticketWorlds) {
            check(!world.getPluginChunkTickets().containsKey(this), "plugin ticket retained");
            fails(IllegalStateException.class, () -> world.addPluginChunkTicket(0, 0, this));
        }
        System.out.println("[chunk-api] ticket cleanup=" + ticketWorlds.size());
    }

    private void data(World world, boolean restart) throws Exception {
        final int dim = switch (world.getEnvironment()) {
            case NORMAL -> 0;
            case NETHER -> 1;
            case THE_END -> 2;
            default -> throw new AssertionError(world);
        };
        final NamespacedKey prior = new NamespacedKey("interop", "prior");
        final NamespacedKey label = new NamespacedKey("probe", "label");
        final NamespacedKey list = new NamespacedKey("probe", "nested");
        final NamespacedKey values = new NamespacedKey("probe", "array");
        final long ticks = (1L << 36) + dim;
        final Chunk source = world.getChunkAt(-37, 43, false);
        check(source.load(false), "seeded chunk missing");
        final var pdc = source.getPersistentDataContainer();
        check(pdc.get(prior, PersistentDataType.INTEGER) == 71 + dim, "external chunk tag");
        check(source.getInhabitedTime() == (restart ? ticks : 8700 + dim), "external chunk time");
        final Chunk broken = world.getChunkAt(-70, 43, false);
        check(broken.load(false), "malformed fixture missing");
        fails(IllegalStateException.class, broken::getPersistentDataContainer);
        fails(IllegalStateException.class, broken::getInhabitedTime);
        fails(IllegalStateException.class, () -> broken.setInhabitedTime(6L));
        fails(IllegalArgumentException.class, () -> source.setInhabitedTime(-1L));
        final var origin = world.getChunkAt(0, 0).getPersistentDataContainer();
        final String name = world.getName();
        if (!restart) {
            check(!pdc.has(label) && !origin.has(label), "unexpected previous data");
            final var nested = pdc.getAdapterContext().newPersistentDataContainer();
            nested.set(label, PersistentDataType.STRING, name);
            final int[] ids = {-37, 43, dim};
            nested.set(values, PersistentDataType.INTEGER_ARRAY, ids);
            pdc.set(list, PersistentDataType.LIST.dataContainers(), java.util.List.of(nested));
            nested.remove(values);
            ids[0] = 0;
            pdc.set(label, PersistentDataType.STRING, name);
            origin.set(label, PersistentDataType.STRING, "origin " + name);
            source.setInhabitedTime(ticks);
            final byte[] saved = pdc.serializeToBytes();
            check(saved[0] == 10 && saved[1] == 0 && saved[2] == 0, "PDC named document");
            try {
                pdc.readFromBytes(Arrays.copyOf(saved, saved.length - 1));
                throw new AssertionError("bad PDC accepted");
            } catch (java.io.IOException expected) {
                check(Arrays.equals(saved, pdc.serializeToBytes()), "malformed input mutated container");
            }
            Thread invalid = new Thread(() -> {
                try {
                    pdc.remove(label);
                    failure = new AssertionError("async edit accepted");
                } catch (IllegalStateException expected) {
                    checks.incrementAndGet();
                } catch (Throwable error) { failure = error; }
            }, "off-thread-pdc");
            invalid.start();
            invalid.join(3000);
            check(!invalid.isAlive() && failure == null, "async edit " + failure);
        }
        final var peer = world.getChunkAt(source.getChunkKey()).getPersistentDataContainer();
        check(source.getInhabitedTime() == ticks, "inhabited time");
        check(name.equals(peer.get(label, PersistentDataType.STRING)), "PDC across handles");
        check(("origin " + name).equals(origin.get(label, PersistentDataType.STRING)), "PDC with block edits");
        final var child = peer.get(list, PersistentDataType.LIST.dataContainers()).getFirst();
        check(name.equals(child.get(label, PersistentDataType.STRING))
                && Arrays.equals(child.get(values, PersistentDataType.INTEGER_ARRAY), new int[]{-37,43,dim}),
                "nested data");
        final var stack = new org.bukkit.inventory.ItemStack(Material.DIAMOND);
        final var view = stack.getPersistentDataContainer();
        check(stack.editPersistentDataContainer(data -> peer.copyTo(data, false)), "item PDC edit");
        check(name.equals(view.get(label, PersistentDataType.STRING)), "item view");
        final var items = org.bukkit.inventory.ItemStack.deserializeItemsFromBytes(
                org.bukkit.inventory.ItemStack.serializeItemsAsBytes(new org.bukkit.inventory.ItemStack[]{stack, null}));
        check(items.length == 2 && items[1].isEmpty() && items[0].equals(stack), "item array roundtrip");
        if (restart) {
            origin.remove(label);
            peer.remove(list);
            peer.remove(label);
            source.setInhabitedTime(0);
            check(origin.isEmpty() && pdc.getSize() == 1 && pdc.has(prior), "removal propagation");
        }
    }

    private void handles(Player p) {
        final World w = p.getWorld();
        final long key = Chunk.getChunkKey(-1, -2);
        final Location loc = new Location(w, -0.125, 12.25, -16.01);
        check(key == (0xffffffffL | (-2L << 32)) && Chunk.getChunkKey(loc) == key, "negative key");
        check(Position.block(loc).blockX() == -1 && loc.toBlock().blockZ() == -17, "negative block");
        check(Position.block(loc).offset(BlockFace.EAST).blockX() == 0
                && loc.toCenter().z() == -16.5 && Position.fine(loc).x() == -0.125, "position arithmetic");
        final Chunk negative = w.getChunkAt(key, false);
        check(negative.getX() == -1 && negative.getZ() == -2 && negative.getChunkKey() == key, "negative handle");
        check(negative.getBlock(15, 12, 15).getZ() == -17, "negative origin");
        check(w.getIntersectingChunks(new BoundingBox(-1, 0, -17, 0, 4, 0)).size() == 6, "bounding edges");
        final Chunk origin = w.getChunkAt(0, 0);
        check(origin.isGenerated() && origin.isLoaded() && origin.isEntitiesLoaded()
                && origin.getLoadLevel() != Chunk.LoadLevel.UNLOADED, "resident status");
        check(w.isChunkGenerated(0L) && w.isChunkInUse(0, 0) && w.isChunkLoaded(origin), "world chunk state");
        check(w.isPositionLoaded(p.getLocation()) && w.isPositionLoaded(Position.block(5, 55, 4)), "position state");
        check(p.getLocation().isWorldLoaded() && p.getLocation().isChunkLoaded(), "location state");
        final Block b = origin.getBlock(2, 220, 2);
        check(w.getChunkAt(b).equals(origin) && origin.equals(b.getChunk())
                && b.getState().getChunk().equals(origin) && w.getChunkAt(b.getLocation()).equals(origin), "block chunk");
        check(w.getBlockAtKey(b.getBlockKey()).getBlockKey() == b.getBlockKey(), "block key");
        check(origin.getPlayersSeeingChunk().contains(p) && w.getPlayersSeeingChunk(0, 0).contains(p), "watchers");
        check(Arrays.stream(origin.getEntities()).anyMatch(e -> e.getUniqueId().equals(p.getUniqueId())), "player in entities");
        fails(IllegalArgumentException.class, () -> origin.getBlock(-1, 0, 0));
        fails(IllegalArgumentException.class, () -> origin.getBlock(0, w.getMaxHeight(), 0));
        fails(IllegalArgumentException.class, () -> origin.getBlock(0, w.getMinHeight() - 1, 0));
        fails(IllegalArgumentException.class, () -> origin.getBlock(0, 0, 16));
        final Set<Chunk> loaded = new HashSet<>(Arrays.asList(w.getLoadedChunks()));
        check(loaded.size() == w.getChunkCount() && loaded.contains(origin), "resident count");
        final int count = w.getChunkCount();
        Chunk absent = w.getChunkAt(MISSING_X, MISSING_Z, false);
        check(!absent.isLoaded() && !absent.isGenerated() && !absent.load(false), "no implicit generation");
        check(!w.isChunkGenerated(absent.getChunkKey()) && !w.isChunkLoaded(absent)
                && !p.isChunkSent(absent) && w.getChunkCount() == count, "no side effects");
    }

    private void capture(World w) {
        Chunk c = w.getChunkAt(0, 0);
        final var block = c.getBlock(2, 220, 2);
        final var data = block.getBlockData();
        originalData = data.getAsString();
        check(data.getMaterial() == Material.OAK_LOG && originalData.contains("axis=x"), "axis " + originalData);
        check(data.equals(data.clone()) && data.matches(data.clone()), "copied data");
        check(c.contains(data) && c.contains(Biome.DESERT), "chunk contains");
        long tiles = c.getTileEntities(b -> b.getY() == 220 && b.getX() == 4 && b.getZ() == 2, true)
                .stream().filter(s -> s.getType() == Material.CHEST && s.getChunk().equals(c)).count();
        check(tiles == 1, "chest tile count " + tiles);
        before = c.getChunkSnapshot(true, true, true, true);
        neighbor = w.getChunkAt(1, 0).getChunkSnapshot();
        check(before.getWorldName().equals(w.getName()) && before.getX() == 0 && before.getZ() == 0,
                "metadata");
        check(before.getCaptureFullTime() == w.getFullTime(), "time");
        check(before.contains(data) && before.getBlockData(2, 220, 2).equals(data), "captured state");
        check(before.getHighestBlockYAt(2, 2) == 220 && before.getHighestBlockYAt(15, 2) == 220, "height");
        check(w.getHighestBlockYAt(15, 2, HeightMap.MOTION_BLOCKING) == 220
                && w.getHighestBlockYAt(15, 2, HeightMap.WORLD_SURFACE) == 221, "height maps");
        check(before.getBiome(2, 64, 2) == Biome.DESERT && before.contains(Biome.DESERT), "biome");
        check(before.getRawBiomeTemperature(2, 64, 2) == w.getTemperature(2, 64, 2)
                && w.getBlockAt(2, 64, 2).getHumidity() == 0, "climate");
        check(!before.isSectionEmpty((220 - w.getMinHeight()) / 16), "populated section");
        int sky = w.getEnvironment() == World.Environment.NETHER ? 0 : 15;
        check(w.hasSkyLight() == (sky == 15) && w.isFixedTime() == (w.getEnvironment() != World.Environment.NORMAL),
                "dimension light and time");
        int liveSky = w.getBlockAt(2, 222, 2).getLightFromSky();
        int savedSky = before.getBlockSkyLight(2, 222, 2);
        check(liveSky == sky && savedSky == sky, "live/snapshot sky " + liveSky + "/" + savedSky);
        check(before.getBlockEmittedLight(15, 221, 2) == 14 && neighbor.getBlockEmittedLight(0, 221, 2) == 13,
                "cross border lighting " + before.getBlockEmittedLight(15, 221, 2) + "/" + neighbor.getBlockEmittedLight(0, 221, 2));
        check(w.getBlockAt(16, 221, 2).getLightFromBlocks() == 13, "neighbor live");
        ChunkSnapshot bare = c.getChunkSnapshot(false, false, false, false);
        fails(IllegalStateException.class, () -> bare.getBiome(0, 0, 0));
        fails(IllegalStateException.class, () -> bare.getBlockSkyLight(0, 0, 0));
        fails(IllegalStateException.class, () -> bare.getHighestBlockYAt(0, 0));
        fails(IllegalArgumentException.class, () -> bare.getBlockType(0, w.getMaxHeight(), 0));
        fails(IllegalArgumentException.class, () -> bare.getBlockData(16, 0, 0));
        ChunkSnapshot empty = w.getEmptyChunkSnapshot(0, 0, true, false);
        check(empty.isSectionEmpty(0) && empty.getBlockType(2, 220, 2).isAir()
                && empty.getBlockSkyLight(2, 220, 2) == sky && empty.getBiome(2, 64, 2) == Biome.DESERT, "empty snapshot");
        c.getBlock(3, 220, 2).setBlockData(before.getBlockData(2, 220, 2), false);
        var target = c.getBlock(5, 220, 2).getState();
        target.setBlockData(data);
        check(target.update(true, false), "state write");
        w.setBiome(2, 64, 2, Biome.SNOWY_TAIGA);
    }

    private void after(World w, boolean restart) throws Exception {
        for (int x : new int[]{3, 5}) check(w.getBlockAt(x, 220, 2).getBlockData().getAsString()
                .contains("axis=x"), "axis lost on write " + x);
        check(w.getBiome(2, 64, 2) == Biome.SNOWY_TAIGA, "biome write");
        check(w.getBlockAt(16, 221, 2).getLightFromBlocks() == 0, "stale light");
        check(w.getChunkAt(1, 0).getChunkSnapshot().getBlockEmittedLight(0, 221, 2) == 0, "stale snapshot");
        if (restart) return;
        Thread worker = new Thread(() -> {
            try {
                check(before.getBlockType(2, 220, 2) == Material.OAK_LOG
                        && before.getBlockData(2, 220, 2).getAsString().equals(originalData),
                        "retained snapshot data");
                check(before.getBiome(2, 64, 2) == Biome.DESERT
                        && before.getBlockEmittedLight(15, 221, 2) == 14
                        && neighbor.getBlockEmittedLight(0, 221, 2) == 13, "retained light and biome");
            } catch (Throwable e) { failure = e; }
        }, "detached-chunk-reader");
        worker.start();
        worker.join(3000);
        check(!worker.isAlive() && failure == null, "worker " + failure);
    }

    private void complete(boolean valid) {
        if (!valid || !Bukkit.isPrimaryThread()) failure = new AssertionError("invalid result or callback thread");
        async.incrementAndGet();
    }

    private void async(World w) throws Exception {
        async.set(0);
        Thread worker = new Thread(() -> {
            try {
                w.getChunkAtAsync(MISSING_X, MISSING_Z, false).thenAccept(c -> complete(c == null));
                var ignored = w.getChunkAtAsync(0, 0);
                ignored.cancel(false);
                w.getChunkAtAsyncUrgently(new Location(w, 1, 70, 1)).thenAccept(c ->
                        complete(c != null && c.getWorld() == w && c.isLoaded()));
                w.getChunkAtAsync(0, 0, true, c -> complete(c != null && c.getChunkKey() == 0));
                w.getChunkAtAsync(new Location(w, 3, 4, 5), (World.ChunkLoadCallback) c -> complete(c != null));
                w.getChunksAtAsync(0, 0, 1, 0, true, () -> complete(w.isChunkLoaded(1, 0)));
            } catch (Throwable e) { failure = e; }
        }, "async-chunk-requester");
        worker.start();
        worker.join(3000);
        check(!worker.isAlive() && failure == null, "submit " + failure);
    }

    @Override public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player p)) return false;
        try {
            if (failure != null) throw failure;
            World world = p.getWorld();
            switch (args[0]) {
                case "view" -> view(p, args[1], Integer.parseInt(args[2]));
                case "time", "timesave", "timemax" -> {
                    World target = Bukkit.getWorld(args[1]);
                    int x = Integer.parseInt(args[2]), z = Integer.parseInt(args[3]);
                    Chunk limit = target.getChunkAt(x - 1, z);
                    if (args[0].equals("timemax")) limit.setInhabitedTime(Long.MAX_VALUE - 1);
                    Chunk center = target.getChunkAt(x, z);
                    Chunk edge = target.getChunkAt(x + target.getSimulationDistance(), z);
                    Chunk far = target.getChunkAt(edge.getX() + 1, z);
                    if (args[0].equals("timesave")) target.save();
                    sender.sendMessage("CA_TIME " + Bukkit.getCurrentTick() + " " + center.getInhabitedTime()
                            + " " + edge.getInhabitedTime() + " " + far.getInhabitedTime()
                            + " " + limit.getInhabitedTime());
                    return true;
                }
                case "handles" -> handles(p);
                case "write", "read" -> {
                    boolean restart = args[0].equals("read");
                    tickets(world, restart);
                    data(world, restart);
                }
                case "save" -> world.save();
                case "saveconflict" -> fails(IllegalStateException.class, world::save);
                case "capture" -> capture(world);
                case "after", "restart" -> after(world, args[0].equals("restart"));
                case "async" -> async(world);
                case "results" -> check(async.get() == 5 && !world.isChunkLoaded(MISSING_X, MISSING_Z),
                        "completion count " + async.get());
                default -> throw new IllegalArgumentException(args[0]);
            }
            sender.sendMessage("CA " + args[0] + " " + world.getName() + " ok");
            System.out.println("[chunk-api] " + args[0] + " " + world.getName() + " checks=" + checks.get());
        } catch (Throwable problem) {
            problem.printStackTrace();
            sender.sendMessage("PROBE ERROR " + problem);
        }
        return true;
    }
}
