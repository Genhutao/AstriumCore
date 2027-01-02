package com.mcchajian.rt.entity;

import com.mcchajian.rt.NativeBridge;
import com.mcchajian.rt.bukkit.BukkitBridge;
import com.mcchajian.rt.bukkit.McWorld;
import io.papermc.paper.event.entity.EntityEffectTickEvent;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Collection;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Objects;
import org.bukkit.Tag;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.entity.EntityPotionEffectEvent;
import org.bukkit.event.entity.EntityPotionEffectEvent.Action;
import org.bukkit.event.entity.EntityPotionEffectEvent.Cause;
import org.bukkit.event.entity.EntityRegainHealthEvent;
import org.bukkit.event.entity.EntityRegainHealthEvent.RegainReason;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;

/** Host-thread effect transitions. The mob pool owns both the clock and persistence. */
public final class MobPotionEffects {
    private MobPotionEffects() {}

    private static final PotionEffectType[] TYPES = PotionEffectType.values();
    private static final IdentityHashMap<PotionEffectType, Integer> IDS = new IdentityHashMap<>();
    static {
        for (int i = 0; i < TYPES.length; i++) IDS.put(TYPES[i], i);
    }
    // Bit 43 marks an expired effect retained by a cancellation. Only the
    // expiration path may restore one of these zero-duration rows.
    private static final long DEFERRED = 1L << 43;
    private static boolean available = true;

    static boolean available() {
        return available;
    }

    private static boolean supported(int id) {
        return switch (id) {
            case 0, 1, 4, 5, 6, 7, 9, 10, 11, 12, 13, 15, 17, 18, 19, 23, 24, 25, 27, 35, 36, 37, 38 -> true;
            default -> false;
        };
    }

    static long pack(PotionEffect effect) {
        if (effect == null) return 0;
        int id = IDS.getOrDefault(effect.getType(), -1);
        if (!supported(id) || effect.getHiddenPotionEffect() != null ||
                (effect.getDuration() < 1 && !effect.isInfinite()) ||
                effect.getAmplifier() < 0 || effect.getAmplifier() > 255) return -1;
        int flags = (effect.isAmbient() ? 1 : 0) | (effect.hasParticles() ? 2 : 0) | (effect.hasIcon() ? 4 : 0);
        return ((long) id << 48) | ((long) flags << 40) | ((long) effect.getAmplifier() << 32)
                | Integer.toUnsignedLong(effect.getDuration());
    }

    private static long stored(PotionEffect effect) {
        if (effect == null || effect.getDuration() != 0) return pack(effect);
        long bits = pack(effect.withDuration(1));
        return bits < 0 ? -1 : (bits & ~1L) | DEFERRED;
    }

    static PotionEffect unpack(long row) {
        int id = (int)(row >>> 48);
        int flags = (int)(row >>> 40) & 255;
        if (row == 0 || !supported(id) || id >= TYPES.length || flags > 15 ||
                ((row & DEFERRED) != 0) != ((int)row == 0) || (int)row < PotionEffect.INFINITE_DURATION) return null;
        return new PotionEffect(TYPES[id], (int)row, (int)(row >>> 32) & 255,
                (flags & 1) != 0, (flags & 2) != 0, (flags & 4) != 0);
    }

    static PotionEffect get(McWorld world, int wire, PotionEffectType type) {
        MobViews.requirePrimary();
        int id = IDS.getOrDefault(type, -1);
        if (!supported(id)) return null;
        try {
            return unpack(NativeBridge.mobPotionState(world.dimensionId(), wire, id));
        } catch (UnsatisfiedLinkError olderHost) {
            available = false;
            return null;
        }
    }

