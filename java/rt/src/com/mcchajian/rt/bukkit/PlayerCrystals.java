package com.mcchajian.rt.bukkit;

import com.mcchajian.rt.NativeBridge;
import com.mcchajian.rt.inventory.PlayerInventoryImpl;
import com.mcchajian.rt.inventory.PlayerInventoryImpl.HandSlot;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.attribute.Attribute;
import org.bukkit.block.BlockFace;
import org.bukkit.event.Event;
import org.bukkit.event.block.Action;
import org.bukkit.event.entity.EntityPlaceEvent;
import org.bukkit.event.entity.EntitySpawnEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.util.Vector;

/** A Use Item On transaction. No inventory lock is held while plugins inspect the proposed crystal. */
final class PlayerCrystals {
    private PlayerCrystals() {}

    private static boolean current(McPlayer player, PlayerInventoryImpl inventory, HandSlot source,
                                   McWorld world, GameMode mode, Location eye) {
        return !player.isSleeping() && !player.hasCooldown(Material.END_CRYSTAL)
                && PlayerBuckets.current(player, inventory, source, world, mode, eye);
    }

    static int use(McPlayer player, McWorld world, PlayerInventoryImpl inventory, HandSlot source, EquipmentSlot hand,
                   int x, int y, int z, int state, BlockFace face, float cx, float cy, float cz) {
        var mode = player.getGameMode();
        var block = world.getBlockAt(x, y, z);
        int actor = player.getNetworkEntityId();
        int dimension = world.dimensionId();
        int wire = 0;
        boolean committed = false;
        CrystalView crystal = null;
        try {
            if (mode != GameMode.CREATIVE && mode != GameMode.SURVIVAL) return 1;
            if (!Float.isFinite(cx) || !Float.isFinite(cy) || !Float.isFinite(cz)
                    || cx < 0 || cx > 1 || cy < 0 || cy > 1 || cz < 0 || cz > 1) return 1;
            double reach = PlayerProtection.attribute(player, Attribute.BLOCK_INTERACTION_RANGE)
                    + (mode == GameMode.CREATIVE ? .5 : 0);
            var eye = player.getEyeLocation();
            if (!(reach > 0 && Double.isFinite(reach))
                    || eye.distanceSquared(block.getLocation().add(cx, cy, cz)) > reach * reach + 1e-6
                    || !current(player, inventory, source, world, mode, eye)
                    || NativeBridge.worldStateInDimension(dimension, x, y, z) != state) return 1;
            var base = block.getType();
            if (base != Material.OBSIDIAN && base != Material.BEDROCK) return 1;
            var plugins = BukkitBridge.pluginManager();
            if (plugins != null) {
                var event = new PlayerInteractEvent(player, Action.RIGHT_CLICK_BLOCK, source.proposal(), block,
                        face, hand, new Vector(cx, cy, cz));
                plugins.call(event);
                if (event.useItemInHand() == Event.Result.DENY || event.useInteractedBlock() == Event.Result.DENY
                        || !current(player, inventory, source, world, mode, eye)) return 1;
            }
            if (!PlayerInventoryImpl.plainEndCrystal(source.before())) return 1;
            wire = NativeBridge.placeCrystal(0, actor, dimension, x, y, z, state, 0, 0, 0, 0, 0);
            if (wire <= 0) return 1;
            crystal = CrystalView.pending(world, wire, x, y, z);
            if (plugins != null) {
                var entity = crystal.handle();
                var place = new EntityPlaceEvent(entity, player, block, face, hand);
                plugins.call(place);
                if (place.isCancelled() || entity.isDead()
                        || !current(player, inventory, source, world, mode, eye)) return 1;
                var spawn = new EntitySpawnEvent(entity);
                plugins.call(spawn);
                if (spawn.isCancelled() || entity.isDead()
                        || !current(player, inventory, source, world, mode, eye)) return 1;
            }
            var candidate = crystal;
            committed = inventory.commitEndCrystal(source, mode != GameMode.CREATIVE,
                    () -> candidate.publish(actor, state));
            return committed ? 2 : 1;
        } finally {
            if (crystal != null) crystal.finish(committed);
            if (!committed && wire > 0) NativeBridge.placeCrystal(2, actor, dimension, x, y, z, state, wire, 0, 0, 0, 0);
            if (player.isOnline() && player.getWorld() == world && !PlayerTeleports.transferring(player)) {
                player.updateInventory();
                if (!committed) PlayerBuckets.correct(player, block);
            }
        }
    }
}
