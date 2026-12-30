package com.mcchajian.rt.bukkit;

import com.mcchajian.rt.player.PlayerRegistry;
import org.bukkit.GameMode;
import org.bukkit.event.entity.EntityToggleGlideEvent;
import org.bukkit.potion.PotionEffectType;

/** Host-thread gliding decisions. Network actions cannot set the pose directly. */
final class PlayerGliding {
    private final McPlayer owner;
    private int ticks;

    PlayerGliding(McPlayer owner) { this.owner = owner; }

    void reset() { ticks = 0; }

    private boolean airborne(boolean starting) {
        if (owner.isDead() || owner.isSleeping() || owner.isFlying() || owner.getGameMode() == GameMode.SPECTATOR ||
                owner.isInsideVehicle() || owner.isOnGround() || owner.hasPotionEffect(PotionEffectType.LEVITATION)) {
            return false;
        }
        if (!(owner.getWorld() instanceof McWorld world)) return false;
        return PlayerFooting.clearFeet(world.dimensionId(), owner.getX(), owner.getY(), owner.getZ(), starting);
    }

    private boolean permitted(boolean gliding) {
        final var manager = BukkitBridge.pluginManager();
        if (manager == null || EntityToggleGlideEvent.getHandlerList().getRegisteredListeners().length == 0) return true;
        var event = new EntityToggleGlideEvent(owner, gliding);
        manager.call(event);
        return !event.isCancelled();
    }

    private boolean current(int id, org.bukkit.World world, long expires) {
        return id > 0 && PlayerRegistry.get(id) == owner && owner.getWorld() == world &&
                !PlayerTeleports.transferring(owner) && (expires == 0 || System.nanoTime() - expires < 0);
    }

    void start(long expires) {
        final int id = owner.getNetworkEntityId();
        final var world = owner.getWorld();
        if (!current(id, world, expires)) return;
        if (owner.isGliding()) {
            owner.movement.correctPose();
            return;
        }
        final var inventory = PlayerProtection.inventory(owner);
        boolean allow = inventory.gliderSlot(false) >= 0 && airborne(true) && permitted(true);
        if (!current(id, world, expires) || owner.isGliding()) return;
        if (allow && inventory.gliderSlot(false) >= 0 && airborne(true)) {
            owner.setGliding(true);
        } else {
            // Roll back the client's predicted shared flag even when no
            // observer ever saw a flight begin.
            owner.movement.correctPose();
        }
    }

    boolean tick() {
        final int id = owner.getNetworkEntityId();
        final var world = owner.getWorld();
        if (!current(id, world, 0)) return false;
        final var inventory = PlayerProtection.inventory(owner);
        boolean wear = ++ticks % 20 == 0;
        int slot = inventory.gliderSlot(wear);
        if (slot < 0 || !airborne(false)) {
            if (permitted(false) && current(id, world, 0) && owner.isGliding()) owner.setGliding(false);
            return false;
        }
        if (!wear) return false;
        var item = inventory.combatItem(slot);
        return item != null && PlayerProtection.wear(owner, item, 1, false);
    }
}
