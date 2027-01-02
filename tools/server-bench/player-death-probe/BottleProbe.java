package probe;

import com.destroystokyo.paper.event.player.PlayerLaunchProjectileEvent;
import com.destroystokyo.paper.event.player.PlayerPickupExperienceEvent;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.ExperienceOrb;
import org.bukkit.entity.Player;
import org.bukkit.entity.ThrownExpBottle;
import org.bukkit.entity.ThrowableProjectile;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.ExpBottleEvent;
import org.bukkit.event.entity.ProjectileHitEvent;
import org.bukkit.event.entity.ProjectileLaunchEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.util.Vector;

/** Paper contract exercised by bottle_checks.py. */
@SuppressWarnings({"deprecation","removal"})
public final class BottleProbe extends JavaPlugin implements Listener {
    private String mode = "hold", fault = "-", hit = "-", source = "-", orb = "-";
    private int thrown, launch, collisions, effects, pickups, original, passed;
    private ThrownExpBottle pending;
    private boolean hold = true;

    @Override public void onEnable() { getServer().getPluginManager().registerEvents(this, this); }

    private void check(boolean ok, String what) {
        if (!ok && fault.equals("-")) fault = what;
        if (!Bukkit.isPrimaryThread()) fault = "thread";
    }

    @EventHandler public void held(PlayerLaunchProjectileEvent event) {
        if (!(event.getProjectile() instanceof ThrownExpBottle bottle)) return;
        ++thrown;
        pending = bottle;
        check(bottle.getShooter() == event.getPlayer() && event.getItemStack().getType() == Material.EXPERIENCE_BOTTLE
                && bottle.getItem().getType() == Material.EXPERIENCE_BOTTLE && bottle.getItem().getAmount() == 1, "hand");
        if (mode.equals("cancel-hand")) event.setCancelled(true);
        if (mode.equals("free")) event.setShouldConsume(false);
        if (mode.equals("swap"))
            event.getPlayer().getInventory().setItemInMainHand(new ItemStack(Material.APPLE, 2));
    }

    @EventHandler public void launch(ProjectileLaunchEvent event) {
        if (!(event.getEntity() instanceof ThrownExpBottle bottle)) return;
        ++launch;
        check(bottle.getType() == EntityType.EXPERIENCE_BOTTLE &&
                (pending == null || pending == bottle) && !bottle.isValid(), "launch");
        pending = bottle;
        if (mode.equals("cancel-launch")) event.setCancelled(true);
        if (mode.equals("plane")) {
            bottle.setGravity(false);
            bottle.setVelocity(new Vector(0, 0, .6049));
        }
        if (mode.equals("hold")) {
            bottle.setGravity(false);
            bottle.setVelocity(new Vector());
        }
    }

    private String target(ProjectileHitEvent event) {
        var block = event.getHitBlock();
        return block == null ? "entity/" + event.getHitEntity().getEntityId() :
                block.getX() + "/" + block.getY() + "/" + block.getZ() + "/" + event.getHitBlockFace();
    }

    @EventHandler public void hit(ProjectileHitEvent event) {
        if (!(event.getEntity() instanceof ThrownExpBottle bottle)) return;
        ++collisions;
        if (mode.equals("plane")) check(bottle.getLocation().getZ() == 4, "contact-plane");
        if (pending == null) pending = bottle;
        check(event.getClass() == ProjectileHitEvent.class && bottle == pending && bottle.isValid() &&
                bottle.getWorld().getEntity(bottle.getUniqueId()) == bottle, "hit");
        hit = target(event);
        if (mode.equals("skip") && event.getHitEntity() != null) {
            ++passed;
            event.setCancelled(true);
        }
        if (mode.equals("veto-block") && event.getHitBlock() != null) event.setCancelled(true);
        if (mode.equals("remove")) bottle.remove();
    }

    @EventHandler public void splash(ExpBottleEvent event) {
        ++effects;
        original = event.getExperience();
        source = event.getEntity().getUniqueId().toString();
        check(target(event).equals(hit) && event.getEntity() == pending && original >= 3 && original <= 11 &&
                event.getShowEffect() && event.getHandlers() != ProjectileHitEvent.getHandlerList(), "impact");
        if (mode.equals("silent")) event.setShowEffect(false);
        if (mode.equals("random")) return;
        event.setExperience(switch (mode) {
            case "zero" -> 0;
            case "negative" -> -11;
            case "silent" -> 11;
            case "hold" -> 25;
            default -> 17;
        });
    }

