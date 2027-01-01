package com.mcchajian.rt.bukkit;

import com.destroystokyo.paper.event.player.PlayerLaunchProjectileEvent;
import com.mcchajian.rt.inventory.PlayerInventoryImpl.CombatItem;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Consumer;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Sound;
import org.bukkit.SoundCategory;
import org.bukkit.entity.EnderPearl;
import org.bukkit.entity.Egg;
import org.bukkit.entity.Snowball;
import org.bukkit.entity.ThrownExpBottle;
import org.bukkit.entity.Projectile;
import org.bukkit.inventory.ItemStack;
import org.bukkit.util.Vector;

/** The item debit and publication are a single hand-checked transaction. */
enum PlayerThrowables {
    PEARL(Material.ENDER_PEARL, EnderPearl.class, ProjectileView.PEARL, Sound.ENTITY_ENDER_PEARL_THROW, 20),
    EXPERIENCE(Material.EXPERIENCE_BOTTLE, ThrownExpBottle.class, ProjectileView.BOTTLE,
            Sound.ENTITY_EXPERIENCE_BOTTLE_THROW, 0),
    SPLASH(Material.SPLASH_POTION, org.bukkit.entity.SplashPotion.class, ProjectileView.POTION,
            Sound.ENTITY_SPLASH_POTION_THROW, 0),
    LINGERING(Material.LINGERING_POTION, org.bukkit.entity.LingeringPotion.class, ProjectileView.POTION,
            Sound.ENTITY_LINGERING_POTION_THROW, 0),
    SNOWBALL(Material.SNOWBALL, Snowball.class, ProjectileView.SNOWBALL, Sound.ENTITY_SNOWBALL_THROW, 0),
    EGG(Material.EGG, Egg.class, ProjectileView.EGG, Sound.ENTITY_EGG_THROW, 0),
    BLUE_EGG(Material.BLUE_EGG, Egg.class, ProjectileView.EGG | ProjectileView.COLD, Sound.ENTITY_EGG_THROW, 0),
    BROWN_EGG(Material.BROWN_EGG, Egg.class, ProjectileView.EGG | ProjectileView.WARM, Sound.ENTITY_EGG_THROW, 0);

    private final Material material;
    private final Class<? extends Projectile> type;
    private final int flag;
    private final Sound sound;
    private final int cooldown;

    PlayerThrowables(Material material, Class<? extends Projectile> type, int flag, Sound sound, int cooldown) {
        this.material = material;
        this.type = type;
        this.flag = flag;
        this.sound = sound;
        this.cooldown = cooldown;
    }

    static PlayerThrowables forItem(Material material) {
        if (material == Material.ENDER_PEARL) return PEARL;
        if (material == Material.EXPERIENCE_BOTTLE) return EXPERIENCE;
        if (material == Material.SPLASH_POTION) return SPLASH;
        if (material == Material.LINGERING_POTION) return LINGERING;
        if (material == Material.SNOWBALL) return SNOWBALL;
        if (material == Material.EGG) return EGG;
        if (material == Material.BLUE_EGG) return BLUE_EGG;
        if (material == Material.BROWN_EGG) return BROWN_EGG;
        return null;
    }

    static PlayerThrowables forType(Class<?> type) {
        if (type == PEARL.type) return PEARL;
        if (type == EXPERIENCE.type) return EXPERIENCE;
        if (type == SPLASH.type || type == org.bukkit.entity.ThrownPotion.class) return SPLASH;
        if (type == LINGERING.type) return LINGERING;
        if (type == SNOWBALL.type) return SNOWBALL;
        if (type == EGG.type) return EGG;
        return null;
    }

    private static double spread(ThreadLocalRandom random) {
        return (random.nextDouble() - random.nextDouble()) * .0172275;
    }

    private Vector flight(Location origin) {
        var direction = origin.getDirection();
        if (this == PEARL) return direction.multiply(1.5);
        // All glass projectiles use the -20 degree vertical offset.
        boolean potion = this == SPLASH || this == LINGERING;
        if (this == EXPERIENCE || potion) direction.setY(-Math.sin(Math.toRadians(origin.getPitch() - 20.0))).normalize();
        var random = ThreadLocalRandom.current();
        return direction.add(new Vector(spread(random), spread(random), spread(random))).multiply(potion ? .5 : this == EXPERIENCE ? .7 : 1.5);
    }

    private ProjectileView reserve(McPlayer owner, Location at, Vector speed, ItemStack item) {
        return this == SPLASH || this == LINGERING
                ? ProjectileView.reservePotion(owner, at, speed, item == null ? new ItemStack(material) : item)
                : ProjectileView.reserve(owner, at, speed, null, 0, flag, 0);
    }

    private static boolean ready(McPlayer owner, McWorld world, GameMode mode) {
        return PlayerArrows.ready(owner, world, mode) && !owner.isDead() && !owner.isSleeping();
    }

    boolean use(McPlayer owner, CombatItem item, float yaw, float pitch) {
        var mode = owner.getGameMode();
        if (!(owner.getWorld() instanceof McWorld world) || !ready(owner, world, mode)) return false;
        var origin = owner.getEyeLocation().subtract(0, .1, 0);
        if (Float.isFinite(yaw) && Float.isFinite(pitch)) {
            origin.setYaw(yaw);
            origin.setPitch(pitch);
        }
        var inventory = PlayerProtection.inventory(owner);
        var plugins = BukkitBridge.pluginManager();
        try (var ticket = reserve(owner, origin, flight(origin), item.before())) {
            if (ticket == null) return false;
            var projectile = ticket.handle();
            var event = new PlayerLaunchProjectileEvent(owner, item.before().clone(), projectile);
            if (plugins != null) plugins.call(event);
            if (event.isCancelled() || projectile.isDead() || !ready(owner, world, mode)
                    || !inventory.matchesEquipment(item) || !PlayerArrows.launchAllowed(projectile)) return false;
            boolean consume = mode != GameMode.CREATIVE && event.shouldConsume();
            if (!ready(owner, world, mode) || owner.hasCooldown(material) ||
                    !inventory.commitThrow(item, consume, ticket::publish)) return false;
            if (cooldown > 0) owner.setCooldown(material, cooldown);
            float tone = this == PEARL ? .4f : .4f / (.8f + .4f * ThreadLocalRandom.current().nextFloat());
            world.playSound(origin, sound, SoundCategory.NEUTRAL, .5f, tone);
            return true;
        } finally {
            if (owner.isOnline()) owner.updateInventory();
        }
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    Projectile api(McPlayer owner, Vector velocity, Consumer setup) {
        var mode = owner.getGameMode();
        if (!(owner.getWorld() instanceof McWorld world) || !ready(owner, world, mode)) return null;
        var start = owner.getEyeLocation().subtract(0, .1, 0);
        if (velocity == null) velocity = flight(start);
        try (var ticket = reserve(owner, start, velocity, null)) {
            if (ticket == null) return null;
            var projectile = ticket.handle();
            if (setup != null) setup.accept(projectile);
            return !projectile.isDead() && PlayerArrows.launchAllowed(projectile) &&
                    ready(owner, world, mode) && ticket.publish() ? projectile : null;
        }
    }
}
