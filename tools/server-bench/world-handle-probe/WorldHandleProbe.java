package org.astrium.probe;

import java.util.HashSet;
import java.util.Locale;
import java.util.UUID;
import java.util.stream.Collectors;

import net.kyori.adventure.key.Key;
import org.bukkit.Color;
import org.bukkit.HeightMap;
import org.bukkit.Vibration;
import org.bukkit.inventory.ItemStack;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.Particle;
import org.bukkit.Registry;
import org.bukkit.Sound;
import org.bukkit.SoundCategory;
import org.bukkit.NamespacedKey;
import org.bukkit.Server;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.BlockState;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.plugin.java.JavaPlugin;

/** Deliberately uses the public Bukkit/Paper API only. */
public final class WorldHandleProbe extends JavaPlugin implements Listener {
    private static final String[] NAMES = {"world", "world_nether", "world_the_end"};
    private static final String[] KEYS = {"overworld", "the_nether", "the_end"};
    private static final int X = 8, Y = 228, Z = 9;
    private int veto = -1;
    private int events;
    private String last = "none";
    private BlockState retained;
    private String transport;
    private String transportRecord = "none";
    private static final long SEED = 0x1234567809abcdefL;

    @Override public void onEnable() {
        getServer().getPluginManager().registerEvents(this, this);
    }

    private static void require(boolean ok, String detail) {
        if (!ok) throw new IllegalStateException(detail);
    }

    private World world(int dimension) {
        World world = getServer().getWorld(NAMES[dimension]);
        require(world != null, "missing world " + dimension);
        return world;
    }

    private String handles() {
        Server server = getServer();
        require(server.getWorlds().size() == 3, "world count " + server.getWorlds().size());
        var ids = new HashSet<UUID>();
        for (int i = 0; i < NAMES.length; ++i) {
            World w = world(i);
            require(server.getWorlds().contains(w), "absent world " + i);
            require(w.getName().equals(NAMES[i]), "name " + i);
            require(server.getWorld(NAMES[i].toUpperCase(Locale.ROOT)) == w, "name lookup " + i);
            require(ids.add(w.getUID()) && server.getWorld(w.getUID()) == w, "uuid " + i);
            require(server.getWorld(w.getKey()) == w, "bukkit key " + i);
            require(server.getWorld(w.key()) == w, "adventure key " + i);
            require(server.getWorld(NamespacedKey.minecraft(KEYS[i])) == w, "dimension key " + i);
            require(server.getWorld(Key.key("minecraft", KEYS[i])) == w, "dimension adventure key " + i);
        }
        require(server.getWorld("world_missing") == null, "unknown name");
        require(server.getWorld(new UUID(4, 77)) == null, "unknown uuid");
        require(server.getWorld(new NamespacedKey("test", "the_end")) == null, "unknown namespace");
        return "handles=3 names=ok ids=ok keys=ok";
    }

    private String players() {
        var seen = new HashSet<UUID>();
        var result = new StringBuilder();
        for (int i = 0; i < NAMES.length; ++i) {
            World world = world(i);
            for (Player p : world.getPlayers()) {
                require(seen.add(p.getUniqueId()), "duplicate player " + p.getName());
                require(p.getWorld() == world && p.getLocation().getWorld() == world, "player " + p.getName());
            }
            String names = world.getPlayers().stream().map(Player::getName).sorted().collect(Collectors.joining(","));
            result.append(i).append('=').append(names.isEmpty() ? "-" : names).append(' ');
        }
        require(seen.size() == getServer().getOnlinePlayers().size(), "missing players");
        return "players " + result.toString().trim();
    }

    private Player player(String name) {
        Player result = getServer().getPlayer(name);
        require(result != null && result.isOnline(), "missing player " + name);
        return result;
    }

