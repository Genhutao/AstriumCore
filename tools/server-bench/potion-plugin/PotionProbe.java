package probe;

import com.destroystokyo.paper.event.player.PlayerLaunchProjectileEvent;
import io.papermc.paper.event.entity.WaterBottleSplashEvent;
import java.util.LinkedHashSet;
import java.util.Set;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.*;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.*;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerItemConsumeEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.PotionMeta;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.potion.PotionType;
import org.bukkit.util.Vector;

@SuppressWarnings({"deprecation", "removal"})
public final class PotionProbe extends JavaPlugin implements Listener {
    private final Set<String> errors = new LinkedHashSet<>();
    private int clicks, launched, playerLaunch, hits, splashes, water, lingering, spawned, applies, used, effects,
            changes, damages, heals, deaths;
    private boolean off;
    private String mode = "-", order = "", direct = "-", cause = "-", effect = "-", victim = "-", hit = "-";
    private int duration, strength, peerHits;
    private double intensity;
    private static final String ACTOR = "PotionActor";
    private static boolean actor(Entity e) { return e instanceof Player && e.getName().equals(ACTOR); }
    private static boolean mob(Entity e) { return e instanceof Cow || e instanceof Zombie; }
    private static boolean potion(Material type) {
        return type == Material.SPLASH_POTION || type == Material.LINGERING_POTION || type == Material.POTION;
    }

    @Override public void onEnable() { getServer().getPluginManager().registerEvents(this, this); }

    private void check(boolean condition, String why) { if (!condition) errors.add(why); }
    private static ItemStack bottle(Material material, PotionType type) {
        var stack = new ItemStack(material);
        var meta = (PotionMeta) stack.getItemMeta();
        meta.setBasePotionType(type);
        if (!stack.setItemMeta(meta)) throw new IllegalStateException("potion rejected");
        return stack;
    }
    private static String name(ItemStack x) {
        return x == null || x.getType().isAir() ? "AIR" : x.getType().name();
    }
    private static int duration(LivingEntity living, PotionEffectType type) {
        var buff = living == null ? null : living.getPotionEffect(type);
        return buff == null ? 0 : buff.getDuration();
    }
    private void reset(String option) {
        mode = option;
        errors.clear();
        clicks = launched = playerLaunch = hits = splashes = water = lingering = spawned = applies = used = 0;
        changes = damages = heals = deaths = effects = duration = strength = peerHits = 0;
        intensity = -1;
        direct = cause = effect = victim = hit = "-";
        order = "";
    }
    private void setup(Player actor, String[] args) {
        reset(args[1]);
        var world = actor.getWorld();
        for (Entity e : world.getEntities())
            if (e instanceof ThrownPotion || e instanceof AreaEffectCloud) e.remove();
        for (var previous : actor.getActivePotionEffects()) actor.removePotionEffect(previous.getType());
        actor.setHealth(20);
        var contents = PotionType.valueOf(args[3]);
        var material = Material.valueOf(args[2]);
        var stack = bottle(material, contents);
        check(((PotionMeta) stack.getItemMeta()).getBasePotionType() == contents, "meta");
        var inventory = actor.getInventory();
        inventory.clear();
        inventory.setHeldItemSlot(0);
        off = args.length > 4 && args[4].equals("off");
        inventory.setItemInMainHand(off ? new ItemStack(Material.APPLE, 4) : stack);
        inventory.setItemInOffHand(off ? stack : new ItemStack(Material.APPLE, 3));
        actor.updateInventory();
    }

    @EventHandler public void click(PlayerInteractEvent event) {
        if (actor(event.getPlayer()) && event.getItem() != null && potion(event.getItem().getType())) {
            clicks++;
            order += "I";
            check(event.getHand() == (off ? EquipmentSlot.OFF_HAND : EquipmentSlot.HAND), "hand");
            if (mode.equals("interact")) event.setCancelled(true);
        }
    }

    @EventHandler public void drink(PlayerItemConsumeEvent event) {
        if (actor(event.getPlayer()) && event.getItem().getType() == Material.POTION) {
            used++;
            order += "D";
            if (mode.equals("drinkcancel")) event.setCancelled(true);
        }
    }

