package probe;

import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Blaze;
import org.bukkit.entity.Cow;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.LargeFireball;
import org.bukkit.entity.Player;
import org.bukkit.entity.SmallFireball;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockIgniteEvent;
import org.bukkit.event.entity.EntityCombustByEntityEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.entity.ExplosionPrimeEvent;
import org.bukkit.event.entity.ProjectileHitEvent;
import org.bukkit.event.entity.ProjectileLaunchEvent;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.util.Vector;

/** Hostile shots always originate in native blaze AI. Never synthesize a damage or ignition event. */
@SuppressWarnings({"deprecation", "removal"})
public final class BlazeFireballProbe extends JavaPlugin implements Listener {
    private static final String RUNNER = "BlazeTarget";
    private String mode = "cancel", order = "", errors = "-", impact = "-", ignite = "-", face = "-";
    private int attempts, shots, hits, damage, burns, ticks, lights, deaths, blocked, exploded;
    private int firstTick, previousTick, gap1, gap2;
    private double raw, applied;
    private float seconds;
    private SmallFireball current;
    private Blaze owner;
    private Cow cow;
    private int mobTicks, mobDeath, cooked;

    @Override public void onEnable() { getServer().getPluginManager().registerEvents(this, this); }

    private void check(boolean ok, String message) {
        if (!ok && errors.equals("-")) errors = message;
    }

    private static String xyz(Block block) { return block.getX() + "," + block.getY() + "," + block.getZ(); }

    private void validate(SmallFireball shot) {
        check(Bukkit.isPrimaryThread() && shot.getType() == EntityType.SMALL_FIREBALL &&
                shot.getDisplayItem().getType() == Material.FIRE_CHARGE, "type");
        // Subtracting rounded world-space endpoints need not recover the
        // exact local width. Compare all six endpoints to the physical box.
        var at = shot.getLocation();
        var box = shot.getBoundingBox();
        check(shot.getWidth() == .3125 && shot.getHeight() == .3125 &&
                box.getMinX() == at.getX() - .15625 && box.getMaxX() == at.getX() + .15625 &&
                box.getMinY() == at.getY() && box.getMaxY() == at.getY() + .3125 &&
                box.getMinZ() == at.getZ() - .15625 && box.getMaxZ() == at.getZ() + .15625, "size");
        check(shot.isValid() && !shot.isDead() && shot.getWorld().getEntity(shot.getUniqueId()) == shot &&
                Bukkit.getEntity(shot.getUniqueId()) == shot &&
                shot.getWorld().getNearbyEntities(shot.getBoundingBox()).contains(shot) &&
                shot.getWorld().getEntitiesByClass(SmallFireball.class).contains(shot) &&
                !shot.getWorld().getEntitiesByClass(LargeFireball.class).contains(shot), "lookup");
    }

    @EventHandler public void launch(ProjectileLaunchEvent event) {
        if (!(event.getEntity() instanceof SmallFireball shot)) return;
        ++attempts;
        int now = Bukkit.getCurrentTick();
        if (attempts == 1) firstTick = now;
        if (attempts == 2) gap1 = now - previousTick;
        if (attempts == 3) gap2 = now - previousTick;
        previousTick = now;
        if (mode.equals("cancel") || !mode.equals("burst") && !mode.equals("rapid") && shots != 0) {
            event.setCancelled(true);
            blocked++;
            return;
        }
        ++shots;
        order += "L";
        current = shot;
        validate(shot);
        check(shot.getShooter() instanceof Blaze, "shooter");
        if (shot.getShooter() instanceof Blaze blaze) {
            owner = blaze;
            blaze.setFireTicks(100);
            check(blaze.getFireTicks() == 0, "blaze-immune");
            check(blaze.getWorld() == shot.getWorld() && blaze.getUniqueId().equals(shot.getOwnerUniqueId()),
                    "shooter-identity");
        }
        check(shot.isIncendiary() && shot.getYield() == 0, "incendiary");
        if (mode.equals("burst")) return;
        if (mode.equals("freeze") || mode.equals("cow")) {
            shot.setVelocity(new Vector());
            shot.setIsIncendiary(false);
            return;
        }
        // Keep the real muzzle and speed. Remove only the randomized spread for contact assertions.
        var target = Bukkit.getPlayerExact(RUNNER).getLocation().add(0, .9, 0);
        var direction = target.toVector().subtract(shot.getLocation().toVector()).normalize();
        // Fast shots in this mode land before the next launch. They still
        // travel the same distance and use the native swept hit transaction.
        shot.setVelocity(direction.multiply(mode.equals("rapid") ? 1. : .1));
        if (mode.equals("rapid")) shot.setIsIncendiary(false);
        if (mode.equals("dry") || mode.equals("wall-dry")) shot.setIsIncendiary(false);
        if (mode.startsWith("wall")) {
            // Place a backing block only after the real line-of-sight check.
            shot.getWorld().getBlockAt(0, -59, 3).setType(Material.NETHERRACK, false);
            shot.getWorld().getBlockAt(0, -58, 2).setType(Material.NETHERRACK, false);
        }
    }

