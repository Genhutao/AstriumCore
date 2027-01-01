package probe;

import java.util.Arrays;
import org.bukkit.Bukkit;
import org.bukkit.ExplosionResult;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.entity.EnderDragon;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.Ghast;
import org.bukkit.entity.LargeFireball;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.entity.ExplosionPrimeEvent;
import org.bukkit.event.entity.ProjectileHitEvent;
import org.bukkit.event.entity.ProjectileLaunchEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.util.Vector;

/** Observe the protocol simulation through public Paper calls only. */
@SuppressWarnings({"deprecation", "removal"})
public final class GhastFireballProbe extends JavaPlugin implements Listener {
    private String errors = "-", mode = "allow";
    private String owner = "-", target = "-", victim = "-", cause = "-", flags = "-", source = "-", killer = "-";
    private String hitAt = "-", face = "-", shotAt = "-", speed = "-", charged = "-";
    private int launch, hit, prime, deflect, damage, explode, death, discs, alive, trackers, wire, ownerId;
    private int blocks, left, cancelled, contact, blast, victimId, xp, ignites;
    private String ignited = "-";
    private float radius, yield;
    private boolean fire;
    private String[] options = new String[0];

    @Override public void onEnable() { getServer().getPluginManager().registerEvents(this, this); }

    private void check(boolean ok, String message) {
        if (!ok && errors.equals("-")) errors = message;
    }

    private static String tag(Entity entity) {
        return entity instanceof Player player ? player.getName() : entity == null ? "-" : entity.getType().name();
    }

    private static String xyz(Block block) { return block.getX() + "," + block.getY() + "," + block.getZ(); }

    private void record(LargeFireball shot, boolean inspect) {
        check(Bukkit.isPrimaryThread() && shot.getType() == EntityType.FIREBALL &&
                shot.getDisplayItem().getType() == Material.FIRE_CHARGE &&
                shot.getBoundingBox().getHeight() == 1 && shot.getWidth() == 1, "projectile");
        wire = shot.getEntityId();
        if (shot.getShooter() instanceof Entity entity) {
            owner = tag(entity);
            ownerId = entity.getEntityId();
            if (entity instanceof Ghast ghast) {
                charged = Boolean.toString(ghast.isCharging());
                check(ghast.getExplosionPower() == 1, "power");
            }
            check(entity.getWorld() == shot.getWorld(), "world");
        } else {
            owner = "-";
            ownerId = 0;
        }
        var pos = shot.getLocation();
        shotAt = pos.getX() + "," + pos.getY() + "," + pos.getZ();
        var velocity = shot.getVelocity();
        speed = velocity.getX() + "," + velocity.getY() + "," + velocity.getZ();
        if (inspect) {
            check(shot.isValid() && !shot.isDead() && shot.getWorld().getEntity(shot.getUniqueId()) == shot &&
                    Bukkit.getEntity(shot.getUniqueId()) == shot &&
                    shot.getWorld().getNearbyEntities(shot.getBoundingBox()).contains(shot), "lookup");
            trackers = shot.getTrackedBy().size();
        }
    }

    @EventHandler public void launch(ProjectileLaunchEvent event) {
        if (!(event.getEntity() instanceof LargeFireball shot)) return;
        ++launch;
        if (mode.equals("launchcancel")) {
            event.setCancelled(true);
            ++cancelled;
        } else if (mode.equals("edit")) {
            shot.setVelocity(new Vector(Double.parseDouble(options[0]), Double.parseDouble(options[1]),
                    Double.parseDouble(options[2])));
            shot.setYield(Float.parseFloat(options[3]));
            shot.setIsIncendiary(Boolean.parseBoolean(options[4]));
        }
        record(shot, false);
        radius = shot.getYield();
        fire = shot.isIncendiary();
    }

