package probe;

import com.destroystokyo.paper.event.entity.EndermanAttackPlayerEvent;
import com.destroystokyo.paper.event.entity.EndermanEscapeEvent;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.entity.Arrow;
import org.bukkit.entity.Cow;
import org.bukkit.entity.Enderman;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityTargetEvent;
import org.bukkit.event.entity.EntityTargetLivingEntityEvent;
import org.bukkit.event.entity.EntityTeleportEvent;
import org.bukkit.event.entity.ProjectileHitEvent;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.plugin.java.JavaPlugin;

@SuppressWarnings({"deprecation", "removal"})
public final class EndermanProbe extends JavaPlugin implements Listener {
    private Enderman mob;
    private String mode = "allow", error = "-", order = "", reason = "-", viewer = "-", original = "-";
    private int stares, masked, targets, escapes, moves, arrows, wet, hit, first, redirected;
    private boolean result;

    @Override public void onEnable() { getServer().getPluginManager().registerEvents(this, this); }

    private void check(boolean valid, String stage) {
        if (!valid && error.equals("-")) error = stage;
    }

    private void step(String code) {
        if (order.length() < 30) order += code;
        check(Bukkit.isPrimaryThread() && mob.isValid() && Bukkit.getEntity(mob.getUniqueId()) == mob, "identity");
    }

    @EventHandler public void stare(EndermanAttackPlayerEvent event) {
        if (event.getEntity() != mob) return;
        if (++stares == 1) first = Bukkit.getCurrentTick();
        if (event.isCancelled()) ++masked;
        step("S");
        viewer = event.getPlayer().getName();
        check(event.getPlayer() == Bukkit.getPlayerExact(viewer), "viewer");
        if (mode.equals("block")) event.setCancelled(true);
        if (mode.equals("force")) event.setCancelled(false);
    }

    @EventHandler public void target(EntityTargetEvent event) {
        if (event.getEntity() != mob) return;
        ++targets;
        step("T");
        check(event instanceof EntityTargetLivingEntityEvent &&
                event.getReason() == EntityTargetEvent.TargetReason.CLOSEST_PLAYER &&
                event.getTarget() instanceof Player, "target-event");
        original = event.getTarget() == null ? "-" : event.getTarget().getName();
        switch (mode) {
            case "notarget" -> event.setCancelled(true);
            case "clear" -> event.setTarget(null);
            case "redirect" -> event.setTarget(Bukkit.getPlayerExact("EnderOther"));
            case "creative" -> event.setTarget(Bukkit.getPlayerExact("EnderObserver"));
            case "self" -> event.setTarget(mob);
            default -> { }
        }
    }

    @EventHandler public void escape(EndermanEscapeEvent event) {
        if (event.getEntity() != mob) return;
        step("E");
        ++escapes;
        reason = event.getReason().name();
        if (mode.equals("escape") || mode.equals("wetdamage") || mode.equals("arrowdeny")) {
            event.setCancelled(true);
        }
    }

    @EventHandler public void teleport(EntityTeleportEvent event) {
        if (event.getEntity() != mob) return;
        step("M");
        ++moves;
        var from = event.getFrom();
        var to = event.getTo();
        check(from.getWorld() == mob.getWorld() && from.distanceSquared(mob.getLocation()) < 1.e-9 &&
                to != null && to.getWorld() == mob.getWorld(), "endpoints");
        switch (mode) {
            case "veto" -> event.setCancelled(true);
            case "null" -> event.setTo(null);
            case "nan" -> event.setTo(new Location(mob.getWorld(), Double.NaN, -59, .5));
            case "cold" -> event.setTo(new Location(mob.getWorld(), 23000.5, -59, .5));
            case "otherworld" -> {
                var other = Bukkit.getWorlds().stream().filter(w -> w != mob.getWorld()).findFirst().orElseThrow();
                event.setTo(new Location(other, 4.5, 45, 5.5));
            }
            case "solid" -> event.setTo(new Location(mob.getWorld(), .5, -59, 6.5));
            case "recursive", "move", "staremove", "water", "arrow", "rain", "daylight" -> {
                if (mode.equals("recursive")) check(!mob.teleport(), "recursive");
                var chosen = new Location(mob.getWorld(), 4.5, -59, 5.5);
                event.setTo(chosen);
                chosen.setX(50000);
                check(event.getTo().getX() == 4.5, "replacement-alias");
                ++redirected;
            }
            default -> { }
        }
    }

