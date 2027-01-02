package probe;

import java.util.HashMap;
import java.util.Map;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.AbstractArrow;
import org.bukkit.event.entity.EntityTeleportEvent;
import org.bukkit.World;
import org.bukkit.block.BlockFace;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.Player;
import org.bukkit.entity.Shulker;
import org.bukkit.entity.ShulkerBullet;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.CreatureSpawnEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityPotionEffectEvent;
import org.bukkit.event.entity.ProjectileHitEvent;
import org.bukkit.event.entity.ProjectileLaunchEvent;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.util.Vector;

/** Compiled against Paper only. Never creates shells or edits drops. */
@SuppressWarnings({"deprecation", "removal"})
public final class CityShulkerProbe extends JavaPlugin implements Listener {
    private String error = "-", mode = "deny";
    private int spawns, commands, launched, denied, hit, vetoHit, damage, vetoDamage, effect, vetoEffect;
    private int shot, owner, evicted, edits, successful, lost;
    private int moves, bounced, arrowDamage;
    private final Map<Integer,String> operations = new HashMap<>();
    private ShulkerBullet previous;
    private int lastHit = -1, lastDamage = -1;

    @Override public void onEnable() {
        Bukkit.getPluginManager().registerEvents(this, this);
    }

    private void check(boolean ok, String detail) {
        if (!ok && error.equals("-")) error = detail;
    }

    private void caught(Throwable problem) {
        problem.printStackTrace();
        check(false, problem.getClass().getSimpleName());
    }

    @EventHandler public void spawn(CreatureSpawnEvent event) {
        if (event.getEntityType() != EntityType.SHULKER) return;
        try {
            Shulker shell = (Shulker)event.getEntity();
            check(Bukkit.isPrimaryThread() && shell.getAttachedFace() == BlockFace.DOWN &&
                    shell.getHeight() == 1. && shell.getPeek() == 0f && shell.getColor() == null && shell.getHealth() == 30, "spawn");
            if (event.getSpawnReason() == CreatureSpawnEvent.SpawnReason.CHUNK_GEN) {
                check(shell.getWorld().getEnvironment() == World.Environment.THE_END, "dimension");
                if (++spawns == 1) event.setCancelled(true);
            } else {
                check(event.getSpawnReason() == CreatureSpawnEvent.SpawnReason.COMMAND, "origin");
                ++commands;
            }
        } catch (Throwable t) { caught(t); }
    }

    @EventHandler public void launch(ProjectileLaunchEvent event) {
        if (event.getEntityType() != EntityType.SHULKER_BULLET) return;
        try {
            ShulkerBullet bullet = (ShulkerBullet)event.getEntity();
            ++launched;
            shot = bullet.getEntityId();
            String selected = mode;
            mode = "deny"; // only one launch is armed at a time
            check(Bukkit.isPrimaryThread() && bullet.isValid() && bullet.getWidth() == .3125 &&
                    bullet.getBoundingBox().getHeight() == .3125, "shape");
            check(bullet.getWorld().getEntity(bullet.getUniqueId()) == bullet &&
                    bullet.getWorld().getEntitiesByClass(ShulkerBullet.class).contains(bullet), "query");
            Shulker shell = (Shulker)bullet.getShooter();
            owner = shell.getEntityId();
            check(shell.getHeight() == 2. && shell.getBoundingBox().getHeight() == 2., "shell-extended");
            var target = bullet.getTarget();
            check(shell.getPeek() == 1f && shell.getWorld() == bullet.getWorld() &&
                    target instanceof Player hunter && hunter.getName().equals("ShellHunter"), "ownership");
            if (selected.equals("deny")) {
                ++denied;
                event.setCancelled(true);
                return;
            }
            previous = bullet;
            operations.put(shot,selected);
            if (selected.equals("edit")) {
                bullet.setTarget(null);
                check(bullet.getTarget() == null, "clear-target");
                bullet.setTarget(target);
                bullet.setTargetDelta(new Vector(0.,.05,0.));
                bullet.setCurrentMovementDirection(BlockFace.UP);
                bullet.setFlightSteps(3);
                check(bullet.getTarget() == target && bullet.getTargetDelta().getY() == .05 &&
                        bullet.getCurrentMovementDirection() == BlockFace.UP &&
                        bullet.getFlightSteps() == 3, "edit");
                try { bullet.setFlightSteps(-1); check(false, "negative-steps"); }
                catch (IllegalArgumentException expected) {}
                try { bullet.setCurrentMovementDirection(BlockFace.SOUTH_EAST); check(false, "direction"); }
                catch (IllegalArgumentException expected) {}
                try { bullet.setTargetDelta(new Vector(Double.NaN,0.,0.)); check(false, "nan"); }
                catch (IllegalArgumentException expected) {}
                check(bullet.getFlightSteps() == 3 && bullet.getCurrentMovementDirection() == BlockFace.UP, "atomic");
                ++edits;
            }
        } catch (Throwable t) { event.setCancelled(true); caught(t); }
    }

