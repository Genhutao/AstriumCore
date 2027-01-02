package com.mcchajian.rt.bukkit;

import com.mcchajian.rt.entity.CombatMob;
import com.mcchajian.rt.entity.MobViews;
import com.mcchajian.rt.entity.WireEntityUuid;
import com.mcchajian.rt.player.PlayerRegistry;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import org.bukkit.ExplosionResult;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.damage.DamageSource;
import org.bukkit.damage.DamageType;
import org.bukkit.entity.EnderDragon;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LargeFireball;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Fireball;
import org.bukkit.entity.WitherSkull;
import org.bukkit.entity.SmallFireball;
import org.bukkit.event.block.BlockIgniteEvent;
import org.bukkit.event.entity.EntityCombustByEntityEvent;
import org.bukkit.event.Event;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityDamageEvent.DamageCause;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.entity.ExplosionPrimeEvent;
import org.bukkit.event.entity.ProjectileHitEvent;
import org.bukkit.event.entity.ProjectileLaunchEvent;

/** Host callbacks use registered entity IDs. No motion, health or block changes are applied twice. */
public final class FireballEvents {
    private FireballEvents() {}

    private static McWorld level(int dimension) {
        McWorld.requireEntityThread();
        return dimension >= 0 && dimension <= 2 ? BukkitBridge.world(dimension) : null;
    }

    public static Fireball source(World world, int wire) {
        return projectile(world, wire) instanceof Fireball fire ? fire : null;
    }

    public static org.bukkit.entity.Projectile projectile(World world, int wire) {
        return world instanceof McWorld level && wire > 0 ? FireballView.byId(level, wire) : null;
    }

    private static void call(Event event) {
        var plugins = BukkitBridge.pluginManager();
        if (plugins != null) plugins.call(event);
    }

    public static boolean launch(int dimension, int wire) {
        var shot = projectile(level(dimension), wire);
        if (shot == null) return false;
        var event = new ProjectileLaunchEvent(shot);
        call(event);
        return !event.isCancelled() && shot.isValid();
    }

    public static boolean hit(int dimension, int wire, int target, int x, int y, int z, BlockFace face) {
        var world = level(dimension);
        var shot = projectile(world, wire);
        if (shot == null || target < 0) return false;
        Entity victim = null;
        Block block = null;
        if (target == 0) {
            if (!world.isChunkLoaded(x >> 4, z >> 4)) return false;
            block = world.getBlockAt(x, y, z);
        } else {
            victim = PlayerRegistry.get(target);
            if (victim == null) victim = MobViews.byWire(world, target);
            if (victim == null) victim = CrystalView.byId(world, target);
            if (victim == null || victim.getWorld() != world || !victim.isValid()) return false;
        }
        var event = new ProjectileHitEvent(shot, victim, block, block == null ? null : face);
        call(event);
        return !event.isCancelled() && shot.isValid();
    }

    public static long prime(int dimension, int wire) {
        var shot = source(level(dimension), wire);
        if (!(shot instanceof LargeFireball || shot instanceof WitherSkull)) return -1;
        var event = new ExplosionPrimeEvent(shot);
        call(event);
        return event.isCancelled() || !shot.isValid() ? -1 :
                DragonEvents.explosion(event.getRadius(), event.getFire());
    }

    /** A vetoed, shielded or lethal contact never reaches this stage. */
    public static void witherEffect(int dimension, int wire, int target, int ticks) {
        var world = level(dimension);
        if (world == null || !(source(world, wire) instanceof WitherSkull skull) ||
                target <= 0 || (ticks != 200 && ticks != 800)) return;
        LivingEntity victim = PlayerRegistry.get(target);
        if (victim == null) victim = MobViews.byWire(world, target);
        if (victim == null || !victim.isValid() || victim.isDead() || victim.getWorld() != world) return;
        var next = new org.bukkit.potion.PotionEffect(org.bukkit.potion.PotionEffectType.WITHER, ticks, 1);
        var current = victim.getPotionEffect(next.getType());
        if (current != null && (current.getAmplifier() > 1 ||
                current.getAmplifier() == 1 && !current.isShorterThan(next))) return;
        com.mcchajian.rt.entity.MobPotionEffects.give(victim, next,
                org.bukkit.event.entity.EntityPotionEffectEvent.Cause.ATTACK);
    }

