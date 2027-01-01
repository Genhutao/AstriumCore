package probe;

import java.util.LinkedHashMap;
import java.util.Map;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.attribute.Attribute;
import org.bukkit.block.Block;
import org.bukkit.block.data.BlockData;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Cow;
import org.bukkit.entity.EnderCrystal;
import org.bukkit.entity.Entity;
import org.bukkit.entity.ExperienceOrb;
import org.bukkit.entity.Item;
import org.bukkit.entity.Player;
import org.bukkit.entity.Snowball;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityPlaceEvent;
import org.bukkit.event.entity.ProjectileLaunchEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

/** Deliberately sample all combinations several times in a single server tick. */
public final class EntityExposureProbe extends JavaPlugin implements Listener {
    private static final String NAME = "ExposureActor";
    private int shots, crystals;
    private String shot = "-", crystal = "-";

    @Override public void onEnable() {
        getServer().getPluginManager().registerEvents(this, this);
    }

    private static int flags(Entity e) {
        boolean water = e.isInWater(), rain = e.isInRain();
        if (e.isInWaterOrBubbleColumn() != water || e.isInWaterOrRain() != (water || rain)
                || e.isInWaterOrRainOrBubbleColumn() != (water || rain))
            throw new AssertionError("Inconsistent exposure aliases for " + e.getType());
        return (water ? 1 : 0) | (e.isUnderWater() ? 2 : 0) | (rain ? 4 : 0)
                | (e.isInBubbleColumn() ? 8 : 0) | (e.isInPowderedSnow() ? 16 : 0) | (e.isInLava() ? 32 : 0);
    }

    private static final class Cells implements AutoCloseable {
        private final Map<Block, BlockData> saved = new LinkedHashMap<>();
        private final Entity entity;
        private final Location feet;

        Cells(Entity e) {
            entity = e;
            feet = e.getLocation();
        }

        void write(int dx, int dy, BlockData data) {
            var world = feet.getWorld();
            int x = feet.getBlockX() + dx, y = feet.getBlockY() + dy, z = feet.getBlockZ();
            if (!world.isChunkLoaded(x >> 4, z >> 4)) throw new AssertionError("unloaded test position");
            Block block = world.getBlockAt(x, y, z);
            // Preserve state by coordinate, even on an implementation that allocates a new Block per read.
            for (Block key : saved.keySet()) {
                if (key.getX() == x && key.getY() == y && key.getZ() == z) {
                    block = key;
                    break;
                }
            }
            if (!saved.containsKey(block)) saved.put(block, block.getBlockData());
            block.setBlockData(data, false);
            if (block.getType() != data.getMaterial()) throw new AssertionError("rejected " + data + " at " + block);
        }

        void set(int x, int y, Material type) {
            write(x, y, Bukkit.createBlockData(type));
        }

        String callback() {
            int before = flags(entity);
            set(0, 0, Material.WATER);
            set(0, 1, Material.WATER);
            set(0, 2, Material.WATER);
            int wet = flags(entity);
            set(0, 0, Material.LAVA);
            set(0, 1, Material.LAVA);
            set(0, 2, Material.LAVA);
            int lava = flags(entity);
            return before + "/" + wet + "/" + lava;
        }

        String measure() {
            int x = feet.getBlockX(), y = feet.getBlockY(), z = feet.getBlockZ();
            var world = feet.getWorld();
            var result = new StringBuilder("type=" + entity.getType() + " dim=" + world.getEnvironment()
                    + " biome=" + world.getComputedBiome(x, y, z).getKey().getKey()
                    + " xyz=" + feet.getX() + "/" + feet.getY() + "/" + feet.getZ());
            set(0, 0, Material.AIR);
            set(0, 1, Material.AIR);
            set(0, 2, Material.AIR);
            result.append(" dry=").append(flags(entity));
            set(0, 3, Material.STONE);
            result.append(" roof=").append(flags(entity));
            set(0, 3, Material.AIR);
            set(0, 0, Material.WATER);
            result.append(" feet=").append(flags(entity));
            set(0, 1, Material.WATER);
            result.append(" pool=").append(flags(entity));
            set(0, 1, Material.AIR);
            write(0, 0, Bukkit.createBlockData("minecraft:water[level=7]"));
            result.append(" shallow=").append(flags(entity));
            write(0, 0, Bukkit.createBlockData("minecraft:oak_slab[type=bottom,waterlogged=true]"));
            result.append(" logged=").append(flags(entity));
            set(0, 0, Material.BUBBLE_COLUMN);
            result.append(" bubble=").append(flags(entity));
            set(0, 0, Material.POWDER_SNOW);
            result.append(" powder=").append(flags(entity));
            set(0, 0, Material.LAVA);
            result.append(" lava=").append(flags(entity));
            set(0, 0, Material.AIR);
            set(-1, 0, Material.BUBBLE_COLUMN);
            result.append(" adjacent=").append(flags(entity));
            set(-1, 0, Material.POWDER_SNOW);
            result.append(" edge=").append(flags(entity));
            set(-1, 0, Material.AIR);
            result.append(" restored=").append(flags(entity));
            return result.toString();
        }