    private static String mounts(Player player) {
        var vehicle = player.getVehicle();
        require(player.isInsideVehicle() == (vehicle != null), "inconsistent vehicle flags");
        if (vehicle != null) {
            require(vehicle.getPassengers().contains(player), "missing rider");
            require(vehicle.getWorld() == player.getWorld(), "carrier in another world");
        }
        var riders = player.getPassengers();
        require(player.isEmpty() == riders.isEmpty(), "inconsistent empty flag");
        for (var rider : riders) {
            require(rider.getVehicle() == player && rider.getWorld() == player.getWorld(), "missing carrier");
        }
        String names = riders.stream().map(e -> e.getName()).collect(Collectors.joining(","));
        return player.getName() + " vehicle=" + (vehicle == null ? "-" : vehicle.getName())
                + " riders=" + (names.isEmpty() ? "-" : names);
    }

    @SuppressWarnings("deprecation")
    private String graph() {
        Player a = player("ProbeA"), b = player("ProbeB"), c = player("ProbeC");
        require(!a.addPassenger(a), "mounted self");
        require(b.addPassenger(a) && !b.addPassenger(a), "duplicate passenger");
        require(c.addPassenger(b), "chain failed");
        require(!a.addPassenger(b) && b.getVehicle() == c && a.getVehicle() == b, "two-node cycle");
        require(!a.addPassenger(c) && c.getVehicle() == null, "three-node cycle");
        var old = b.getPassengers();
        require(c.addPassenger(a) && b.isEmpty() && a.getVehicle() == c, "transfer");
        require(old.size() == 1 && old.get(0) == a, "mutated passenger snapshot");
        require(c.getPassengers().size() == 2 && c.getPassenger() == b, "passenger order");
        require(!b.removePassenger(a) && a.getVehicle() == c, "removed rider from wrong carrier");
        require(c.setPassenger(a) && b.getVehicle() == null && c.getPassenger() == a, "replace");
        require(c.eject() && !c.eject() && !a.isInsideVehicle(), "eject");
        require(c.addPassenger(a) && c.removePassenger(a) && !a.isInsideVehicle(), "remove");
        require(c.addPassenger(b) && b.leaveVehicle() && !b.leaveVehicle() && c.isEmpty(), "leave");
        return "graph=ok";
    }

    private static Material inspect(World world, Block block) {
        final Material material = block.getType();
        final BlockState snapshot = block.getState();
        require(block.getWorld() == world && block.getLocation().getWorld() == world, "block world");
        require(snapshot.getWorld() == world && snapshot.getBlock().getWorld() == world, "state world");
        require(snapshot.getType() == material && snapshot.getBlockData().getMaterial() == material, "snapshot");
        require(block.getBlockData().getMaterial() == material, "block data");
        require(world.getBlockAt(block.getLocation()).getType() == material, "location block");
        require(world.getType(X, Y, Z) == material && world.getBlockData(X, Y, Z).getMaterial() == material,
                "world type/data");
        Block adjacent = block.getRelative(BlockFace.WEST);
        require(adjacent.getWorld() == world && adjacent.getRelative(1, 0, 0).getType() == material, "relative");
        require(adjacent.getRelative(BlockFace.EAST, 1).getType() == material, "face distance");
        return material;
    }

    @EventHandler public void placement(BlockPlaceEvent event) {
        Block block = event.getBlockPlaced();
        if (block.getX() != X || block.getY() != Y || block.getZ() != Z) return;
        ++events;
        try {
            World w = block.getWorld();
            require(getServer().getWorld(w.getUID()) == w, "event UUID lookup");
            require(getServer().getWorld(w.getName()) == w, "event name lookup");
            require(getServer().getWorld(w.getKey()) == w, "event key lookup");
            Material old = inspect(w, block);
            boolean cancel = veto >= 0 && w == world(veto);
            if (cancel) event.setCancelled(true);
            last = "world=" + w.getName() + " before=" + old + " veto=" + cancel;
        } catch (RuntimeException | LinkageError error) {
            last = "error=" + error;
            event.setCancelled(true);
        }
    }