    @EventHandler public void hit(ProjectileHitEvent event) {
        if (!(event.getEntity() instanceof LargeFireball shot)) return;
        ++hit;
        record(shot, false);
        var block = event.getHitBlock();
        check((block == null) != (event.getHitEntity() == null), "contact");
        target = block == null ? tag(event.getHitEntity()) : "BLOCK";
        hitAt = block == null ? "-" : xyz(block);
        face = event.getHitBlockFace() == null ? "-" : event.getHitBlockFace().name();
        if (mode.equals("hitcancel")) {
            event.setCancelled(true);
            ++cancelled;
        }
    }

    @EventHandler public void prime(ExplosionPrimeEvent event) {
        if (!(event.getEntity() instanceof LargeFireball shot)) return;
        ++prime;
        record(shot, false);
        if (mode.equals("primecancel")) {
            event.setCancelled(true);
            ++cancelled;
        } else if (mode.equals("prime")) {
            event.setRadius(Float.parseFloat(options[0]));
            event.setFire(Boolean.parseBoolean(options[1]));
        }
        radius = event.getRadius();
        fire = event.getFire();
    }

    @EventHandler public void hurt(EntityDamageByEntityEvent event) {
        if (event.getEntity() instanceof LargeFireball shot && event.getDamager() instanceof Player) {
            ++deflect;
            record(shot, false);
            if (mode.equals("deflectcancel")) {
                event.setCancelled(true);
                ++cancelled;
            }
            return;
        }
        if (!(event.getDamager() instanceof LargeFireball shot)) return;
        ++damage;
        record(shot, false);
        victim = tag(event.getEntity());
        victimId = event.getEntity().getEntityId();
        cause = event.getCause().name();
        var link = event.getDamageSource();
        check(link.getDirectEntity() == shot && link.getCausingEntity() == shot.getShooter(), "source");
        if (cause.equals("PROJECTILE")) ++contact;
        else if (cause.equals("ENTITY_EXPLOSION")) ++blast;
        else check(false, "cause");
        if (mode.equals("damagecancel")) {
            event.setCancelled(true);
            ++cancelled;
        } else if (mode.equals("damage")) {
            event.setDamage(Double.parseDouble(options[0]));
        }
    }

    @EventHandler public void death(EntityDeathEvent event) {
        if (!(event.getDamageSource().getDirectEntity() instanceof LargeFireball shot)) return;
        ++death;
        record(shot, false);
        killer = tag(event.getEntity().getKiller());
        discs = event.getDrops().stream().filter(s -> s.getType() == Material.MUSIC_DISC_TEARS)
                .mapToInt(ItemStack::getAmount).sum();
        if (event.getEntity() instanceof Ghast && shot.getShooter() instanceof Player &&
                event.getDamageSource().getDamageType().getKey().getKey().equals("fireball")) {
            check(event.getEntity().getKiller() == shot.getShooter(), "killer");
        }
        if (mode.equals("deathcancel")) {
            event.setReviveHealth(4);
            event.setCancelled(true);
            ++cancelled;
        } else if (mode.equals("deathdrop")) {
            event.getDrops().clear();
            event.getDrops().add(new ItemStack(Material.DIAMOND, 2));
            event.setDroppedExp(13);
        }
        xp = event.getDroppedExp();
    }

    @EventHandler public void ignite(org.bukkit.event.block.BlockIgniteEvent event) {
        if (event.getCause() != org.bukkit.event.block.BlockIgniteEvent.IgniteCause.EXPLOSION) return;
        ++ignites;
        Entity actor = event.getIgnitingEntity();
        check(actor != null && actor.getWorld() == event.getBlock().getWorld() && event.getPlayer() == null &&
                event.getBlock().isEmpty(), "ignite");
        ignited = xyz(event.getBlock());
        if (mode.equals("ignitecancel")) {
            event.setCancelled(true);
            ++cancelled;
        }
    }

