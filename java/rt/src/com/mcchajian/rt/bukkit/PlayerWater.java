package com.mcchajian.rt.bukkit;

import com.mcchajian.rt.BlockRegistry;
import com.mcchajian.rt.NativeBridge;
import com.mcchajian.rt.player.PlayerRegistry;
import java.util.concurrent.ThreadLocalRandom;
import org.bukkit.GameMode;
import org.bukkit.Material;
import org.bukkit.attribute.Attribute;
import org.bukkit.event.entity.EntityAirChangeEvent;
import org.bukkit.event.entity.EntityToggleSwimEvent;
import org.bukkit.potion.PotionEffectType;

/** Primary-thread swimming and breathing state shared by Bukkit and the survival tick. */
final class PlayerWater {
    private static final long VALID = 1L << 32, WET = 1L << 33, DROWN = 1L << 34, DIRTY = 1L << 35;
    private final McPlayer player;
    volatile int maximum = 300;
    volatile int remaining = 300;
    private boolean changingAir, changingPose, dirty;
    private int revision;

    PlayerWater(McPlayer player) { this.player = player; }

    void reset() {
        remaining = maximum;
        dirty = true;
        revision++;
    }

    void relocated() { revision++; }

    // Water blocks are sampled by the host. Air refill and cancelled exits
    // also have to advance after the player reaches a completely dry column.
    boolean needsTick() { return dirty || remaining < maximum || player.movement.swimming(); }

    private boolean live(int stamp) {
        int id = player.getNetworkEntityId();
        return revision == stamp && (id <= 0 || (PlayerRegistry.get(id) == player && player.isOnline() &&
                !PlayerTeleports.transferring(player) && player.getHealth() > 0));
    }

    private boolean swimAllowed() {
        return !player.isFlying() && !player.isSleeping() && !player.isGliding() &&
                player.getGameMode() != GameMode.SPECTATOR && !player.isInsideVehicle();
    }

    void swimming(boolean value, boolean movement) {
        if (changingPose || player.movement.swimming() == value || (value && !swimAllowed())) return;
        var manager = BukkitBridge.pluginManager();
        if (manager != null && EntityToggleSwimEvent.getHandlerList().getRegisteredListeners().length != 0) {
            int stamp = revision;
            var event = new EntityToggleSwimEvent(player, value);
            changingPose = true;
            try { manager.call(event); } finally { changingPose = false; }
            if (event.isCancelled() || !live(stamp) || (value && (!swimAllowed() ||
                    movement && !player.isSprinting()))) return;
        }
        player.movement.change(PlayerMovement.SWIM, value, true);
    }

    boolean air(int amount) {
        if (changingAir) return false;
        var manager = BukkitBridge.pluginManager();
        if (manager != null && EntityAirChangeEvent.getHandlerList().getRegisteredListeners().length != 0) {
            int stamp = revision;
            var event = new EntityAirChangeEvent(player, amount);
            changingAir = true;
            try { manager.call(event); } finally { changingAir = false; }
            if (!live(stamp)) return false;
            if (event.isCancelled()) {
                dirty |= remaining != amount;
                return false;
            }
            amount = event.getAmount();
        }
        dirty |= amount != remaining;
        remaining = amount;
        return true;
    }

    private static boolean known(int state) {
        return state >= 0 && state < BlockRegistry.STATE_COUNT;
    }

    private static boolean touches(int dim, int state, int x, int y, int z, double base, int fluid) {
        if (!known(state) || BlockShapes.fluid(state) != fluid) return false;
        if (y + BlockShapes.at(state, BlockShapes.FLUID, x, z).surfaceY() > base) return true;
        int above = NativeBridge.worldStateInDimension(dim, x, y + 1, z);
        return known(above) && BlockShapes.fluid(above) == fluid;
    }

