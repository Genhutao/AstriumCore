package com.mcchajian.rt.bukkit;

import com.mcchajian.rt.player.PlayerRegistry;
import org.bukkit.GameMode;
import org.bukkit.World;
import org.bukkit.damage.DamageSource;
import org.bukkit.damage.DamageType;
import org.bukkit.entity.EnderCrystal;
import org.bukkit.entity.EnderDragon;
import org.bukkit.entity.Entity;
import org.bukkit.event.entity.EnderDragonChangePhaseEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent.DamageCause;
import org.bukkit.event.entity.EntityRegainHealthEvent;
import org.bukkit.event.entity.ExplosionPrimeEvent;

/** Pre-commit callbacks. Native code retains ownership and revalidates the same IDs on return. */
public final class DragonEvents {
    private static final EnderDragon.Phase[] PHASES = EnderDragon.Phase.values();
    private static boolean changingPhase;
    private DragonEvents() {}

    public static EnderCrystal crystal(World level, int wire) {
        return level instanceof McWorld world && wire > 0 ? CrystalView.byId(world, wire) : null;
    }

    private static EnderDragon dragon(int wire) {
        var world = BukkitBridge.world(2);
        if (world == null || wire <= 0) return null;
        var dragon = world.dragonController().getEnderDragon();
        return dragon != null && dragon.getEntityId() == wire ? dragon : null;
    }

    /** Proposed teleport only. Native code rechecks both blocks and commits them together. */
    public static boolean egg(int actor, int dimension, int x, int y, int z,
                              int toX, int toY, int toZ, org.bukkit.inventory.EquipmentSlot hand,
                              org.bukkit.block.BlockFace face, boolean attack) {
        McWorld.requireEntityThread();
        var player = PlayerRegistry.get(actor);
        if (player == null || !(player.getWorld() instanceof McWorld world) || world.dimensionId() != dimension
                || !world.isChunkLoaded(x >> 4, z >> 4) || !world.isChunkLoaded(toX >> 4, toZ >> 4)) return false;
        var source = world.getBlockAt(x, y, z);
        var target = world.getBlockAt(toX, toY, toZ);
        var mode = player.getGameMode();
        if (mode == GameMode.SPECTATOR || (attack && mode != GameMode.SURVIVAL)
                || source.getType() != org.bukkit.Material.DRAGON_EGG || !target.getType().isAir()) return false;
        var inventory = PlayerProtection.inventory(player);
        var held = inventory.handSlot(hand);
        var eye = player.getEyeLocation();
        if (held == null || !PlayerBuckets.current(player, inventory, held, world, mode, eye)) return false;
        var border = world.getWorldBorder();
        var destination = new org.bukkit.Location(world, toX + .5, toY, toZ + .5);
        var plugins = BukkitBridge.pluginManager();
        if (plugins == null) return border.isInside(destination);
        var action = attack ? org.bukkit.event.block.Action.LEFT_CLICK_BLOCK : org.bukkit.event.block.Action.RIGHT_CLICK_BLOCK;
        var interact = new org.bukkit.event.player.PlayerInteractEvent(player, action,
                held.before() == null ? null : held.proposal(), source, face, hand);
        plugins.call(interact);
        if (interact.useInteractedBlock() == org.bukkit.event.Event.Result.DENY
                || !PlayerBuckets.current(player, inventory, held, world, mode, eye)
                || !border.isInside(destination)) return false;
        var movement = new org.bukkit.event.block.BlockFromToEvent(source, target);
        plugins.call(movement);
        return !movement.isCancelled() && border.isInside(destination)
                && PlayerBuckets.current(player, inventory, held, world, mode, eye);
    }

    private static boolean positive(double amount) {
        return amount > 0 && Double.isFinite(amount);
    }

    static long explosion(float radius, boolean fire) {
        return !Float.isFinite(radius) || radius < 0 ? -1L :
                Integer.toUnsignedLong(Float.floatToIntBits(radius)) | (fire ? 1L << 32 : 0L);
    }