    @EventHandler public void onTeleport(PlayerTeleportEvent event) {
        if (transport == null || !"ProbeA".equals(event.getPlayer().getName())) return;
        Location from = event.getFrom(), to = event.getTo();
        transportRecord = event.getCause().name() + " " + from.getWorld().getName() + "->" + to.getWorld().getName()
                + " before=" + from.getYaw() + "/" + from.getPitch() + " to=" + to.getYaw() + "/" + to.getPitch();
        String operation = transport;
        transport = null;
        if ("cancel".equals(operation)) event.setCancelled(true);
        if ("redirect".equals(operation)) event.setTo(new Location(world(0), 18.5, 221, 20.5, 32f, 14f));
    }

    private static void invalid(Runnable test) {
        try {
            test.run();
        } catch (IllegalArgumentException expected) {
            return;
        }
        throw new IllegalStateException("accepted invalid effect");
    }

    private void particleOptions(World w, Location pos, Player receiver) {
        var state = w.getBlockAt(16, 230, 16).getBlockData();
        require(state.getMaterial() == Material.STONE, "particle block state");
        var options = new java.util.LinkedHashMap<Particle, Object>();
        for (var type : new Particle[]{Particle.BLOCK, Particle.BLOCK_MARKER, Particle.FALLING_DUST,
                Particle.DUST_PILLAR, Particle.BLOCK_CRUMBLE}) options.put(type, state);
        options.put(Particle.DUST, new Particle.DustOptions(Color.fromRGB(0x102030), 1.25f));
        options.put(Particle.DUST_COLOR_TRANSITION, new Particle.DustTransition(
                Color.fromRGB(0x112233), Color.fromRGB(0x9911cc), 0.5f));
        Color argb = Color.fromARGB(0x7f102030);
        for (var type : new Particle[]{Particle.ENTITY_EFFECT, Particle.TINTED_LEAVES, Particle.FLASH}) {
            options.put(type, argb);
        }
        options.put(Particle.EFFECT, new Particle.Spell(argb, 0.75f));
        options.put(Particle.INSTANT_EFFECT, new Particle.Spell(argb, 0.75f));
        options.put(Particle.DRAGON_BREATH, 1.25f);
        options.put(Particle.SCULK_CHARGE, -1.5f);
        options.put(Particle.SHRIEK, 130);
        options.put(Particle.TRAIL, new Particle.Trail(
                new Location(w, -7.25, 212.5, 19.75), Color.fromRGB(0x102030), 140));
        options.put(Particle.VIBRATION, new Vibration(
                new Vibration.Destination.BlockDestination(new Location(w, -7, 212, 19)), 135));
        options.put(Particle.ITEM, new ItemStack(Material.APPLE, 2));
        for (var entry : options.entrySet()) {
            receiver.spawnParticle(entry.getKey(), pos, 41, 0, 0, 0, 0, entry.getValue(), true);
        }
        receiver.spawnParticle(Particle.VIBRATION, pos, 42, 0, 0, 0, 0,
                new Vibration(new Vibration.Destination.EntityDestination(receiver), 17), true);
        require(options.size() == 18 && Registry.PARTICLE_TYPE.size() == 115, "particle registry");
        var original = Particle.DUST.builder().location(pos).receivers(receiver).color(16, 32, 48).extra(0);
        var clone = original.clone().count(43).color(Color.fromRGB(0x102030), 1.25f).spawn();
        require(original.count() == 1 && clone.count() == 43 && clone.force() && clone.hasReceivers(),
                "builder independence");
        var local = Particle.DUST_COLOR_TRANSITION.builder().location(pos)
                .colorTransition(Color.fromRGB(0x112233), Color.fromRGB(0x9911cc), 0.5f)
                .receivers(2, true).count(44).extra(0).force(false);
        require(local.receivers().size() == 2, "builder local viewers");
        local.spawn();
    }