    static List<PotionEffect> all(McWorld world, int wire) {
        MobViews.requirePrimary();
        try {
            long[] rows = NativeBridge.mobPotionStates(world.dimensionId(), wire);
            if (rows == null) return List.of();
            var effects = new ArrayList<PotionEffect>(rows.length);
            for (long row : rows) {
                PotionEffect effect = unpack(row);
                if (effect != null) effects.add(effect);
            }
            return List.copyOf(effects);
        } catch (UnsatisfiedLinkError olderHost) {
            available = false;
            return List.of();
        }
    }

    private static void call(Event event) {
        var manager = BukkitBridge.pluginManager();
        if (manager != null) manager.call(event);
    }

    private static boolean live(LivingEntity target) {
        return target != null && target.getType() != EntityType.ENDER_DRAGON &&
                Proxy.isProxyClass(target.getClass()) && Proxy.getInvocationHandler(target) instanceof CombatMob &&
                target.getWorld() instanceof McWorld && !target.isDead() && target.isValid();
    }

    static boolean addAll(LivingEntity target, Collection<?> requested) {
        boolean all = true;
        for (Object raw : List.copyOf(requested)) {
            if (!(raw instanceof PotionEffect effect)) throw new IllegalArgumentException("Expected a potion effect");
            all &= give(target, effect, Cause.PLUGIN);
        }
        return all;
    }

    public static boolean give(LivingEntity target, PotionEffect next, Cause cause) {
        return give(target, next, cause, null);
    }

    /** A block-sourced effect must still be applicable after plugin callbacks. */
    public static boolean give(LivingEntity target, PotionEffect next, Cause cause,
                               java.util.function.BooleanSupplier stillApplicable) {
        Objects.requireNonNull(next, "effect");
        var type = Objects.requireNonNull(next.getType(), "effect type");
        if (target instanceof Player player) {
            if (EntityPotionEffectEvent.getHandlerList().getRegisteredListeners().length == 0)
                return (stillApplicable == null || stillApplicable.getAsBoolean()) && player.addPotionEffect(next, true);
        } else {
            if (!live(target) || pack(next) < 0) return false;
            if ((type == PotionEffectType.POISON || type == PotionEffectType.REGENERATION)
                    && Tag.ENTITY_TYPES_IGNORES_POISON_AND_REGEN.isTagged(target.getType())) return false;
            if (type == PotionEffectType.WITHER && (target.getType() == EntityType.WITHER_SKELETON ||
                    target.getType() == EntityType.WITHER)) return false;
            if (type == PotionEffectType.INFESTED && Tag.ENTITY_TYPES_IMMUNE_TO_INFESTED.isTagged(target.getType()) ||
                    type == PotionEffectType.OOZING && Tag.ENTITY_TYPES_IMMUNE_TO_OOZING.isTagged(target.getType())) return false;
        }
        var current = target.getPotionEffect(type);
        // Keep the player command's force=true behavior independent of
        // whether an unrelated plugin happens to register a listener.
        boolean upgrade = target instanceof Player || current == null || next.getAmplifier() > current.getAmplifier() ||
                (next.getAmplifier() == current.getAmplifier() && (current.isShorterThan(next) ||
                current.getDuration() == next.getDuration() && !current.equals(next)));
        var event = new EntityPotionEffectEvent(target, current, next, cause,
                current == null ? Action.ADDED : Action.CHANGED, upgrade);
        call(event);
        if (event.isCancelled() || (current != null && !event.isOverride()) ||
                stillApplicable != null && !stillApplicable.getAsBoolean()) return false;
        if (target instanceof Player player) {
            return player.isOnline() && Objects.equals(current, player.getPotionEffect(type)) &&
                    player.addPotionEffect(next, true);
        }
        return update(target, type, current, next);
    }

