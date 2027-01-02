package com.mcchajian.rt.player;

import org.bukkit.damage.DamageSource;
import org.bukkit.damage.DamageType;
import org.bukkit.entity.Player;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityDamageEvent.DamageCause;

import com.mcchajian.rt.bukkit.BukkitBridge;
import com.mcchajian.rt.bukkit.McPlayer;
import com.mcchajian.rt.bukkit.GameRuleBindings;
import com.mcchajian.rt.bukkit.PlayerProtection;

/** Player damage entering outside the combat event ring. Called on the host tick thread. */
public final class PlayerDamage {
    private PlayerDamage() {}

    public static boolean command(Player player, DamageType type, double amount, boolean kill) {
        final var source = DamageSource.builder(type).build();
        if (player instanceof McPlayer live) return live.damageFromSource(amount, source, kill);
        final var event = prepare(player, source, amount);
        if (event == null) return false;
        if (kill) player.setHealth(Math.max(0.0, player.getHealth() - event.getFinalDamage()));
        else player.damage(event.getFinalDamage());
        player.setLastDamageCause(event);
        return !kill || player.getHealth() <= 0;
    }

    public static boolean allowed(DamageType type) {
        if (type == DamageType.GENERIC_KILL) return true;
        final var key = type.getKey();
        return !"minecraft".equals(key.getNamespace()) || GameRuleBindings.allowsDamage(key.getKey());
    }

    /** Shared Bukkit event for commands, environmental damage and plugin damage overloads. */
    public static PlayerProtection preparePlayer(McPlayer player, DamageSource source, double amount) {
        if (!(amount > 0) || !Double.isFinite(amount) || !(player.getHealth() > 0)) return null;
        final var plugins = BukkitBridge.pluginManager();
        if (plugins != null && !org.bukkit.Bukkit.isPrimaryThread()) {
            throw new IllegalStateException("Player damage must run on the primary thread");
        }
        if (!allowed(source.getDamageType())) return null;
        var resistance = player.getPotionEffect(org.bukkit.potion.PotionEffectType.RESISTANCE);
        var hit = new PlayerProtection(player, source, cause(source.getDamageType()), amount,
                resistance == null ? 0 : resistance.getAmplifier() + 1, false, 0, 0);
        if (plugins != null) plugins.call(hit.event());
        return hit.accept() ? hit : null;
    }

    public static PlayerProtection fromHost(McPlayer player, int typeId, double amount, int resistance,
                                             org.bukkit.entity.Entity attacker) {
        if (!(amount > 0) || !Double.isFinite(amount) || !(player.getHealth() > 0)) return null;
        var type = nativeType(typeId);
        if (!allowed(type)) return null;
        var builder = DamageSource.builder(type);
        if (attacker instanceof org.bukkit.entity.Projectile shot) {
            builder.withDirectEntity(shot);
            if (shot.getShooter() instanceof org.bukkit.entity.Entity owner) builder.withCausingEntity(owner);
        } else if (attacker != null) builder.withDirectEntity(attacker).withCausingEntity(attacker);
        return new PlayerProtection(player, builder.build(), cause(type), amount, resistance,
                false, 0, attacker == null ? 0 : 0.4);
    }

    public static EntityDamageEvent prepare(Player player, DamageSource source, double amount) {
        if (!(amount > 0) || !Double.isFinite(amount) || !(player.getHealth() > 0)) return null;
        final var plugins = BukkitBridge.pluginManager();
        if (plugins != null && !org.bukkit.Bukkit.isPrimaryThread()) {
            throw new IllegalStateException("Player damage must run on the primary thread");
        }
        if (!allowed(source.getDamageType())) return null;
        final var direct = source.getDirectEntity();
        final var damager = direct != null ? direct : source.getCausingEntity();
        final var cause = cause(source.getDamageType());
        final EntityDamageEvent event = damager == null
                ? new EntityDamageEvent(player, cause, source, amount)
                : new EntityDamageByEntityEvent(damager, player, cause, source, amount);
        if (plugins != null) plugins.call(event);
        double value = event.getFinalDamage();
        return !event.isCancelled() && value > 0 && Double.isFinite(value) ? event : null;
    }

    public static double environment(Player player, int typeId, double amount) {
        final var event = prepare(player, DamageSource.builder(nativeType(typeId)).build(), amount);
        if (event == null) return 0;
        player.setLastDamageCause(event);
        return event.getFinalDamage();
    }