    public static void levitate(int dimension, int wire, int target) {
        var world = level(dimension);
        if (world == null || target <= 0 ||
                !(projectile(world, wire) instanceof org.bukkit.entity.ShulkerBullet)) return;
        LivingEntity victim = PlayerRegistry.get(target);
        if (victim == null) victim = MobViews.byWire(world, target);
        if (victim == null || !victim.isValid() || victim.isDead() || victim.getWorld() != world) return;
        var next = new org.bukkit.potion.PotionEffect(org.bukkit.potion.PotionEffectType.LEVITATION, 200, 0);
        var current = victim.getPotionEffect(next.getType());
        if (current != null && (current.getAmplifier() > 0 || !current.isShorterThan(next))) return;
        com.mcchajian.rt.entity.MobPotionEffects.give(victim, next,
                org.bukkit.event.entity.EntityPotionEffectEvent.Cause.ATTACK);
    }

    private static boolean canDeflect(McPlayer player, McWorld world) {
        return player != null && player.isOnline() && !player.isDead() && player.getWorld() == world &&
                player.getGameMode() != GameMode.SPECTATOR && !PlayerTeleports.transferring(player);
    }

    public static boolean deflect(int dimension, int wire, int actor) {
        var world = level(dimension);
        var player = PlayerRegistry.get(actor);
        if (!canDeflect(player, world)) return false;
        var shot = projectile(world, wire);
        if (!(shot instanceof LargeFireball || shot instanceof org.bukkit.entity.ShulkerBullet)) return false;
        var source = DamageSource.builder(DamageType.PLAYER_ATTACK)
                .withDirectEntity(player).withCausingEntity(player).build();
        var event = new EntityDamageByEntityEvent(player, shot, DamageCause.ENTITY_ATTACK, source, 1.);
        call(event);
        return !event.isCancelled() && event.getFinalDamage() > 0 && Double.isFinite(event.getFinalDamage()) &&
                shot.isValid() && canDeflect(player, world);
    }

    // The host settles one victim at a time, including any lethal callback, on the world thread.
    // Keep a single resolved hit, never an unbounded map of non-lethal attacks.
    private record Strike(int dimension, int wire, int mob, int type, EntityDamageEvent event) {}
    private record Pending(int dimension, int wire, int mob, MobDeath death) {}
    private static Strike lastStrike;
    private static Pending pending;

    /** Death and publication are synchronous. Do not retain cancelled or non-lethal hits into a new tick. */
    public static void reset() {
        lastStrike = null;
        pending = null;
    }

    /** Direct contact and the subsequent blast are distinct damage transactions. */
    public static double damage(int dimension, int wire, int mob, int type, double amount) {
        McWorld.requireEntityThread();
        lastStrike = null;
        if (mob <= 0 || !(amount > 0) || !Float.isFinite((float) amount)) return -1;
        // Host code 127 distinguishes instant/command magic from poison.
        // The two have the same registry damage type but different Bukkit causes.
        boolean environmental = type == 6 || type == 27 || type == 31 || type == 48 || type == 127;
        if (environmental ? wire != 0 : wire <= 0) return -1;
        var damageType = switch (type) {
            case 0 -> DamageType.ARROW;
            case 6 -> DamageType.DROWN;
            case 23 -> DamageType.INDIRECT_MAGIC;
            case 27, 127 -> DamageType.MAGIC;
            case 48 -> DamageType.WITHER;
            case 49 -> DamageType.WITHER_SKULL;
            case 30 -> DamageType.MOB_PROJECTILE;
            case 31 -> DamageType.ON_FIRE;
            case 14 -> DamageType.FIREBALL;
            case 46 -> DamageType.UNATTRIBUTED_FIREBALL;
            case 9 -> DamageType.EXPLOSION;
            case 35 -> DamageType.PLAYER_EXPLOSION;
            default -> null;
        };
        if (damageType == null) return -1;
        var world = level(dimension);
        if (world == null) return -1;
        Entity direct = type == 0 ? SkeletonArrows.source(world, wire) :
                type == 23 ? PotionImpacts.source(world, wire) : projectile(world, wire);
        if (direct == null && (type == 9 || type == 35)) direct = DragonEvents.crystal(world, wire);
        if (direct == null && type == 9) direct = CreeperActions.source(world, wire);
        if (direct == null && type == 9) direct = explosionSource(world, wire, 11);
        if (direct == null && !environmental) return -1;
        var victim = MobViews.byWire(world, mob);
        if (victim == null || victim.isDead() || (type == 31 || direct instanceof SmallFireball) &&
                (CombatMob.fireImmune(victim.getType()) ||
                        victim.hasPotionEffect(org.bukkit.potion.PotionEffectType.FIRE_RESISTANCE))) return -1;
        var builder = DamageSource.builder(damageType);
        if (direct != null) builder.withDirectEntity(direct);
        if (direct instanceof org.bukkit.entity.Projectile shot) {
            if (shot instanceof SmallFireball && (type == 9 || type == 35)) return -1;
            if (shot.getShooter() instanceof Entity owner) builder.withCausingEntity(owner);
        } else if (direct instanceof org.bukkit.entity.AreaEffectCloud cloud) {
            if (cloud.getSource() instanceof Entity owner) builder.withCausingEntity(owner);
        } else if (direct != null) builder.withCausingEntity(direct);
        var cause = switch (type) {
            case 6 -> DamageCause.DROWNING;
            case 23, 127 -> DamageCause.MAGIC;
            case 48 -> DamageCause.WITHER;
            case 27 -> DamageCause.POISON;
            case 31 -> DamageCause.FIRE_TICK;
            case 9, 35 -> DamageCause.ENTITY_EXPLOSION;
            default -> DamageCause.PROJECTILE;
        };
        var strike = new PlayerProtection(victim, builder.build(), cause, amount, 0, false, 0, 0);
        call(strike.event());
        if (!strike.accept() || direct != null && !direct.isValid() || !victim.isValid() || victim.isDead()) return -1;
        lastStrike = new Strike(dimension, wire, mob, type, strike.event());
        return strike.event().getFinalDamage();
    }