    private static void previews(World world, Player receiver, boolean otherDimension) {
        Location at = new Location(world, 20.75, 233.25, 18.5);
        Block original = world.getBlockAt(20, 233, 18);
        BlockState stone = original.getState();
        Material before = original.getType();
        stone.setType(Material.STONE);
        BlockState air = original.getState();
        air.setType(Material.AIR);
        receiver.sendBlockChange(at, stone.getBlockData());
        receiver.sendBlockDamage(at, 0.5f, 1234);
        receiver.sendSignChange(at, new String[]{"Alpha", "Beta", null, "last"});
        if (otherDimension) return;
        receiver.sendBlockDamage(at, 1f, receiver);
        receiver.sendBlockDamage(at, 0f);
        receiver.sendBlockChange(at, Material.STONE, (byte) 0);
        receiver.sendBlockChange(new Location(world, 8192, 233, 8192), stone.getBlockData());
        // All validation is complete before the first section is sent.
        var map = new java.util.LinkedHashMap<io.papermc.paper.math.Position, org.bukkit.block.data.BlockData>();
        map.put(at, stone.getBlockData());
        map.put(io.papermc.paper.math.Position.block(15, 233, 19), null);
        invalid(() -> receiver.sendMultiBlockChange(map));
        map.put(io.papermc.paper.math.Position.block(15, 233, 19), stone.getBlockData());
        map.put(io.papermc.paper.math.Position.block(21, 233, 18), stone.getBlockData());
        map.put(io.papermc.paper.math.Position.block(20, 233, 18), air.getBlockData());
        map.put(io.papermc.paper.math.Position.block(18, -2, 19), stone.getBlockData());
        receiver.sendMultiBlockChange(map, true);
        receiver.sendBlockChanges(java.util.List.of(air, stone));
        receiver.sendMultiBlockChange(java.util.Map.of());
        invalid(() -> receiver.sendBlockDamage(at, Float.NaN));
        invalid(() -> receiver.sendBlockDamage(at, 1.001f));
        invalid(() -> receiver.sendBlockChange(at, Material.APPLE, (byte) 0));
        invalid(() -> receiver.sendBlockChange(at, Material.STONE, (byte) 1));
        invalid(() -> receiver.sendBlockChange(new Location(world, Double.NaN, 233, 18), stone.getBlockData()));
        invalid(() -> receiver.sendSignChange(at, new String[]{"one", "two"}));
        var empty = net.kyori.adventure.text.Component.empty();
        var red = net.kyori.adventure.text.Component.text("Red", net.kyori.adventure.text.format.NamedTextColor.RED);
        receiver.sendSignChange(at, java.util.List.of(red, empty, empty, empty), org.bukkit.DyeColor.LIGHT_BLUE, true);
        require(original.getType() == before && original.getState().getType() == before, "preview mutated world");
    }

    private static void levelEffects(World world, Player receiver) {
        Location at = new Location(world, 20.5, 221, 20.5);
        require(org.bukkit.Effect.getById(1011) == org.bukkit.Effect.SOUND_STOP_JUKEBOX_SONG, "retired alias");
        invalid(() -> receiver.playEffect(at, org.bukkit.Effect.IRON_DOOR_CLOSE, 0));
        invalid(() -> receiver.playEffect(at, org.bukkit.Effect.SMOKE, Material.STONE));
        invalid(() -> receiver.playEffect(at, org.bukkit.Effect.STEP_SOUND, Material.APPLE));
        invalid(() -> receiver.playEffect(at, org.bukkit.Effect.RECORD_PLAY, Material.STONE));
        invalid(() -> receiver.playEffect(at, org.bukkit.Effect.SHOOT_WHITE_SMOKE, BlockFace.SELF));
        invalid(() -> world.playEffect(at, org.bukkit.Effect.SMOKE, 5, -1));
        world.playEffect(at, org.bukkit.Effect.SMOKE, BlockFace.EAST);
        world.playEffect(at, org.bukkit.Effect.BONE_MEAL_USE, 42, 1);
        receiver.playEffect(at, org.bukkit.Effect.STEP_SOUND, Material.STONE);
        receiver.playEffect(at, org.bukkit.Effect.POTION_BREAK, Color.fromRGB(1, 2, 3));
        receiver.playEffect(at, org.bukkit.Effect.ELECTRIC_SPARK, org.bukkit.Axis.Z);
        receiver.playEffect(at, org.bukkit.Effect.VAULT_ACTIVATE, Boolean.TRUE);
        receiver.playEffect(at, org.bukkit.Effect.RECORD_PLAY, Material.MUSIC_DISC_13);
        receiver.playEffect(at, org.bukkit.Effect.SOUND_STOP_JUKEBOX_SONG, 0);
    }