    @EventHandler public void move(EntityTeleportEvent event) {
        if (!(event.getEntity() instanceof Shulker shell)) return;
        try {
            var from = event.getFrom();
            check(Bukkit.isPrimaryThread() && shell.getEntityId() == owner && shell.getPeek() == 0f &&
                    from.getX() == .5 && from.getY() == -59 && from.getZ() == 7.5 &&
                    from.getWorld() == shell.getWorld() && event.getTo() != null, "shell-teleport");
            switch (++moves) {
                case 1 -> event.setCancelled(true);
                case 2 -> event.setTo(from.clone().add(10, 0, 0)); // outside the allowed range
                case 3 -> from.getBlock().getRelative(BlockFace.DOWN).setType(Material.STONE);
                case 4 -> event.setTo(from.clone().add(1, 0, 0));
                default -> check(false, "excess-teleports");
            }
        } catch (Throwable t) { event.setCancelled(true); caught(t); }
    }

    @EventHandler public void hit(ProjectileHitEvent event) {
        if (event.getEntity() instanceof AbstractArrow && event.getHitEntity() instanceof Shulker shell) {
            check(shell.getEntityId() == owner && shell.getPeek() == 0f && shell.getHeight() == 1., "closed-hit");
            ++bounced;
            return;
        }
        if (!(event.getEntity() instanceof ShulkerBullet bullet)) return;
        try {
            int id = bullet.getEntityId();
            String selected = operations.get(id);
            ++hit;
            lastHit = id;
            check(Bukkit.isPrimaryThread() && selected != null && bullet.isValid(), "hit-order");
            if (event.getHitEntity() == null) { ++lost; return; }
            check(event.getHitEntity() == bullet.getTarget() && event.getHitBlock() == null, "victim");
            if ("vetoHit".equals(selected)) {
                ++vetoHit;
                event.setCancelled(true);
            }
        } catch (Throwable t) { caught(t); }
    }

    @EventHandler public void damage(EntityDamageByEntityEvent event) {
        if (event.getEntity() instanceof Shulker && event.getDamager() instanceof AbstractArrow) ++arrowDamage;
        if (!(event.getDamager() instanceof ShulkerBullet bullet)) return;
        try {
            ++damage;
            int id = bullet.getEntityId();
            lastDamage = id;
            check(Bukkit.isPrimaryThread() && lastHit == id && bullet.getShooter() instanceof Shulker &&
                    bullet.getTarget() == event.getEntity() && event.getCause() == EntityDamageEvent.DamageCause.PROJECTILE &&
                    event.getDamage() == 4., "projectile-damage");
            if ("vetoDamage".equals(operations.get(id))) {
                ++vetoDamage;
                event.setCancelled(true);
            } else event.setDamage(2.);
        } catch (Throwable t) { caught(t); }
    }

    @EventHandler public void effect(EntityPotionEffectEvent event) {
        var next = event.getNewEffect();
        if (next == null || next.getType() != PotionEffectType.LEVITATION) return;
        try {
            ++effect;
            check(Bukkit.isPrimaryThread() && event.getEntity() instanceof Player &&
                    next.getDuration() == 200 && next.getAmplifier() == 0 &&
                    event.getCause() == EntityPotionEffectEvent.Cause.ATTACK &&
                    lastHit == lastDamage && lastDamage > 0, "effect");
            if ("vetoEffect".equals(operations.get(lastDamage))) {
                ++vetoEffect;
                event.setCancelled(true);
            } else ++successful;
        } catch (Throwable t) { caught(t); }
    }

    @Override public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        int city = 0, live = 0, levitation = 0, floorX = -1, closed = -1;
        double hp = -1;
        try {
            if (args.length > 0) mode = args[0];
            for (var world : Bukkit.getWorlds()) {
                if (world.getEnvironment() == World.Environment.THE_END) {
                    for (Shulker resident : world.getEntitiesByClass(Shulker.class)) {
                        check(resident.getHealth() == 30 && resident.getPeek() == 0f, "idle");
                        ++city;
                    }
                }
                if (world.getEnvironment() == World.Environment.NORMAL) {
                    for (Shulker mob : world.getEntitiesByClass(Shulker.class)) {
                        if (mob.getEntityId() != owner && owner != 0) continue;
                        var position = mob.getLocation();
                        check(mob.getHealth() == 30 && position.getY() == -59 && position.getZ() == 7.5, "shell-state");
                        floorX = position.getBlockX();
                        closed = mob.getHeight() == 1. ? 1 : 0;
                    }
                }
                live += world.getEntitiesByClass(ShulkerBullet.class).size();
            }
            var hunter = Bukkit.getPlayerExact("ShellHunter");
            if (hunter != null) {
                hp = hunter.getHealth();
                var active = hunter.getPotionEffect(PotionEffectType.LEVITATION);
                if (active != null) levitation = active.getDuration();
            }
            if (previous != null && !previous.isValid()) {
                check(previous.isDead() && previous.getWorld().getEntity(previous.getUniqueId()) == null, "removed");
                previous = null;
                ++evicted;
            }
        } catch (Throwable t) { caught(t); }
        sender.sendMessage("SH errors=" + error + " city=" + city + " spawns=" + spawns + " summoned=" + commands +
                " launched=" + launched + " denied=" + denied + " hit=" + hit + " vetoHit=" + vetoHit +
                " damage=" + damage + " vetoDamage=" + vetoDamage + " effect=" + effect + " vetoEffect=" + vetoEffect +
                " edits=" + edits + " ok=" + successful + " evicted=" + evicted + " lost=" + lost +
                " moves=" + moves + " x=" + floorX + " closed=" + closed + " bounce=" + bounced +
                " penetrated=" + arrowDamage + " living=" + live + " last=" + shot + " owner=" + owner + " hp=" + hp + " lev=" + levitation + " end");
        return true;
    }
}