        String scaled(Player actor) {
            var scale = actor.getAttribute(Attribute.SCALE);
            double original = scale.getBaseValue();
            try {
                scale.setBaseValue(.25);
                set(-1, 0, Material.WATER);
                int edge = flags(actor);
                set(-1, 0, Material.AIR);
                set(0, 0, Material.WATER);
                int head = flags(actor);
                set(0, 0, Material.AIR);
                scale.setBaseValue(12);
                int dry = flags(actor);
                long best = Long.MAX_VALUE;
                // A ~1,400-cell empty hitbox reveals per-cell JNI crossings.
                for (int round = 0; round < 4; ++round) {
                    long start = System.nanoTime();
                    for (int count = 0; count < 20; ++count) {
                        if (actor.isInWater()) throw new AssertionError("unexpected fluid in benchmark");
                    }
                    best = Math.min(best, (System.nanoTime() - start) / 20);
                }
                set(3, 21, Material.WATER);
                int water = flags(actor);
                set(3, 21, Material.LAVA);
                int lava = flags(actor);
                set(3, 21, Material.POWDER_SNOW);
                int powder = flags(actor);
                set(3, 21, Material.AIR);
                set(4, 21, Material.WATER);
                int outside = flags(actor);
                return "edge=" + edge + " head=" + head + " dry=" + dry + " water=" + water
                        + " lava=" + lava + " powder=" + powder + " outside=" + outside + " ns=" + best;
            } finally { scale.setBaseValue(original); }
        }

        @Override public void close() {
            for (var pair : saved.entrySet()) pair.getKey().setBlockData(pair.getValue(), false);
        }
    }

    @EventHandler public void launch(ProjectileLaunchEvent event) {
        if (!(event.getEntity() instanceof Snowball ball) || !(ball.getShooter() instanceof Player p)
                || !p.getName().equals(NAME)) return;
        ++shots;
        event.setCancelled(true);
        try (Cells cells = new Cells(ball)) { shot = cells.callback(); }
    }

    @EventHandler public void place(EntityPlaceEvent event) {
        if (!(event.getEntity() instanceof EnderCrystal target) || event.getPlayer() == null
                || !event.getPlayer().getName().equals(NAME)) return;
        ++crystals;
        event.setCancelled(true);
        try (Cells cells = new Cells(target)) { crystal = cells.callback(); }
    }

    @Override public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        try {
            if (!Bukkit.isPrimaryThread()) throw new AssertionError("not primary");
            var player = Bukkit.getPlayerExact(NAME);
            var world = player.getWorld();
            String mode = args[0], result;
            switch (mode) {
                case "weather" -> result = "flags=" + flags(player);
                case "scaled" -> {
                    try (Cells cells = new Cells(player)) { result = cells.scaled(player); }
                }
                case "arm", "events" -> {
                    if (mode.equals("arm")) {
                        player.getInventory().setItem(0, new ItemStack(Material.SNOWBALL, 2));
                        player.getInventory().setItem(1, new ItemStack(Material.END_CRYSTAL, 2));
                        player.updateInventory();
                    }
                    result = "shots=" + shots + " shot=" + shot + " crystals=" + crystals + " crystal=" + crystal;
                }
                case "item", "high" -> {
                    var at = player.getLocation();
                    at.setY(at.getBlockY() + (mode.equals("high") ? .75 : 0.));
                    Item item = world.dropItem(at, new ItemStack(Material.STONE));
                    try (Cells cells = new Cells(item)) { result = cells.measure(); }
                    finally { item.remove(); }
                    result += " removed=" + flags(item);
                }
                case "player", "cow", "orb" -> {
                    Entity entity = switch (mode) {
                        case "cow" -> world.getEntitiesByClass(Cow.class).stream()
                                .filter(e -> Math.abs(e.getY() - player.getY()) < 2).findFirst().orElseThrow();
                        case "orb" -> world.getEntitiesByClass(ExperienceOrb.class).stream()
                                .filter(e -> e.getExperience() == 11).findFirst().orElseThrow();
                        default -> player;
                    };
                    try (Cells cells = new Cells(entity)) { result = cells.measure(); }
                }
                default -> throw new IllegalArgumentException(mode);
            }
            sender.sendMessage("EXP " + result + " end");
        } catch (Throwable failure) {
            failure.printStackTrace();
            sender.sendMessage("EXP error=" + failure.getClass().getSimpleName() + " end");
        }
        return true;
    }
}