    private String effects(String[] args) {
        World w = world(Integer.parseInt(args[1]));
        Location pos = new Location(w, 19.5, 221.5, 20.5);
        final Player receiver = player(args[3]);
        switch (args[2]) {
            case "particles" -> particleOptions(w, pos, receiver);
            case "previews" -> previews(w, receiver, false);
            case "preview_cross" -> previews(w, receiver, true);
            case "level" -> levelEffects(w, receiver);
            case "registry" -> {
                require(Registry.SOUND_EVENT == Registry.SOUNDS && Registry.SOUNDS.size() == 1838, "registry");
                require(getServer().getRegistry(Sound.class) == Registry.SOUND_EVENT, "server registry");
                require(Sound.BLOCK_CHEST_OPEN == Registry.SOUND_EVENT.get(NamespacedKey.minecraft("block.chest.open")),
                        "sound constant");
                require(Sound.valueOf("BLOCK_CHEST_OPEN") == Sound.BLOCK_CHEST_OPEN, "valueOf");
                require(Sound.BLOCK_CHEST_OPEN.key().asString().equals("minecraft:block.chest.open"), "sound key");
                invalid(() -> w.spawnParticle(Particle.FLAME, pos, 5, 7));
                invalid(() -> w.spawnParticle(Particle.DUST, pos, 4, org.bukkit.Color.RED));
                invalid(() -> w.spawnParticle(Particle.FLAME, Double.NaN, 0, 0, 1));
                invalid(() -> receiver.playSound(pos, "block.chest.open", Float.NaN, 1f));
            }
            case "world" -> {
                w.playSound(pos, Sound.BLOCK_CHEST_OPEN, SoundCategory.BLOCKS, 0.75f, 1.25f, SEED);
                w.spawnParticle(Particle.FLAME, pos, 13, 0.25, 0.5, 0.75, 0.125, null, false);
            }
            case "private" -> {
                receiver.playSound(pos, "block.chest.close", SoundCategory.HOSTILE, 0.5f, 0.75f, SEED + 1);
                receiver.spawnParticle(Particle.SMOKE, pos, 7, 0.5, 0, 0, 0.25, null, true);
                receiver.stopSound(Sound.BLOCK_CHEST_CLOSE, SoundCategory.HOSTILE);
            }
            case "list" -> w.spawnParticle(Particle.FLAME, java.util.List.of(receiver), null,
                    19.5, 221.5, 20.5, 19, 0, 0, 0, 0.5, null, true);
            case "batches" -> {
                Player other = player("ProbeA");
                var batches = Particle.FLAME.builder().location(pos);
                batches.receivers(receiver, receiver).count(21).spawn();
                batches.receivers(java.util.Collections.nCopies(257, receiver)).count(22).spawn();
                batches.receivers(java.util.List.of()).count(23).spawn();
                batches.receivers(receiver, other, receiver).count(24).spawn();
                // A distinct final marker prevents a false pass while duplicate frames are in flight.
                batches.allPlayers().count(25).spawn();
            }
            case "note_world" -> w.playNote(pos, org.bukkit.Instrument.PIANO, new org.bukkit.Note(0));
            case "note_private" -> receiver.playNote(pos, (byte) 0, (byte) 24);
            case "note_head" -> receiver.playNote(pos, org.bukkit.Instrument.DRAGON, new org.bukkit.Note(24));
            case "note_invalid" -> {
                invalid(() -> receiver.playNote(pos, (byte) -1, (byte) 0));
                invalid(() -> receiver.playNote(pos, (byte) 0, (byte) 25));
                invalid(() -> w.playNote(null, org.bukkit.Instrument.PIANO, new org.bukkit.Note(1)));
                receiver.playNote(pos, org.bukkit.Instrument.CUSTOM_HEAD, new org.bukkit.Note(1));
                w.playNote(pos, org.bukkit.Instrument.CUSTOM_HEAD, new org.bukkit.Note(1));
            }
            case "entity" -> w.playSound(receiver, Sound.BLOCK_CHEST_OPEN, SoundCategory.PLAYERS,
                    1f, 0.875f, SEED + 2);
            case "custom" -> receiver.playSound(pos, "probe:effects.bell", SoundCategory.PLAYERS,
                    1f, 1.125f, SEED + 3);
            case "adventure" -> {
                var sound = net.kyori.adventure.sound.Sound.sound(Key.key("minecraft:block.chest.close"),
                        net.kyori.adventure.sound.Sound.Source.BLOCK, 0.5f, 1.5f);
                w.playSound(sound, 19.5, 221.5, 20.5);
                w.stopSound(sound.asStop());
            }
            default -> throw new IllegalArgumentException("bad effect operation");
        }
        return "effects=" + args[2];
    }