    @EventHandler public void player(PlayerLaunchProjectileEvent event) {
        if (!(event.getProjectile() instanceof ThrownPotion shot)) return;
        playerLaunch++;
        if (mode.startsWith("peer")) {
            shot.setVelocity(new Vector(0, 0, .52));
            if (mode.equals("peerunowned")) {
                // Clear attribution only after the bottle has left the original
                // thrower's own bounding box.
                getServer().getScheduler().runTaskLater(this, () -> {
                    if (shot.isValid()) shot.setShooter(null);
                }, 4L);
            }
        }
        order += "P";
        check(actor(event.getPlayer()) && shot.getShooter() == event.getPlayer(), "owner");
        check(shot.getItem().getType() == event.getItemStack().getType(), "item");
        check(shot.getPotionMeta().getBasePotionType() == ((PotionMeta)event.getItemStack().getItemMeta()).getBasePotionType(), "type");
        switch (mode) {
            case "playercancel" -> event.setCancelled(true);
            case "free" -> event.setShouldConsume(false);
            case "swap" -> event.getPlayer().getInventory().setItemInMainHand(new ItemStack(Material.CARROT, 6));
            case "rewrite" -> shot.setItem(bottle(Material.SPLASH_POTION, PotionType.STRONG_SWIFTNESS));
            case "freeze" -> {
                shot.setGravity(false);
                shot.setVelocity(new Vector());
            }
        }
    }

    @EventHandler public void launch(ProjectileLaunchEvent event) {
        if (event.getEntity() instanceof ThrownPotion shot) {
            launched++;
            order += "L";
            check(shot instanceof LingeringPotion || shot instanceof SplashPotion, "api");
            if (mode.equals("launchcancel")) event.setCancelled(true);
        }
    }

    @EventHandler public void hit(ProjectileHitEvent event) {
        if (!(event.getEntity() instanceof ThrownPotion) || event instanceof PotionSplashEvent ||
                event instanceof LingeringPotionSplashEvent) return;
        hits++;
        hit = event.getHitBlock() != null ? event.getHitBlock().getType().name() :
                event.getHitEntity() != null ? event.getHitEntity().getType().name() : "none";
        order += "H";
        if (event.getHitEntity() instanceof Player hitPlayer && hitPlayer.getName().equals("PotionPeer")) {
            peerHits++;
            if (mode.equals("peerunowned")) check(event.getEntity().getShooter() == null, "detached");
            if (mode.equals("peerveto")) event.setCancelled(true);
        }
        if (mode.equals("hitcancel")) event.setCancelled(true);
    }

    @EventHandler public void splash(PotionSplashEvent event) {
        splashes++;
        order += "S";
        if (event instanceof WaterBottleSplashEvent) water++;
        if (mode.equals("splashcancel")) event.setCancelled(true);
        Player who = Bukkit.getPlayerExact(ACTOR);
        intensity = event.getIntensity(who);
        if (mode.equals("partial")) event.setIntensity(who, .5);
        if (mode.equals("exclude")) event.setIntensity(who, 0);
        if (mode.startsWith("peer")) {
            event.setIntensity(who, 0);
            var peer = Bukkit.getPlayerExact("PotionPeer");
            intensity = event.getIntensity(peer);
            if (mode.equals("peerveto")) event.setIntensity(peer, 0);
        }
        if (mode.startsWith("mob")) {
            event.setIntensity(who, 0);
            for (LivingEntity e : event.getAffectedEntities()) if (mob(e)) event.setIntensity(e, 1);
        }
    }

    @EventHandler public void linger(LingeringPotionSplashEvent event) {
        lingering++;
        order += "R";
        var cloud = event.getAreaEffectCloud();
        check(cloud.getSource() == event.getEntity().getShooter(), "cloudsource");
        check(cloud.getDuration() == 600 && cloud.getWaitTime() == 10 && cloud.getRadius() == 3f, "defaults");
        check(cloud.getBasePotionType() == event.getEntity().getPotionMeta().getBasePotionType(), "cloudtype");
        if (mode.equals("lingercancel")) event.setCancelled(true);
        if (mode.equals("persist")) cloud.setWaitTime(800);
        if (mode.equals("resize")) {
            cloud.setWaitTime(5);
            cloud.setReapplicationDelay(15);
            cloud.setRadius(2);
            cloud.setRadiusPerTick(0);
            cloud.setRadiusOnUse(-1);
            cloud.setDuration(100);
        }
        if (mode.equals("expire")) cloud.setDuration(18);
    }