    @EventHandler public void pickup(PlayerPickupExperienceEvent event) {
        var current = event.getExperienceOrb();
        if (current.getSpawnReason() != ExperienceOrb.SpawnReason.EXP_BOTTLE) {
            check(false, "pickup-origin");
            return;
        }
        ++pickups;
        check(current.getSourceEntityId() != null && current.getTriggerEntityId() != null &&
                current.isValid(), "pickup");
        orb = current.getSourceEntityId() + "/" + current.getTriggerEntityId();
        if (hold) event.setCancelled(true);
    }

    @Override public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player player) || !player.isOp()) return false;
        try {
            var inv = player.getInventory();
            var world = player.getWorld();
            switch (args[0]) {
                case "prepare" -> {
                    check(world.getEntitiesByClass(ThrownExpBottle.class).isEmpty(), "stale");
                    inv.clear();
                    inv.setHeldItemSlot(0);
                    mode = args[1];
                    var stack = new ItemStack(Material.EXPERIENCE_BOTTLE, 3);
                    if (mode.equals("off")) inv.setItemInOffHand(stack);
                    else inv.setItemInMainHand(stack);
                    player.setExperienceLevelAndProgress(0);
                    player.setTotalExperience(0);
                    player.updateInventory();
                    thrown = launch = collisions = effects = pickups = passed = original = 0;
                    hold = true;
                    hit = source = orb = "-";
                    pending = null;
                }
                case "api" -> {
                    var launched = player.launchProjectile(ThrownExpBottle.class, new Vector(0, 0, 1.25),
                            p -> p.setGravity(false));
                    check(launched != null && launched == pending, "api");
                }
                case "resume" -> {
                    var current = world.getEntitiesByClass(ThrownExpBottle.class).iterator().next();
                    current.setVelocity(new Vector(0, 0, .5));
                    pending = current;
                }
                case "collect" -> hold = false;
                case "state" -> {}
                default -> throw new IllegalArgumentException("invalid command");
            }
            var bottles = world.getEntitiesByClass(ThrownExpBottle.class);
            String entity = "-";
            if (!bottles.isEmpty()) {
                var b = bottles.iterator().next();
                check(bottles.size() == 1 && (pending == null || pending == b) &&
                        b.getWorld() == world && b.getShooter() == player &&
                        world.getEntitiesByClass(ThrowableProjectile.class).contains(b) &&
                        world.getNearbyEntities(b.getLocation(),.25,.25,.25).contains(b) &&
                        java.util.Arrays.asList(b.getChunk().getEntities()).contains(b), "query");
                entity = b.getEntityId() + "/" + b.getUniqueId() + "/" + b.getTicksLived() +
                        "/" + b.hasGravity() + "/" + b.getZ();
            }
            int sum = 0;
            String attribution = "-";
            for (var xp : world.getEntitiesByClass(ExperienceOrb.class)) {
                check(xp.getSpawnReason() == ExperienceOrb.SpawnReason.EXP_BOTTLE, "orb-type");
                sum += xp.getExperience();
                var pair = xp.getSourceEntityId() + "/" + xp.getTriggerEntityId();
                check(attribution.equals("-") || pair.equals(attribution), "orb-owner");
                attribution = pair;
            }
            var hand = mode.equals("off") ? inv.getItemInOffHand() : inv.getItemInMainHand();
            player.sendMessage("BT mode=" + mode + " calls=" + thrown + "/" + launch + "/" + collisions +
                    "/" + effects + " passed=" + passed + " original=" + original + " held=" + hand.getType() +
                    "/" + hand.getAmount() + " hit=" + hit + " p=" + entity + " source=" + source +
                    " pickups=" + pickups + " orb=" + orb + " reward=" + sum + " pair=" + attribution +
                    " total=" + player.getTotalExperience() + " fault=" + fault + " end");
        } catch (Throwable error) {
            error.printStackTrace();
            player.sendMessage("BT exception=" + error.getClass().getSimpleName() + " end");
        }
        return true;
    }
}