    public static byte[] death(int dimension, int wire, int mob, int type, int lootContext, boolean loot,
                               boolean hostile, boolean xpCapacity, int[] fallback) {
        McWorld.requireEntityThread();
        var hit = lastStrike;
        if (hit == null || hit.dimension != dimension || hit.wire != wire || hit.mob != mob || hit.type != type ||
                pending != null) return null;
        lastStrike = null;
        var death = new MobDeath(hit.event, dimension, lootContext, loot, hostile, xpCapacity, fallback);
        pending = new Pending(dimension, wire, mob, death);
        return death.resolution();
    }

    public static boolean applied(int dimension, int wire, int mob, boolean committed) {
        McWorld.requireEntityThread();
        var delivery = pending;
        if (delivery == null || delivery.dimension != dimension || delivery.wire != wire || delivery.mob != mob)
            return false;
        pending = null;
        if (!committed) return false;
        delivery.death.publish();
        return true;
    }

    static int fireTicks(float seconds) {
        if (!(seconds > 0) || !Float.isFinite(seconds)) return 0;
        return Math.min(1_000_000, Math.round(seconds * 20f));
    }

    /** The host calls this only for a surviving target after a non-zero, accepted hit. */
    public static int combust(int dimension, int wire, int target, int ticks) {
        var world = level(dimension);
        if (world == null || wire <= 0 || target <= 0 || ticks <= 0) return 0;
        Entity shot = source(world, wire);
        if (shot == null) shot = SkeletonArrows.source(world, wire);
        if (!burning(shot)) return 0;
        LivingEntity victim = PlayerRegistry.get(target);
        if (victim == null) victim = MobViews.byWire(world, target);
        if (!burnable(world, victim)) return 0;
        var event = new EntityCombustByEntityEvent(shot, victim, ticks / 20f);
        call(event);
        return event.isCancelled() || !shot.isValid() || !burning(shot) || !burnable(world, victim)
                ? 0 : fireTicks(event.getDuration());
    }

    private static boolean burning(Entity shot) {
        return shot instanceof Fireball fireball ? fireball.isIncendiary() :
                shot instanceof org.bukkit.entity.Arrow && shot.getFireTicks() > 0;
    }

    private static boolean burnable(McWorld world, LivingEntity target) {
        return target != null && target.getWorld() == world && target.isValid() && !target.isDead() &&
                !CombatMob.fireImmune(target.getType()) &&
                (!(target instanceof McPlayer player) || (player.isOnline() && !PlayerTeleports.transferring(player) &&
                        player.getGameMode() != GameMode.CREATIVE && player.getGameMode() != GameMode.SPECTATOR));
    }