    @EventHandler public void explode(EntityExplodeEvent event) {
        Entity entity = event.getEntity();
        if (!(entity instanceof LargeFireball) && !(entity instanceof EnderDragon) &&
                entity.getType() != EntityType.END_CRYSTAL) return;
        ++explode;
        source = tag(entity);
        flags = event.getExplosionResult().name();
        check(entity.getWorld() == event.getLocation().getWorld() &&
                event.getExplosionResult() == (entity instanceof EnderDragon ?
                        ExplosionResult.DESTROY : ExplosionResult.DESTROY_WITH_DECAY), "explosion");
        blocks = event.blockList().size();
        check(event.blockList().stream().allMatch(block -> block.getWorld() == entity.getWorld()), "blocks");
        if (mode.equals("blockcancel")) {
            event.setCancelled(true);
            ++cancelled;
        } else if (mode.equals("filter")) {
            String protectedBlock = String.join(",", options);
            event.blockList().removeIf(block -> xyz(block).equals(protectedBlock));
        } else if (mode.equals("yield")) event.setYield(Float.parseFloat(options[0]));
        yield = event.getYield();
        left = event.blockList().size();
    }

    private void reset(String[] args) {
        mode = args[0];
        options = Arrays.copyOfRange(args, 1, args.length);
        int expected = switch (mode) {
            case "allow", "launchcancel", "hitcancel", "deflectcancel", "damagecancel", "primecancel",
                    "blockcancel", "deathcancel", "deathdrop", "ignitecancel" -> 0;
            case "yield", "damage" -> 1;
            case "prime" -> 2;
            case "filter" -> 3;
            case "edit" -> 5;
            default -> -1;
        };
        if (options.length != expected) throw new IllegalArgumentException("Invalid fire probe command");
        owner = target = victim = cause = flags = source = killer = hitAt = face = shotAt = speed = charged = "-";
        launch = hit = prime = deflect = damage = explode = death = discs = alive = trackers = wire = ownerId = 0;
        blocks = left = cancelled = contact = blast = victimId = xp = ignites = 0;
        ignited = "-";
        radius = yield = 0;
        fire = false;
    }

    @Override public boolean onCommand(org.bukkit.command.CommandSender sender, org.bukkit.command.Command command,
                                       String label, String[] args) {
        try {
            String op = args.length == 0 ? "stats" : args[0];
            if (op.equals("read") || op.equals("remove")) {
                alive = 0;
                int wanted = args.length > 1 ? Integer.parseInt(args[1]) : 0;
                for (var world : Bukkit.getWorlds()) for (var shot : world.getEntitiesByClass(LargeFireball.class)) {
                    if (wanted != 0 && wanted != shot.getEntityId()) continue;
                    ++alive;
                    record(shot, true);
                    radius = shot.getYield();
                    fire = shot.isIncendiary();
                    if (op.equals("remove")) {
                        shot.remove();
                        check(!shot.isValid() && shot.isDead(), "removed");
                    }
                }
            } else if (!op.equals("stats")) reset(args);
            sender.sendMessage("FB mode=" + mode + " launch=" + launch + " hit=" + hit + " prime=" + prime +
                    " deflect=" + deflect + " damage=" + damage + " explode=" + explode + " death=" + death +
                    " discs=" + discs + " killer=" + killer + " xp=" + xp + " wire=" + wire + " owner=" + owner +
                    " ownerwire=" + ownerId + " target=" + target + " victim=" + victim + " victimwire=" + victimId +
                    " contact=" + contact + " blast=" + blast + " cause=" + cause + " radius=" + radius +
                    " fire=" + fire + " yield=" + yield + " blocks=" + blocks + " left=" + left +
                    " flags=" + flags + " source=" + source + " cancelled=" + cancelled + " alive=" + alive +
                    " trackers=" + trackers + " charged=" + charged + " at=" + shotAt + " speed=" + speed +
                    " hitat=" + hitAt + " face=" + face + " ignites=" + ignites + " ignited=" + ignited +
                    " errors=" + errors + " end");
        } catch (RuntimeException | LinkageError failure) {
            failure.printStackTrace();
            sender.sendMessage("PROBE ERROR " + failure);
        }
        return true;
    }
}