    public static boolean clear(LivingEntity target, PotionEffectType type, Cause cause) {
        if (target instanceof Player player) {
            if (EntityPotionEffectEvent.getHandlerList().getRegisteredListeners().length == 0) {
                if (type == null) return player.clearActivePotionEffects();
                if (!player.hasPotionEffect(type)) return false;
                player.removePotionEffect(type);
                return true;
            }
        } else if (!live(target)) return false;
        if (type != null) {
            var previous = target.getPotionEffect(type);
            return previous != null && remove(target, previous, cause, Action.REMOVED);
        }
        boolean changed = false;
        for (var previous : List.copyOf(target.getActivePotionEffects())) {
            if (previous.equals(target.getPotionEffect(previous.getType())))
                changed |= remove(target, previous, cause, Action.CLEARED);
        }
        return changed;
    }

    private static boolean remove(LivingEntity target, PotionEffect previous, Cause cause, Action action) {
        var event = new EntityPotionEffectEvent(target, previous, null, cause, action, false);
        call(event);
        if (event.isCancelled()) return false;
        var type = previous.getType();
        if (target instanceof Player player) {
            if (!player.isOnline() || !previous.equals(player.getPotionEffect(type))) return false;
            player.removePotionEffect(type);
            return true;
        }
        return update(target, type, previous, null);
    }

    private static boolean update(LivingEntity target, PotionEffectType type, PotionEffect previous, PotionEffect next) {
        if (!available || !live(target)) return false;
        long expected = stored(previous), value = stored(next);
        if (expected < 0 || value < 0) return false;
        int dimension = ((McWorld)target.getWorld()).dimensionId();
        return NativeBridge.updateMobPotion(dimension, target.getEntityId(), IDS.getOrDefault(type, -1), expected, value);
    }

    private static LivingEntity find(int dimension, int wire) {
        MobViews.requirePrimary();
        if (dimension < 0 || dimension > 2 || wire < 1) return null;
        return MobViews.byUuid(BukkitBridge.world(dimension), WireEntityUuid.MOB.encode(wire));
    }

    /** Positive values heal, negative values are damage before protection and event adjustment. */
    public static double tick(int dimension, int wire, long row) {
        var effect = unpack(row);
        if (effect == null) return 0;
        var target = find(dimension, wire);
        if (!live(target)) return 0;
        var type = effect.getType();
        if (EntityEffectTickEvent.getHandlerList().getRegisteredListeners().length > 0) {
            var event = new EntityEffectTickEvent(target, type, effect.getAmplifier());
            call(event);
            if (event.isCancelled() || !live(target)) return 0;
        }
        if (type == PotionEffectType.POISON || type == PotionEffectType.WITHER) return -1;
        boolean regeneration = type == PotionEffectType.REGENERATION;
        double amount = 1;
        if (!regeneration) {
            if (type != PotionEffectType.INSTANT_HEALTH && type != PotionEffectType.INSTANT_DAMAGE) return 0;
            boolean heal = (type == PotionEffectType.INSTANT_HEALTH)
                    != Tag.ENTITY_TYPES_INVERTED_HEALING_AND_HARM.isTagged(target.getType());
            int level = Math.min(20, effect.getAmplifier());
            if (!heal) return -(6 << level);
            amount = 4 << level;
        }
        if (target.getHealth() >= target.getMaxHealth()) return 0;
        var event = new EntityRegainHealthEvent(target, amount, regeneration ? RegainReason.MAGIC_REGEN : RegainReason.MAGIC);
        call(event);
        return !event.isCancelled() && live(target) && Double.isFinite(event.getAmount()) && event.getAmount() > 0
                ? event.getAmount() : 0;
    }

    public static void expired(int dimension, int wire, long row) {
        if (EntityPotionEffectEvent.getHandlerList().getRegisteredListeners().length == 0) return;
        var effect = unpack(row);
        var target = find(dimension, wire);
        if (effect == null || effect.getDuration() < 0 || effect.getDuration() > 1 || !live(target)) return;
        effect = effect.withDuration(0);
        var event = new EntityPotionEffectEvent(target, effect, null, Cause.EXPIRATION, Action.REMOVED, false);
        call(event);
        if (event.isCancelled()) update(target, effect.getType(), null, effect);
    }
}