    private String enchantments() {
        int curses = 0, treasure = 0, trades = 0, discoverable = 0;
        int levels = 0, minCost = 0, maxCost = 0;
        for (Enchantment enchantment : Enchantment.values()) {
            if (enchantment.isCursed()) ++curses;
            if (enchantment.isTreasure()) ++treasure;
            if (enchantment.isTradeable()) ++trades;
            if (enchantment.isDiscoverable()) ++discoverable;
            for (int level = enchantment.getStartLevel(); level <= enchantment.getMaxLevel(); ++level) {
                ++levels;
                minCost += level * enchantment.getMinModifiedCost(level);
                maxCost += level * enchantment.getMaxModifiedCost(level);
            }
        }
        require(levels == 128 && minCost == 7400 && maxCost == 15132, "level cost totals");
        require(Enchantment.QUICK_CHARGE.getMinModifiedCost(3) == 52
                && Enchantment.QUICK_CHARGE.getMaxModifiedCost(3) == 50, "quick charge III");
        require(Enchantment.SHARPNESS.getMinModifiedCost(3) == 23
                && Enchantment.SHARPNESS.getMaxModifiedCost(3) == 43, "sharpness cost");
        require(Enchantment.MENDING.isTradeable() && Enchantment.MENDING.isDiscoverable()
                && !Enchantment.SOUL_SPEED.isTradeable() && !Enchantment.SOUL_SPEED.isDiscoverable(), "tag flags");
        require(!Enchantment.CHANNELING.conflictsWith(Enchantment.LOYALTY)
                && !Enchantment.LOYALTY.conflictsWith(Enchantment.CHANNELING)
                && Enchantment.RIPTIDE.conflictsWith(Enchantment.CHANNELING)
                && Enchantment.CHANNELING.conflictsWith(Enchantment.RIPTIDE)
                && Enchantment.RIPTIDE.conflictsWith(Enchantment.LOYALTY)
                && Enchantment.LOYALTY.conflictsWith(Enchantment.RIPTIDE), "trident exclusions");
        require(Enchantment.FORTUNE.conflictsWith(Enchantment.SILK_TOUCH)
                && Enchantment.FORTUNE.canEnchantItem(new org.bukkit.inventory.ItemStack(Material.DIAMOND_PICKAXE))
                && !Enchantment.FORTUNE.canEnchantItem(new org.bukkit.inventory.ItemStack(Material.STONE)), "equipment");
        return "enchants=" + Enchantment.values().length + " curses=" + curses + " trades=" + trades
                + " discoverable=" + discoverable + " treasure=" + treasure
                + " sharpness=" + Enchantment.SHARPNESS.isTreasure() + " mending=" + Enchantment.MENDING.isTreasure();
    }