    @EventHandler public void hit(ProjectileHitEvent event) {
        if (!(event.getEntity() instanceof SmallFireball shot)) return;
        ++hits;
        order += "H";
        if (mode.equals("burst")) {
            event.setCancelled(true);
            return;
        }
        check(shot == current && shot.getShooter() == owner && shot.isValid(), "hit");
        Entity target = event.getHitEntity();
        if (target != null) impact = target instanceof Player p ? p.getName() : target.getType().name();
        else if (event.getHitBlock() != null) {
            impact = xyz(event.getHitBlock());
            face = String.valueOf(event.getHitBlockFace());
        } else check(false, "missing-hit");
        if (mode.equals("hitcancel")) event.setCancelled(true);
        if (mode.equals("hitremove")) shot.remove();
    }

    @EventHandler public void damage(EntityDamageByEntityEvent event) {
        if (event.getEntity() instanceof SmallFireball) check(false, "reflection");
        if (!(event.getDamager() instanceof SmallFireball shot)) return;
        ++damage;
        order += "D";
        check(shot == current && shot.isValid() && event.getCause() == EntityDamageEvent.DamageCause.PROJECTILE,
                "damage");
        var link = event.getDamageSource();
        check(link.getDirectEntity() == shot && link.getCausingEntity() == owner &&
                link.getDamageType().getKey().getKey().equals("fireball"), "source");
        raw = event.getDamage();
        if (mode.equals("damagecancel")) event.setCancelled(true);
        if (mode.equals("rewrite")) event.setDamage(2);
        if (mode.equals("lethal")) event.setDamage(100);
        applied = event.getFinalDamage();
    }

    @EventHandler public void burn(EntityCombustByEntityEvent event) {
        if (!(event.getCombuster() instanceof SmallFireball shot)) return;
        ++burns;
        order += "C";
        check(shot == current && shot.isValid() && shot.getShooter() == owner && event.getDuration() == 5f,
                "combustion-source");
        if (mode.equals("combustcancel")) event.setCancelled(true);
        if (mode.equals("rewrite")) event.setDuration(1.25f);
        seconds = event.getDuration();
    }

    @EventHandler public void ticking(EntityDamageEvent event) {
        if (event.getCause() != EntityDamageEvent.DamageCause.FIRE_TICK) return;
        if (event.getEntity() instanceof Player player && RUNNER.equals(player.getName())) ++ticks;
        if (cow != null && event.getEntity() == cow) {
            check(!(event instanceof EntityDamageByEntityEvent) && event.getDamageSource().getDirectEntity() == null &&
                    event.getDamageSource().getCausingEntity() == null && event.getDamage() == 1, "burn-tick");
            ++mobTicks;
            if (mobTicks == 1) event.setCancelled(true);
            else event.setDamage(100);
        }
    }

    @EventHandler public void ignite(BlockIgniteEvent event) {
        if (!(event.getIgnitingEntity() instanceof SmallFireball shot)) return;
        ++lights;
        order += "F";
        check(shot == current && shot.isValid() && event.getBlock().isEmpty() &&
                event.getCause() == BlockIgniteEvent.IgniteCause.FIREBALL, "ignite");
        ignite = xyz(event.getBlock());
        if (mode.equals("wall-cancel")) event.setCancelled(true);
        if (mode.equals("wall-stale")) event.getBlock().setType(Material.GOLD_BLOCK, false);
    }

    @EventHandler public void death(EntityDeathEvent event) {
        if (cow != null && event.getEntity() == cow &&
                event.getDamageSource().getDamageType().getKey().getKey().equals("on_fire")) {
            check(cow.getKiller() == null && cow.getLastDamageCause() != null &&
                    cow.getLastDamageCause().getCause() == EntityDamageEvent.DamageCause.FIRE_TICK &&
                    event.getDamageSource().getDirectEntity() == null && event.getDroppedExp() == 0, "burn-death");
            ++mobDeath;
            if (mobDeath == 1) {
                event.setReviveHealth(4);
                event.setCancelled(true);
            } else {
                cooked = event.getDrops().stream().filter(it -> it.getType() == Material.COOKED_BEEF)
                        .mapToInt(it -> it.getAmount()).sum();
            }
            return;
        }
        if (!(event.getDamageSource().getDirectEntity() instanceof SmallFireball shot)) return;
        check(shot == current && event.getDamageSource().getCausingEntity() == owner, "death");
        ++deaths;
        order += "X";
    }

