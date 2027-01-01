package com.mcchajian.rt.bukkit;

import com.mcchajian.rt.NativeBridge;
import com.mcchajian.rt.inventory.PlayerInventoryImpl;
import com.mcchajian.rt.inventory.PlayerInventoryImpl.HandSlot;
import org.bukkit.FluidCollisionMode;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.attribute.Attribute;
import org.bukkit.block.BlockFace;
import org.bukkit.event.Event;
import org.bukkit.event.block.Action;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.util.RayTraceResult;

/** Host-thread 0x40 use. The signal is a non-projectile entity and has no projectile launch event. */
final class PlayerEnderEyes {
    private PlayerEnderEyes() {}

    private static boolean current(McPlayer player, PlayerInventoryImpl inventory, HandSlot held,
                                   McWorld world, GameMode mode, Location eye) {
        return !player.isSleeping() && !player.hasCooldown(Material.ENDER_EYE)
                && PlayerBuckets.current(player, inventory, held, world, mode, eye);
    }

    private static RayTraceResult trace(McWorld world, Location eye, double range) {
        return world.rayTraceBlocks(eye, eye.getDirection(), range, FluidCollisionMode.NEVER, false);
    }

    private static boolean frame(RayTraceResult hit) {
        return hit != null && hit.getHitBlock() != null && hit.getHitBlock().getType() == Material.END_PORTAL_FRAME;
    }

    static String use(McPlayer player, PlayerInventoryImpl inventory, HandSlot held,
                      EquipmentSlot hand, float yaw, float pitch) {
        if (!(player.getWorld() instanceof McWorld world)) return "UNAVAILABLE";
        var mode = player.getGameMode();
        var eye = player.getEyeLocation();
        if (Float.isFinite(yaw) && Float.isFinite(pitch)) {
            eye.setYaw(yaw);
            eye.setPitch(pitch);
        }
        try {
            if (mode == GameMode.SPECTATOR || !current(player, inventory, held, world, mode, eye)) return "UNAVAILABLE";
            double reach = PlayerProtection.attribute(player, Attribute.BLOCK_INTERACTION_RANGE);
            if (!Double.isFinite(reach) || reach <= 0) return "UNAVAILABLE";
            double distance = Math.min(64, reach + (mode == GameMode.CREATIVE ? .5 : 0));
            var hit = trace(world, eye, distance);
            // UseItemOn owns both filled and empty frames. A trailing UseItem must not throw another eye.
            if (frame(hit)) return "UNAVAILABLE";
            var plugins = BukkitBridge.pluginManager();
            if (plugins != null && PlayerInteractEvent.getHandlerList().getRegisteredListeners().length != 0) {
                var block = hit == null ? null : hit.getHitBlock();
                var face = block == null ? BlockFace.SELF : hit.getHitBlockFace();
                var at = block == null ? null : hit.getHitPosition().subtract(block.getLocation().toVector());
                var event = new PlayerInteractEvent(player, block == null ? Action.RIGHT_CLICK_AIR : Action.RIGHT_CLICK_BLOCK,
                        held.proposal(), block, face, hand, at);
                plugins.call(event);
                if (event.useItemInHand() == Event.Result.DENY || !current(player, inventory, held, world, mode, eye)
                        || frame(trace(world, eye, distance))) return "UNAVAILABLE";
            }
            if (world.dimensionId() != 0 || !PlayerInventoryImpl.plainEnderEye(held.before())) return "UNAVAILABLE";
            var origin = player.getLocation();
            var target = world.enderEyeTarget(origin);
            if (target == null || !current(player, inventory, held, world, mode, eye)) return "UNAVAILABLE";
            int owner = player.getNetworkEntityId();
            double x = origin.getX(), y = origin.getY() + player.getHeight() * .5, z = origin.getZ();
            int tx = target.getBlockX(), ty = target.getBlockY(), tz = target.getBlockZ();
            boolean launched = inventory.commitEnderEye(held, mode != GameMode.CREATIVE,
                    () -> NativeBridge.launchEnderEye(owner, world.dimensionId(), x, y, z, tx, ty, tz));
            return launched ? "THROWN" : "UNAVAILABLE";
        } finally {
            if (player.isOnline() && player.getWorld() == world && !PlayerTeleports.transferring(player)) {
                player.updateInventory();
            }
        }
    }
}