    @EventHandler public void spawn(EntitySpawnEvent event) {
        if (event.getEntity() instanceof AreaEffectCloud) {
            spawned++;
            order += "C";
            if (mode.equals("spawncancel")) event.setCancelled(true);
        }
    }

    @EventHandler public void apply(AreaEffectCloudApplyEvent event) {
        applies++;
        if (applies <= 3) order += "A";
        if (mode.equals("applycancel")) event.setCancelled(true);
        if (mode.equals("filter")) event.getAffectedEntities().removeIf(PotionProbe::actor);
    }

    @EventHandler public void effect(EntityPotionEffectEvent event) {
        var next = event.getNewEffect();
        if (next == null || !actor(event.getEntity()) && !mob(event.getEntity()) &&
                !event.getEntity().getName().equals("PotionPeer")) return;
        effects++;
        cause = event.getCause().name();
        effect = next.getType().getKey().getKey();
        strength = next.getAmplifier();
        duration = next.getDuration();
        if (effects <= 3) order += "E";
        if (mode.equals("effectcancel") || mode.equals("mobeffectcancel")) event.setCancelled(true);
        if (mode.equals("reentrant") && strength == 0) {
            var replacement = new org.bukkit.potion.PotionEffect(PotionEffectType.SPEED, 500, 3);
            ((Player)event.getEntity()).addPotionEffect(replacement);
        }
    }

    @EventHandler public void change(EntityChangeBlockEvent event) {
        if (event.getEntity() instanceof ThrownPotion) {
            changes++;
            if (mode.equals("changeveto")) event.setCancelled(true);
        }
    }

    @EventHandler public void hurt(EntityDamageByEntityEvent event) {
        Entity attacker = event.getDamageSource().getDirectEntity();
        if (attacker instanceof ThrownPotion || attacker instanceof AreaEffectCloud) {
            damages++;
            direct = attacker.getType().name();
            victim = event.getEntity().getType().name();
            check(event.getCause() == EntityDamageEvent.DamageCause.MAGIC, "damagecause");
            if (mode.equals("damagecancel") || mode.equals("mobdamagecancel")) event.setCancelled(true);
        }
    }

    @EventHandler public void heal(EntityRegainHealthEvent event) {
        if (mob(event.getEntity())) {
            heals++;
            if (mode.equals("mobhealveto")) event.setCancelled(true);
        }
    }

    @EventHandler public void death(EntityDeathEvent event) {
        if (mob(event.getEntity())) {
            deaths++;
            check(event.getDamageSource().getDirectEntity() instanceof ThrownPotion, "lethalSource");
            check(actor(event.getDamageSource().getCausingEntity()) && actor(event.getEntity().getKiller()), "killer");
            check(event.getDroppedExp() > 0, "experience");
            event.getDrops().clear();
            event.getDrops().add(new ItemStack(Material.EMERALD, 2));
            event.setDroppedExp(7);
            if (mode.equals("mobdeathveto")) {
                event.setCancelled(true);
                event.setReviveHealth(4);
            }
        }
    }