    @EventHandler public void prime(ExplosionPrimeEvent event) {
        if (event.getEntity() instanceof SmallFireball) ++exploded;
    }

    @EventHandler public void explode(EntityExplodeEvent event) {
        if (event.getEntity() instanceof SmallFireball) ++exploded;
    }

    private void reset(String next) {
        order = "";
        errors = impact = face = ignite = "-";
        current = null;
        owner = null;
        cow = null;
        mobTicks = mobDeath = cooked = 0;
        attempts = shots = hits = damage = burns = ticks = lights = deaths = blocked = exploded = 0;
        firstTick = previousTick = gap1 = gap2 = 0;
        raw = applied = seconds = 0;
        mode = next;
    }

    @Override public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        try {
            String op = args.length == 0 ? "stats" : args[0];
            var player = Bukkit.getPlayerExact(RUNNER);
            switch (op) {
                case "stats" -> { }
                case "rest" -> {
                    player.setFireTicks(0);
                    player.setHealth(20);
                    reset("cancel");
                }
                case "burnstate" -> {
                    owner = player.getWorld().getEntitiesByClass(Blaze.class).stream().findFirst().orElseThrow();
                    owner.setFireTicks(100);
                    check(owner.getFireTicks() == 0, "immune-write");
                    cow = player.getWorld().getEntitiesByClass(Cow.class).stream().findFirst().orElseThrow();
                    cow.setFireTicks(75);
                    check(cow.getFireTicks() == 75, "fire-write");
                    cow.setFireTicks(0);
                    check(cow.getFireTicks() == 0, "fire-clear");
                }
                case "expired" -> {
                    check(!owner.isValid() && owner.getFireTicks() == 0, "invalid-blaze");
                    try {
                        owner.setFireTicks(60);
                        check(false, "stale-handle");
                    } catch (IllegalStateException expected) { }
                }
                case "aim" -> {
                    cow = player.getWorld().getEntitiesByClass(Cow.class).stream()
                            .filter(entity -> entity.getLocation().distanceSquared(current.getLocation()) < 20)
                            .findFirst().orElseThrow();
                    var target = cow.getLocation().add(0, .8, 0).toVector();
                    current.setIsIncendiary(true);
                    current.setVelocity(target.subtract(current.getLocation().toVector()).normalize().multiply(.7));
                }
                case "owner" -> {
                    current.setShooter(player);
                    check(current.getShooter() == player && player.getUniqueId().equals(current.getOwnerUniqueId()), "player-owner");
                    current.setShooter(null);
                    check(current.getShooter() == null && current.getOwnerUniqueId() == null, "no-owner");
                    current.setShooter(owner);
                    check(current.getShooter() == owner && owner.getUniqueId().equals(current.getOwnerUniqueId()), "mob-owner");
                    current.setIsIncendiary(true);
                }
                case "remove" -> current.remove();
                default -> reset(op);
            }
            boolean alive = current != null && current.isValid();
            if (alive) validate(current);
            sender.sendMessage("BF mode=" + mode + " order=" + (order.isEmpty() ? "-" : order) +
                    " now=" + Bukkit.getCurrentTick() + " first=" + firstTick + " gap1=" + gap1 + " gap2=" + gap2 +
                    " attempts=" + attempts + " shots=" + shots + " blocked=" + blocked +
                    " wire=" + (current == null ? 0 : current.getEntityId()) +
                    " owner=" + (owner == null ? 0 : owner.getEntityId()) + " alive=" + alive +
                    " trackers=" + (alive ? current.getTrackedBy().size() : 0) +
                    " fire=" + (alive && current.isIncendiary()) + " hits=" + hits + " impact=" + impact +
                    " face=" + face + " damage=" + damage + " raw=" + raw + " applied=" + applied +
                    " burns=" + burns + " seconds=" + seconds + " ticks=" + ticks + " lights=" + lights +
                    " ignite=" + ignite + " deaths=" + deaths + " exploded=" + exploded +
                    " mobticks=" + mobTicks + " mobdeath=" + mobDeath + " cooked=" + cooked +
                    " cowhp=" + (cow == null ? -1 : cow.getHealth()) +
                    " cowfire=" + (cow == null ? -1 : cow.getFireTicks()) +
                    " guarding=" + player.isBlocking() +
                    " hp=" + player.getHealth() + " remaining=" + player.getFireTicks() +
                    " errors=" + errors + " end");
        } catch (RuntimeException | LinkageError failure) {
            failure.printStackTrace();
            sender.sendMessage("PROBE ERROR " + failure);
        }
        return true;
    }
}
