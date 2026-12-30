package com.mcchajian.rt.bukkit;

import com.mcchajian.rt.player.PlayerDamage;
import io.papermc.paper.event.entity.EntityEffectTickEvent;
import org.bukkit.GameMode;
import org.bukkit.damage.DamageType;
import org.bukkit.event.entity.EntityExhaustionEvent.ExhaustionReason;
import org.bukkit.event.entity.EntityRegainHealthEvent.RegainReason;
import org.bukkit.potion.PotionEffectType;

/**
 * A sparse index of the exact immutable effects published by McPlayer. The host
 * still owns incoming damage and death settlement. Its existing survival tick
 * gets two decisions back, after the cancellable Paper event has run.
 */
final class PlayerEffectTicks {
    // Shared with the survival tick response in acceptor.cpp.
    static final int HANDLED = 0x40000, POISON = 0x80000, WITHER = 0x100000;
    private static final PotionEffectType[] TYPES = {
        PotionEffectType.REGENERATION, PotionEffectType.POISON, PotionEffectType.WITHER,
        PotionEffectType.HUNGER, PotionEffectType.SATURATION,
        PotionEffectType.INSTANT_HEALTH, PotionEffectType.INSTANT_DAMAGE
    };
    private static final int[] INTERVAL = {50, 25, 40, 1, 1, 1, 1};

    private McPlayer.LiveEffect[] active;
    private int mask;
    private long lastTick = Long.MIN_VALUE;

    void update(PotionEffectType type, McPlayer.LiveEffect effect) {
        for (int i = 0; i < TYPES.length; ++i) {
            if (type != TYPES[i]) continue;
            if (effect != null) {
                if (active == null) active = new McPlayer.LiveEffect[TYPES.length];
                active[i] = effect;
                mask |= 1 << i;
            } else if (active != null) {
                active[i] = null;
                mask &= ~(1 << i);
            }
            return;
        }
    }

    void clear() {
        mask = 0;
        active = null;
    }

    long expiry(long now, int duration) {
        // A callback adding a one-tick effect after this player's turn must
        // still get its first tick, including additions during another effect.
        return duration < 0 ? 0L : now + duration + (lastTick == now && duration > 0 ? 1 : 0);
    }

    int tick(McPlayer player, PlayerFood food, long now, int age) {
        if (lastTick == now) return HANDLED;
        lastTick = now;
        if (mask == 0) return HANDLED;
        int result = HANDLED;
        final int before = player.getFoodLevel();
        final float saturation = player.getSaturation();
        final double health = player.getHealth();
        for (int pending = mask; pending != 0; pending &= pending - 1) {
            int i = Integer.numberOfTrailingZeros(pending);
            if ((mask & (1 << i)) == 0) continue; // an earlier callback cleared the effect
            var entry = active[i];
            long left = entry.expireTick == 0 ? age : entry.expireTick - now;
            if (entry.expireTick != 0 && left <= 0) {
                update(TYPES[i], null);
                continue;
            }
            if (!(player.getHealth() > 0)) break;
            int amp = entry.amplifier;
            int period = INTERVAL[i] >> amp;
            if (period > 1 && left % period != 0) continue;
            var type = TYPES[i];
            if (!allow(player, type, amp)) continue;
            if (type == PotionEffectType.REGENERATION) {
                if (player.getHealth() < player.getMaxHealth()) player.heal(1, RegainReason.MAGIC_REGEN);
            } else if (type == PotionEffectType.POISON) {
                result |= POISON;
            } else if (type == PotionEffectType.WITHER) {
                result |= WITHER;
            } else if (type == PotionEffectType.HUNGER) {
                player.exhaust(0.005f * (amp + 1), ExhaustionReason.HUNGER_EFFECT);
            } else if (type == PotionEffectType.SATURATION) {
                food.saturate(player, amp + 1);
            } else if (type == PotionEffectType.INSTANT_HEALTH) {
                player.heal(Math.max(4 << amp, 0), RegainReason.MAGIC);
            } else if (player.getGameMode() != GameMode.CREATIVE && player.getGameMode() != GameMode.SPECTATOR) {
                PlayerDamage.command(player, DamageType.MAGIC, 6 << amp, false);
            }
        }
        if (before != player.getFoodLevel() || saturation != player.getSaturation() || health != player.getHealth()) {
            player.sendHealthUpdate();
        }
        return result;
    }

    private static boolean allow(McPlayer player, PotionEffectType type, int amp) {
        if (EntityEffectTickEvent.getHandlerList().getRegisteredListeners().length == 0) return true;
        var plugins = BukkitBridge.pluginManager();
        if (plugins == null) return true;
        var event = new EntityEffectTickEvent(player, type, amp);
        plugins.call(event);
        return !event.isCancelled();
    }
}