    /** Negative denies the attack. Low word is the approved radius, bit 32 is incendiary. */
    public static long crystalHit(int dimension, int wire, int attacker, int projectile, double amount) {
        McWorld.requireEntityThread();
        if (dimension < 0 || dimension > 2 || !positive(amount)) return -1;
        var world = BukkitBridge.world(dimension);
        var crystal = crystal(world, wire);
        if (crystal == null || crystal.isInvulnerable()) return -1;
        var player = PlayerRegistry.get(attacker);
        if (player == null || !player.isOnline() || player.isDead() || player.getWorld() != world
                || player.getGameMode() == GameMode.SPECTATOR || PlayerTeleports.transferring(player)) return -1;
        Entity direct = player;
        if (projectile > 0) {
            var shot = ProjectileView.byId(projectile);
            if (shot == null || shot.getWorld() != world || shot.getShooter() != player) return -1;
            direct = shot;
        }
        var source = DamageSource.builder(projectile > 0 ? DamageType.ARROW : DamageType.PLAYER_ATTACK)
                .withDirectEntity(direct).withCausingEntity(player).build();
        var damage = new EntityDamageByEntityEvent(direct, crystal,
                projectile > 0 ? DamageCause.PROJECTILE : DamageCause.ENTITY_ATTACK, source, amount);
        var plugins = BukkitBridge.pluginManager();
        if (plugins != null) plugins.call(damage);
        if (damage.isCancelled() || !positive(damage.getFinalDamage()) || !crystal.isValid()
                || crystal.isInvulnerable() || !player.isOnline() || player.getWorld() != world
                || PlayerTeleports.transferring(player)) return -1;
        var prime = new ExplosionPrimeEvent(crystal, 6f, false);
        if (plugins != null) plugins.call(prime);
        if (prime.isCancelled() || !crystal.isValid() || crystal.isInvulnerable()) return -1;
        return explosion(prime.getRadius(), prime.getFire());
    }

    public static double heal(int wire, int healingCrystal, double amount) {
        if (!positive(amount)) return 0;
        var dragon = dragon(wire);
        if (dragon == null || dragon.isDead()) return 0;
        var crystal = crystal(dragon.getWorld(), healingCrystal);
        if (crystal == null) return 0;
        var event = new EntityRegainHealthEvent(dragon, amount, EntityRegainHealthEvent.RegainReason.ENDER_CRYSTAL);
        var plugins = BukkitBridge.pluginManager();
        if (plugins != null) plugins.call(event);
        if (event.isCancelled() || !positive(event.getAmount()) || !crystal.isValid() || !dragon.isValid()) return 0;
        return Math.min(event.getAmount(), Math.max(0, dragon.getMaxHealth() - dragon.getHealth()));
    }

    public static int phase(int wire, int from, int to) {
        McWorld.requireEntityThread();
        if (changingPhase || from < -1 || from >= PHASES.length || to < 0 || to >= PHASES.length) return -1;
        if (from == to) return to;
        var plugins = BukkitBridge.pluginManager();
        if (plugins == null || EnderDragonChangePhaseEvent.getHandlerList().getRegisteredListeners().length == 0) {
            return to;
        }
        var dragon = dragon(wire);
        if (dragon == null) return -1;
        changingPhase = true;
        try {
            var event = new EnderDragonChangePhaseEvent(dragon, from < 0 ? null : PHASES[from], PHASES[to]);
            plugins.call(event);
            return event.isCancelled() || !dragon.isValid() ? -1 : event.getNewPhase().ordinal();
        } finally {
            changingPhase = false;
        }
    }

    public static double crystalDamage(int wire, int crystalWire, int playerId, double amount) {
        if (!positive(amount)) return 0;
        var dragon = dragon(wire);
        if (dragon == null || dragon.isDead()) return 0;
        var crystal = crystal(dragon.getWorld(), crystalWire);
        if (crystal == null) return 0;
        var player = playerId > 0 ? PlayerRegistry.get(playerId) : null;
        if (player != null && player.getWorld() != dragon.getWorld()) player = null;
        var source = DamageSource.builder(player == null ? DamageType.EXPLOSION : DamageType.PLAYER_EXPLOSION)
                .withDirectEntity(crystal).withCausingEntity(player == null ? crystal : player).build();
        var event = new EntityDamageByEntityEvent(crystal, dragon, DamageCause.ENTITY_EXPLOSION, source, amount);
        var plugins = BukkitBridge.pluginManager();
        if (plugins != null) plugins.call(event);
        double damage = event.getFinalDamage();
        return event.isCancelled() || !positive(damage) || !dragon.isValid() ? 0 : damage;
    }
}