    static DamageSource deathSource(Player victim, int damageType, double damage, Player killer) {
        final EntityDamageEvent previous = victim.getLastDamageCause();
        if (damageType < 0 && previous != null) return previous.getDamageSource();
        // Native callers pass the actual 774 damage type. A death without a damage
        // context (e.g. direct setHealth(0)) has no fabricated attacker or location.
        final DamageType type = nativeType(damageType);
        if (previous != null && previous.getDamageSource().getDamageType() == type) {
            return previous.getDamageSource();
        }
        final var source = DamageSource.builder(type);
        if (killer != null) source.withCausingEntity(killer).withDirectEntity(killer);
        final var resolved = source.build();
        if (damageType >= 0) {
            victim.setLastDamageCause(new EntityDamageEvent(victim, cause(type), resolved, damage));
        }
        return resolved;
    }

    private static DamageType nativeType(int damageType) {
        return switch (damageType) {
            case 0 -> DamageType.ARROW;
            case 44 -> DamageType.THROWN;
            case 3 -> DamageType.CAMPFIRE;
            case 5 -> DamageType.DRAGON_BREATH;
            case 6 -> DamageType.DROWN;
            case 9 -> DamageType.EXPLOSION;
            case 10 -> DamageType.FALL;
            case 14 -> DamageType.FIREBALL;
            case 17 -> DamageType.FREEZE;
            case 20 -> DamageType.HOT_FLOOR;
            case 21 -> DamageType.IN_FIRE;
            case 24 -> DamageType.LAVA;
            case 27 -> DamageType.MAGIC;
            case 28 -> DamageType.MOB_ATTACK;
            case 30 -> DamageType.MOB_PROJECTILE;
            case 31 -> DamageType.ON_FIRE;
            case 32 -> DamageType.OUT_OF_WORLD;
            case 34 -> DamageType.PLAYER_ATTACK;
            case 35 -> DamageType.PLAYER_EXPLOSION;
            case 40 -> DamageType.STARVE;
            case 46 -> DamageType.UNATTRIBUTED_FIREBALL;
            case 48 -> DamageType.WITHER;
            case 49 -> DamageType.WITHER_SKULL;
            default -> DamageType.GENERIC;
        };
    }

    private static DamageCause cause(DamageType type) {
        return switch (type.getKey().getKey()) {
            case "generic_kill" -> DamageCause.KILL;
            case "out_of_world" -> DamageCause.VOID;
            case "in_fire" -> DamageCause.FIRE;
            case "on_fire" -> DamageCause.FIRE_TICK;
            case "lightning_bolt" -> DamageCause.LIGHTNING;
            case "lava" -> DamageCause.LAVA;
            case "hot_floor" -> DamageCause.HOT_FLOOR;
            case "campfire" -> DamageCause.CAMPFIRE;
            case "in_wall" -> DamageCause.SUFFOCATION;
            case "cramming" -> DamageCause.CRAMMING;
            case "drown" -> DamageCause.DROWNING;
            case "starve" -> DamageCause.STARVATION;
            case "cactus", "sweet_berry_bush", "stalagmite" -> DamageCause.CONTACT;
            case "fall", "ender_pearl" -> DamageCause.FALL;
            case "fly_into_wall" -> DamageCause.FLY_INTO_WALL;
            case "magic", "indirect_magic" -> DamageCause.MAGIC;
            case "wither" -> DamageCause.WITHER;
            case "dragon_breath" -> DamageCause.DRAGON_BREATH;
            case "dry_out" -> DamageCause.DRYOUT;
            case "freeze" -> DamageCause.FREEZE;
            case "outside_border" -> DamageCause.WORLD_BORDER;
            case "sonic_boom" -> DamageCause.SONIC_BOOM;
            case "mob_attack", "mob_attack_no_aggro", "player_attack", "mace_smash",
                    "sting", "spear" -> DamageCause.ENTITY_ATTACK;
            case "arrow", "trident", "mob_projectile", "spit", "fireball", "thrown",
                    "unattributed_fireball", "wither_skull", "wind_charge" -> DamageCause.PROJECTILE;
            case "thorns" -> DamageCause.THORNS;
            case "explosion", "player_explosion", "fireworks" -> DamageCause.ENTITY_EXPLOSION;
            case "falling_anvil", "falling_block", "falling_stalactite" -> DamageCause.FALLING_BLOCK;
            case "bad_respawn_point" -> DamageCause.BLOCK_EXPLOSION;
            default -> DamageCause.CUSTOM;
        };
    }
}