    private String inspect(String[] args) {
        if ("enchants".equals(args[0])) return enchantments();
        if ("effects".equals(args[0])) return effects(args);
        if ("tpwatch".equals(args[0])) {
            if (args.length == 1) return "tp=" + transportRecord;
            transport = args[1];
            transportRecord = "none";
            return "armed=" + transport;
        }
        if ("handles".equals(args[0])) return handles();
        if ("players".equals(args[0])) return players();
        if ("graph".equals(args[0])) return graph();
        if ("mounts".equals(args[0])) return mounts(player(args[1]));
        if ("mount".equals(args[0])) {
            Player rider = player(args[1]), carrier = player(args[2]);
            return "mount=" + carrier.addPassenger(rider) + " " + mounts(rider);
        }
        if ("events".equals(args[0])) return "events=" + events + " " + last;
        int dim = Integer.parseInt(args[1]);
        if ("veto".equals(args[0])) {
            veto = dim;
            events = 0;
            last = "none";
            return "veto=" + veto;
        }
        World w = world(dim);
        Block marker = w.getBlockAt(X, Y, Z);
        return switch (args[0]) {
            case "meta" -> "world=" + w.getName() + " env=" + w.getEnvironment()
                    + " height=" + w.getMinHeight() + "/" + w.getMaxHeight() + "/" + w.getLogicalHeight()
                    + " sea=" + w.getSeaLevel() + " loaded=" + w.isChunkLoaded(X >> 4, Z >> 4)
                    + " distant=" + w.isChunkLoaded(19875, -19875);
            case "read" -> "type=" + inspect(w, marker);
            case "height" -> "top=" + w.getHighestBlockYAt(X, Z) + "/"
                    + w.getHighestBlockYAt(marker.getLocation(), HeightMap.WORLD_SURFACE);
            case "biome" -> {
                var biome = w.getBiome(X, Y, Z);
                require(biome.getKey().equals(w.getBiome(marker.getLocation()).getKey()), "biome via location");
                require(biome.getKey().equals(marker.getBiome().getKey()), "block biome");
                yield "biome=" + biome.getKey();
            }
            case "light" -> {
                Block source = w.getBlockAt(10, 230, 9);
                yield "light=" + source.getLightFromBlocks() + "/" + source.getRelative(1, 0, 0).getLightFromBlocks()
                        + " sky=" + source.getLightFromSky();
            }
            case "set" -> {
                marker.setType(Material.valueOf(args[2]), false);
                yield "set=" + inspect(w, marker);
            }
            case "save" -> {
                retained = marker.getState();
                yield "snapshot=" + retained.getType();
            }
            case "commit" -> {
                require(retained != null && retained.getWorld() == w, "saved snapshot");
                retained.setType(Material.valueOf(args[2]));
                boolean done = retained.update(false, false);
                yield "commit=" + done + " type=" + inspect(w, marker);
            }
            default -> throw new IllegalArgumentException("unsupported request");
        };
    }

    @Override public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player player) || !player.isOp()) return false;
        try {
            sender.sendMessage("WORLD " + inspect(args));
        } catch (RuntimeException | LinkageError error) {
            sender.sendMessage("WORLD ERROR " + error);
        }
        return true;
    }
}