    private static Entity explosionSource(McWorld world, int wire, int kind) {
        if (wire <= 0 || world == null) return null;
        return switch (kind) {
            case 0 -> CrystalView.byId(world, wire);
            case 1 -> FireballView.byId(world, wire) instanceof LargeFireball large ? large : null;
            case 12 -> FireballView.byId(world, wire) instanceof WitherSkull skull ? skull : null;
            case 2 -> MobViews.byUuid(world, WireEntityUuid.MOB.encode(wire)) instanceof EnderDragon dragon
                    ? dragon : null;
            case 4 -> CreeperActions.source(world, wire);
            case 11 -> MobViews.byWire(world, wire) instanceof org.bukkit.entity.Wither wither ? wither : null;
            default -> null;
        };
    }

    /** Post-blast fire is a separate proposal for each candidate, after entity damage and block removal. */
    public static boolean ignite(int dimension, int wire, int kind, int x, int y, int z) {
        var world = level(dimension);
        if (world == null || wire <= 0 || kind < 0 || kind > 4 && kind != 11 && kind != 12) return false;
        if (kind != 3 && BlockIgniteEvent.getHandlerList().getRegisteredListeners().length == 0) return true;
        Entity source;
        if (kind == 3) {
            if (!(source(world, wire) instanceof SmallFireball shot) || !shot.isIncendiary()) return false;
            source = shot;
        } else source = explosionSource(world, wire, kind);
        if (source == null || !world.isChunkLoaded(x >> 4, z >> 4)) return false;
        var target = world.getBlockAt(x, y, z);
        if (!target.isEmpty()) return false;
        var cause = kind == 3 ? BlockIgniteEvent.IgniteCause.FIREBALL : BlockIgniteEvent.IgniteCause.EXPLOSION;
        var event = new BlockIgniteEvent(target, cause, source);
        call(event);
        return !event.isCancelled() && source.isValid() && target.isEmpty() &&
                (!(source instanceof SmallFireball shot) || shot.isIncendiary());
    }

    /** The return value is a subset of the original indices, never arbitrary plugin-provided addresses. */
    public static int[] blocks(int dimension, int wire, int kind, double x, double y, double z, float yield,
                               int[] xyz) {
        if (wire <= 0 || xyz == null || xyz.length % 3 != 0 || xyz.length > 3 * 65536 ||
                !Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z) ||
                !Float.isFinite(yield) || yield < 0 || kind < 0 || kind > 4 && kind != 11 && kind != 12 || kind == 3) return null;
        var world = level(dimension);
        if (world == null) return null;
        if (EntityExplodeEvent.getHandlerList().getRegisteredListeners().length == 0) {
            int[] all = new int[1 + xyz.length / 3];
            all[0] = Float.floatToRawIntBits(yield);
            for (int i = 1; i < all.length; i++) all[i] = i - 1;
            return all;
        }
        Entity source = explosionSource(world, wire, kind);
        if (source == null) return null;
        var blocks = new ArrayList<Block>(xyz.length / 3);
        for (int i = 0; i < xyz.length; i += 3) {
            blocks.add(world.getBlockAt(xyz[i], xyz[i+1], xyz[i+2]));
        }
        var event = new EntityExplodeEvent(source, new Location(world, x, y, z), blocks, yield,
                kind == 2 ? ExplosionResult.DESTROY : ExplosionResult.DESTROY_WITH_DECAY);
        call(event);
        return event.isCancelled() ? null : approved(world, xyz, event.blockList(), event.getYield());
    }

    static int[] approved(World world, int[] xyz, List<Block> retained, float yield) {
        if (!Float.isFinite(yield) || yield < 0) return null;
        int count = xyz.length / 3;
        int[] result = new int[1 + Math.min(count, retained.size())];
        result[0] = Float.floatToRawIntBits(yield);
        if (result.length == 1) return result;
        var candidates = HashMap.<Long, Integer>newHashMap(count);
        for (int i = 0; i < xyz.length; i += 3) {
            candidates.putIfAbsent(Block.getBlockKey(xyz[i], xyz[i+1], xyz[i+2]), i / 3);
        }
        int out = 1;
        for (Block block : retained) {
            if (block == null || block.getWorld() != world) continue;
            int x = block.getX(), y = block.getY(), z = block.getZ();
            long key = Block.getBlockKey(x, y, z);
            Integer index = candidates.get(key);
            if (index == null || xyz[3*index] != x || xyz[3*index+1] != y || xyz[3*index+2] != z) continue;
            candidates.remove(key);
            result[out++] = index;
        }
        return out == result.length ? result : Arrays.copyOf(result, out);
    }
}
