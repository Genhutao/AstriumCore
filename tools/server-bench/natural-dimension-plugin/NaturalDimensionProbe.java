package probe;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.EnumSet;
import org.bukkit.Bukkit;
import org.bukkit.World.Environment;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.CreatureSpawnEvent;
import org.bukkit.event.entity.CreatureSpawnEvent.SpawnReason;
import org.bukkit.plugin.java.JavaPlugin;

/** A Paper-only observer. No mob is ever created or moved by the plugin. */
@SuppressWarnings({"deprecation", "removal"})
public final class NaturalDimensionProbe extends JavaPlugin implements Listener {
    private final EnumMap<Environment, LivingEntity> rejected = new EnumMap<>(Environment.class);
    private final EnumSet<EntityType> allowed = EnumSet.noneOf(EntityType.class);
    private final ArrayList<String> births = new ArrayList<>();
    private int root, nether, end, admitted, ghasts;
    private boolean hunt;
    private String fault = "-";

    @Override public void onEnable() { getServer().getPluginManager().registerEvents(this, this); }

    private void check(boolean ok, String detail) {
        if (!ok && fault.equals("-")) fault = detail;
    }

    @EventHandler public void candidate(CreatureSpawnEvent event) {
        var mob = event.getEntity();
        var world = mob.getWorld();
        var location = event.getLocation();
        check(Bukkit.isPrimaryThread(), "thread");
        check(event.getSpawnReason() == SpawnReason.NATURAL &&
                mob.getEntitySpawnReason() == SpawnReason.NATURAL, "origin");
        check(!mob.isValid() && !mob.isDead() && !mob.isInWorld() &&
                world.getEntity(mob.getUniqueId()) == null && !world.getLivingEntities().contains(mob) &&
                location.equals(mob.getLocation()), "publication");
        var environment = world.getEnvironment();
        switch (environment) {
            case NORMAL -> ++root;
            case NETHER -> {
                ++nether;
                if (mob.getType() == EntityType.GHAST) {
                    ++ghasts;
                    check(mob.getWidth() == 4. && mob.getHeight() == 4. && mob.getHealth() == 10., "ghast-shape");
                }
                // The old blaze admission check remains exclusive. Other
                // fortress rolls must be on actual Nether bricks and are vetoed.
                boolean fortress = switch (mob.getType()) {
                    case WITHER_SKELETON, SKELETON, MAGMA_CUBE ->
                        world.getBlockAt(location.getBlockX(), location.getBlockY()-1, location.getBlockZ())
                                .getType() == org.bukkit.Material.NETHER_BRICKS;
                    default -> false;
                };
                check(fortress || mob.getType() == EntityType.ZOMBIFIED_PIGLIN || mob.getType() == EntityType.BLAZE ||
                        mob.getType() == EntityType.GHAST || mob.getType() == EntityType.ENDERMAN,
                        "nether-" + mob.getType());
            }
            case THE_END -> {
                ++end;
                check(mob.getType() == EntityType.ENDERMAN, "end-" + mob.getType());
            }
            default -> check(false, "environment");
        }
        if ((environment == Environment.NORMAL) == hunt && allowed.remove(mob.getType())) {
            births.add(mob.getEntityId() + "/" + environment + "/" + mob.getType() + "/" +
                    location.getX() + "/" + location.getY() + "/" + location.getZ());
        } else {
            // Keep at most one vetoed handle per dimension, even in fast mode.
            rejected.putIfAbsent(environment, mob);
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void admitted(CreatureSpawnEvent event) { ++admitted; }

    @Override public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player player) || !player.isOp() || args.length != 1) return false;
        try {
            switch (args[0]) {
                case "pair" -> {
                    allowed.add(EntityType.ZOMBIFIED_PIGLIN);
                    allowed.add(EntityType.ENDERMAN);
                }
                case "hunt" -> {
                    hunt = true;
                    allowed.add(EntityType.ENDERMAN);
                }
                case "blaze" -> allowed.add(EntityType.BLAZE);
                case "ghast" -> allowed.add(EntityType.GHAST);
                case "warped" -> allowed.add(EntityType.ENDERMAN);
                case "state" -> {}
                default -> throw new IllegalArgumentException(args[0]);
            }
            for (var mob : rejected.values()) {
                check(mob.isDead() && !mob.isValid() && !mob.isInWorld() &&
                        mob.getWorld().getEntity(mob.getUniqueId()) == null, "veto");
            }
            var actors = new ArrayList<String>();
            for (var world : getServer().getWorlds()) {
                for (var mob : world.getLivingEntities()) {
                    if (mob instanceof Player) continue;
                    check(mob.isValid() && mob.isInWorld() && mob.getWorld() == world &&
                            world.getEntity(mob.getUniqueId()) == mob, "live");
                    actors.add(mob.getEntityId() + "/" + world.getEnvironment() + "/" +
                            mob.getType() + "/" + mob.getEntitySpawnReason());
                }
            }
            player.sendMessage("ND root=" + root + " nether=" + nether + " end=" + end + " ghasts=" + ghasts +
                    " rejected=" + rejected.size() + " admitted=" + admitted +
                    " births=" + String.join(",", births) + " actors=" + String.join(",", actors) +
                    " fault=" + fault + " done");
        } catch (Throwable error) {
            error.printStackTrace();
            player.sendMessage("ND exception=" + error.getClass().getSimpleName() + " done");
        }
        return true;
    }
}