    private String state(Player player) {
        var inv = player.getInventory();
        var one = inv.getItemInMainHand();
        var two = inv.getItemInOffHand();
        int flying = 0, clouds = 0;
        String entity = "-", uuid = "-", tag = "-";
        int life = -1, wait = -1, wire = 0, power = -1;
        float radius = 0;
        LivingEntity target = null;
        for (var e : player.getWorld().getEntities()) {
            if (mob(e) && Math.abs(e.getLocation().getY() - 152) < 3) target = (LivingEntity)e;
            if (e instanceof ThrownPotion bottle) {
                flying++;
                entity = e.getType().name();
                tag = String.valueOf(bottle.getPotionMeta().getBasePotionType());
            } else if (e instanceof AreaEffectCloud cloud) {
                clouds++;
                entity = e.getType().name();
                tag = String.valueOf(cloud.getBasePotionType());
                wait = cloud.getWaitTime();
                radius = cloud.getRadius();
            } else continue;
            wire = e.getEntityId();
            life = e.getTicksLived();
            uuid = e.getUniqueId().toString();
            check(Bukkit.getEntity(e.getUniqueId()) != null && e.isValid(), "lookup");
        }
        if (target != null) {
            var speed = target.getPotionEffect(PotionEffectType.SPEED);
            if (speed != null) {
                power = speed.getAmplifier();
                check(target.hasPotionEffect(PotionEffectType.SPEED) &&
                    target.getActivePotionEffects().stream().anyMatch(p -> p.getType() == PotionEffectType.SPEED
                        && p.getDuration() == speed.getDuration() && p.getAmplifier() == speed.getAmplifier()), "active");
            }
        }
        var peer = Bukkit.getPlayerExact("PotionPeer");
        var actorSpeed = player.getPotionEffect(PotionEffectType.SPEED);
        return "PT mode=" + mode + " clicks=" + clicks + " pp=" + playerLaunch + " launch=" + launched +
                " peerHits=" + peerHits + " peerHp=" + (peer == null ? -1 : peer.getHealth()) +
                " peerSpeed=" + duration(peer, PotionEffectType.SPEED) + " peerWeak=" + duration(peer, PotionEffectType.WEAKNESS) +
                " activeAmp=" + (actorSpeed == null ? -1 : actorSpeed.getAmplifier()) +
                " hit=" + hit + " hits=" + hits + " splash=" + splashes + " water=" + water + " linger=" + lingering +
                " spawn=" + spawned + " applies=" + applies + " drink=" + used + " effects=" + effects +
                " changes=" + changes + " damages=" + damages + " heals=" + heals + " deaths=" + deaths +
                " cause=" + cause + " effect=" + effect + " duration=" + duration + " amp=" + strength +
                " victim=" + victim + " direct=" + direct + " intensity=" + intensity + " order=" + (order.isEmpty() ? "-" : order) +
                " first=" + name(one) + " second=" + name(two) + " op=" + player.isOp() +
                " hp=" + player.getHealth() + " speed=" + duration(player, PotionEffectType.SPEED) +
                " strength=" + duration(player, PotionEffectType.STRENGTH) +
                " clouds=" + clouds + " flying=" + flying + " entity=" + entity + " uuid=" + uuid +
                " wire=" + wire + " tag=" + tag + " age=" + life + " wait=" + wait + " radius=" + radius +
                " fire=" + player.getWorld().getBlockAt(1,152,0).getType().name() +
                " mhp=" + (target == null ? -1 : target.getHealth()) + " mspeed=" + duration(target, PotionEffectType.SPEED) +
                " mregen=" + duration(target, PotionEffectType.REGENERATION) + " mamp=" + power +
                " errors=" + (errors.isEmpty() ? "-" : String.join(",", errors)) + " end";
    }

    @Override public boolean onCommand(CommandSender sender, Command cmd, String label, String[] args) {
        var player = Bukkit.getPlayerExact(ACTOR);
        if (player == null) {
            sender.sendMessage("PROBE ERROR: Missing player");
            return true;
        }
        try {
            switch (args[0]) {
                case "setup" -> setup(player, args);
                case "materials" -> {
                    reset("materials");
                    off = false;
                    var inventory = player.getInventory();
                    inventory.clear();
                    inventory.setHeldItemSlot(0);
                    inventory.setItem(0, new ItemStack(Material.GLASS_BOTTLE, 3));
                    inventory.setItem(3, new ItemStack(Material.NETHER_WART));
                    inventory.setItem(4, new ItemStack(Material.BLAZE_POWDER));
                    inventory.setItem(5, new ItemStack(Material.SUGAR));
                    inventory.setItem(6, new ItemStack(Material.GUNPOWDER));
                    inventory.setItem(7, new ItemStack(Material.DRAGON_BREATH));
                    inventory.setItem(8, new ItemStack(Material.BREWING_STAND));
                    player.updateInventory();
                }
                case "mode" -> reset(args[1]);
                case "ignite" -> player.getWorld().getBlockAt(1,152,0).setType(Material.FIRE, false);
                case "shatter" -> {
                    for (var e : player.getWorld().getEntities()) if (e instanceof ThrownPotion bottle) {
                        bottle.splash();
                        check(bottle.isDead() && !bottle.isValid(), "shattered");
                    }
                }
                case "release" -> {
                    for (var e : player.getWorld().getEntities()) {
                        if (e instanceof ThrownPotion bottle) bottle.setGravity(true);
                        if (e instanceof AreaEffectCloud cloud) cloud.setWaitTime(0);
                    }
                }
                case "state" -> {}
                default -> throw new IllegalArgumentException("Unknown operation");
            }
            sender.sendMessage(state(player));
        } catch (Throwable t) {
            t.printStackTrace();
            sender.sendMessage("PROBE ERROR " + t);
        }
        return true;
    }
}
