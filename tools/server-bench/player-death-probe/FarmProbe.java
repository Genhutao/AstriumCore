package probe;

import java.util.ArrayList;
import java.util.List;
import org.bukkit.Bukkit;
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
import org.bukkit.event.entity.EntitySpawnEvent;
import org.bukkit.plugin.java.JavaPlugin;

@SuppressWarnings({"deprecation","removal"})
public final class FarmProbe extends JavaPlugin implements Listener {
    private final List<LivingEntity> rejected = new ArrayList<>();
    private String mode = "none", fault = "-";
    private int commands, allowed, seen, automatic, nesting;
    private Player admin;
    private LivingEntity natural, accepted;

    @Override public void onEnable() { getServer().getPluginManager().registerEvents(this,this); }

    private void check(boolean ok, String key) {
        if (!ok && fault.equals("-")) fault = key;
        if (!Bukkit.isPrimaryThread()) fault = "thread";
    }

    @EventHandler public void opening(CreatureSpawnEvent event) {
        var cause = event.getSpawnReason();
        var mob = event.getEntity();
        check(!mob.isValid() && !mob.isDead() && !mob.isInWorld() && mob.getEntitySpawnReason() == cause &&
                mob.getWorld().getEntity(mob.getUniqueId()) == null &&
                !mob.getWorld().getLivingEntities().contains(mob) &&
                event.getLocation().equals(mob.getLocation()) && event.getHandlers() == EntitySpawnEvent.getHandlerList(),
                "candidate");
        if (cause == SpawnReason.NATURAL) {
            ++automatic;
            if (mode.equals("natural") && automatic > 2 && natural == null) natural = mob;
            else event.setCancelled(true);
        } else if (cause == SpawnReason.COMMAND) {
            ++commands;
            if (mode.equals("deny")) event.setCancelled(true);
            if (mode.equals("nested") && nesting == 0) {
                ++nesting;
                try {
                    check(mob.getType() == EntityType.COW && admin != null, "parent");
                    check(Bukkit.dispatchCommand(admin, "summon pig 1.5 -59 2.5"), "dispatch");
                    check(accepted != null && accepted.isValid() && accepted.getType() == EntityType.PIG &&
                            accepted.getWorld().getEntity(accepted.getUniqueId()) == accepted && !mob.isValid(), "nested");
                } finally {
                    --nesting;
                }
                event.setCancelled(true);
            }
            if (!event.isCancelled()) accepted = mob;
        }
        if (event.isCancelled()) rejected.add(mob);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void allowed(CreatureSpawnEvent event) { ++allowed; }

    @EventHandler(priority = EventPriority.MONITOR)
    public void parent(EntitySpawnEvent event) {
        if (event instanceof CreatureSpawnEvent) ++seen;
    }

    @Override public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player player) || !player.isOp()) return false;
        try {
            admin = player;
            switch (args[0]) {
                case "mode" -> mode = args[1];
                case "state" -> {}
                default -> throw new IllegalArgumentException("unknown operation");
            }
            for (var invalid : rejected) {
                check(!invalid.isValid() && invalid.isDead() &&
                        invalid.getWorld().getEntity(invalid.getUniqueId()) == null, "rejected");
            }
            if (accepted != null) check(accepted.isValid() &&
                    accepted.getWorld().getEntity(accepted.getUniqueId()) == accepted &&
                    accepted.getEntitySpawnReason() == SpawnReason.COMMAND, "accepted");
            var actors = new ArrayList<String>();
            for (var world : getServer().getWorlds()) {
                for (var mob : world.getLivingEntities()) {
                    if (mob instanceof Player) continue;
                    actors.add(mob.getEntityId() + "/" + world.getEnvironment() + "/" + mob.getType() +
                            "/" + mob.getEntitySpawnReason());
                }
            }
            String rejectedIds = String.join(",",rejected.stream().map(m -> "" + m.getEntityId()).toList());
            player.sendMessage("FR commands=" + commands + " seen=" + seen + " allowed=" + allowed +
                    " natural=" + automatic + " accepted=" + (accepted == null ? 0 : accepted.getEntityId()) +
                    " auto=" + (natural == null ? 0 : natural.getEntityId()) + " actors=" + String.join(",",actors) +
                    " rejected=" + rejectedIds + " fault=" + fault + " end");
        } catch (Throwable error) {
            error.printStackTrace();
            player.sendMessage("FR exception=" + error.getClass().getSimpleName() + " end");
        }
        return true;
    }
}