    @EventHandler public void arrow(ProjectileHitEvent event) {
        if (event.getHitEntity() != mob || !(event.getEntity() instanceof Arrow)) return;
        ++arrows;
        step("A");
    }

    @EventHandler public void damage(EntityDamageEvent event) {
        if (event.getEntity() != mob) return;
        if (event.getCause() == EntityDamageEvent.DamageCause.DROWNING) {
            step("W");
            ++wet;
            var source = event.getDamageSource();
            check(!(event instanceof EntityDamageByEntityEvent) && source.getDirectEntity() == null &&
                    source.getCausingEntity() == null && source.getDamageType().getKey().getKey().equals("drown"),
                    "water-source");
            if (mode.equals("wetveto")) event.setCancelled(true);
            if (mode.equals("wetdamage")) event.setDamage(3);
        } else {
            ++hit;
            step("D");
        }
    }

    private void mode(String name) {
        stares = masked = targets = escapes = moves = arrows = wet = hit = first = redirected = 0;
        error = reason = viewer = original = "-";
        result = false;
        order = "";
        mode = name;
    }

    private static String position(Location loc) {
        return loc.getX() + "," + loc.getY() + "," + loc.getZ();
    }

    @Override public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        try {
            String op = args.length == 0 ? "stats" : args[0];
            var runner = Bukkit.getPlayerExact("EnderViewer");
            switch (op) {
                case "watch" -> {
                    int wire = Integer.parseInt(args[1]);
                    var world = runner == null ? ((Player) sender).getWorld() : runner.getWorld();
                    mob = world.getEntitiesByClass(Enderman.class).stream()
                            .filter(entity -> entity.getEntityId() == wire).findFirst().orElseThrow();
                    mode("allow");
                }
                case "stats" -> { }
                case "mode" -> mode(args[1]);
                case "flags" -> {
                    mob.setScreaming(Boolean.parseBoolean(args[1]));
                    mob.setHasBeenStaredAt(Boolean.parseBoolean(args[2]));
                    check(mob.isScreaming() == Boolean.parseBoolean(args[1]) &&
                            mob.hasBeenStaredAt() == Boolean.parseBoolean(args[2]), "write-flags");
                }
                case "toward" -> result = mob.teleportTowards(runner);
                case "cow" -> result = mob.teleportTowards(runner.getWorld().getEntitiesByClass(Cow.class)
                        .stream().findFirst().orElseThrow());
                case "random" -> result = mob.teleportRandomly();
                case "jump" -> result = mob.teleport();
                case "self" -> result = mob.teleportTowards(mob);
                case "stale" -> {
                    check(!mob.isValid() && !mob.teleport() && !mob.teleportTowards(runner), "stale");
                    try {
                        mob.setScreaming(true);
                        check(false, "stale-write");
                    } catch (IllegalStateException expected) { }
                }
                default -> throw new IllegalArgumentException(op);
            }
            var live = mob != null && mob.isValid();
            Entity target = live ? mob.getTarget() : null;
            sender.sendMessage("EM mode=" + mode + " order=" + (order.isEmpty() ? "-" : order) +
                    " now=" + Bukkit.getCurrentTick() + " first=" + first + " viewer=" + viewer +
                    " stares=" + stares + " masked=" + masked + " targets=" + targets + " original=" + original +
                    " target=" + (target == null ? "-" : target.getName()) +
                    " escapes=" + escapes + " reason=" + reason + " moves=" + moves + " wet=" + wet +
                    " arrows=" + arrows + " damage=" + hit + " rewrites=" + redirected + " result=" + result +
                    " age=" + (live ? mob.getTicksLived() : -1) + " alive=" + live + " scream=" + (live && mob.isScreaming()) +
                    " stared=" + (live && mob.hasBeenStaredAt()) +
                    " hp=" + (live ? mob.getHealth() : -1) + " pos=" + (live ? position(mob.getLocation()) : "-") +
                    " errors=" + error + " end");
        } catch (RuntimeException | LinkageError failure) {
            failure.printStackTrace();
            sender.sendMessage("PROBE ERROR " + failure);
        }
        return true;
    }
}