    /** Match the player's body, including the shallow edges of waterlogged blocks. */
    boolean intersects(int fluid) {
        if (!(player.getWorld() instanceof McWorld world)) return false;
        int dim = world.dimensionId();
        double x = player.getX(), y = player.getY(), z = player.getZ();
        double radius = Math.max(0.0, player.getWidth() * .5 - .001);
        double base = y + .001, top = y + player.getHeight() - .001;
        int minX = (int) Math.floor(x - radius), maxX = (int) Math.floor(x + radius);
        int minZ = (int) Math.floor(z - radius), maxZ = (int) Math.floor(z + radius);
        for (int bx = minX; bx <= maxX; bx++) for (int bz = minZ; bz <= maxZ; bz++) {
            for (int by = (int) Math.floor(base); by < top; ++by) {
                int state = NativeBridge.worldStateInDimension(dim, bx, by, bz);
                if (touches(dim, state, bx, by, bz, base, fluid)) return true;
            }
        }
        return false;
    }

    boolean at(Material type) {
        if (!(player.getWorld() instanceof McWorld world)) return false;
        int state = NativeBridge.worldStateInDimension(world.dimensionId(), (int) Math.floor(player.getX()),
                (int) Math.floor(player.getY()), (int) Math.floor(player.getZ()));
        return known(state) && BlockRegistry.materialOfState(state) == type;
    }

    boolean submerged() {
        if (!(player.getWorld() instanceof McWorld world)) return false;
        int x = (int) Math.floor(player.getX()), z = (int) Math.floor(player.getZ());
        double eye = player.getY() + player.getEyeHeight();
        int y = (int) Math.floor(eye);
        return touches(world.dimensionId(), NativeBridge.worldStateInDimension(world.dimensionId(), x, y, z),
                x, y, z, eye, 1);
    }

    private int decrement() {
        double bonus = PlayerProtection.attribute(player, Attribute.OXYGEN_BONUS) +
                PlayerProtection.inventory(player).respirationLevel();
        if (bonus > 0 && ThreadLocalRandom.current().nextDouble() >= 1.0 / (1.0 + bonus)) return remaining;
        return remaining == Integer.MIN_VALUE ? remaining : remaining - 1;
    }

    /** Low 32 bits hold signed air. Upper bits are consumed by the native damage and metadata paths. */
    long tick(int dimension, int feet, int head, int flags, double eyeY) {
        int stamp = revision;
        if (!live(stamp) || player.getWorld() != BukkitBridge.world(dimension)) return 0;
        final int x = (int) Math.floor(player.getX()), z = (int) Math.floor(player.getZ());
        final double y = player.getY();
        final boolean feetWet = touches(dimension, feet, x, (int) Math.floor(y), z, y + .001, 1);
        final boolean eyesWet = touches(dimension, head, x, (int) Math.floor(eyeY), z, eyeY, 1);
        boolean wet = feetWet || eyesWet;
        final boolean swimming = player.movement.swimming();
        if (swimming && !wet) wet = intersects(1);
        final boolean enter = player.isSprinting() && (swimming ? wet : feetWet && eyesWet) && swimAllowed();
        if (swimming != enter) {
            swimming(enter, true);
            if (!live(stamp)) return 0;
        }

        long result = VALID | (wet ? WET : 0);
        boolean drain = eyesWet && (flags & 1) == 0 && BlockRegistry.materialOfState(head) != Material.BUBBLE_COLUMN
                && player.getGameMode() != GameMode.CREATIVE && player.getGameMode() != GameMode.SPECTATOR
                && !player.isInvulnerable() && !player.hasPotionEffect(PotionEffectType.CONDUIT_POWER);
        if (drain) {
            if (air(decrement()) && remaining <= -20 && live(stamp)) {
                air(0);
                result |= DROWN;
            }
        } else if (remaining < maximum) {
            air((int) Math.min((long) maximum, (long) remaining + 4L));
        }
        if (!live(stamp)) return 0;
        if (dirty) result |= DIRTY;
        dirty = false;
        return result | Integer.toUnsignedLong(remaining);
    }
}
