package com.mcchajian.rt.bukkit;

import com.mcchajian.rt.NativeBridge;
import com.mcchajian.rt.inventory.PlayerInventoryImpl;
import com.mcchajian.rt.inventory.PlayerInventoryImpl.CombatItem;
import com.mcchajian.rt.inventory.PlayerInventoryImpl.HandSlot;
import java.util.ArrayList;
import java.util.List;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.attribute.Attribute;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.BlockState;
import org.bukkit.event.Event;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockIgniteEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.world.PortalCreateEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.util.Vector;

/** A portal uses the clicked face, with both the selected hand and the complete frame checked at commit. */
final class PlayerPortalIgnition {
    private PlayerPortalIgnition() {}

    private static boolean current(McPlayer player, McWorld world, PlayerInventoryImpl inventory, HandSlot held,
                                   GameMode mode, Location eye) {
        return !player.isSleeping() && !player.hasCooldown(held.before()) &&
                PlayerBuckets.current(player, inventory, held, world, mode, eye);
    }

    private static List<BlockState> proposed(McWorld world, int[] frame, Block at) {
        // Minimum 2x3, maximum 21x21. The four optional obsidian corners are not in the transaction.
        if (frame == null || frame.length < 5 * 16 || frame.length > 5 * 525 || frame.length % 5 != 0)
            return null;
        var result = new ArrayList<BlockState>(frame.length / 5);
        boolean containsTarget = false;
        for (int i = 0; i < frame.length; i += 5) {
            int x = frame[i], y = frame[i+1], z = frame[i+2], before = frame[i+3], next = frame[i+4];
            if (before == next) {
                if (BukkitBridge.materialOfState(next) != Material.OBSIDIAN) return null;
            } else {
                Material old = BukkitBridge.materialOfState(before);
                if ((!old.isAir() && old != Material.FIRE && old != Material.SOUL_FIRE) ||
                        BukkitBridge.materialOfState(next) != Material.NETHER_PORTAL) return null;
                if (x == at.getX() && y == at.getY() && z == at.getZ()) containsTarget = true;
            }
            result.add(new McBlockState(world, x, y, z, next));
        }
        return containsTarget ? result : null;
    }

    private static boolean unchanged(McWorld world, int[] frame, List<BlockState> blocks) {
        if (frame.length / 5 != blocks.size()) return false;
        var border = world.getWorldBorder();
        for (int i = 0; i < frame.length; i += 5) {
            if (!(blocks.get(i / 5) instanceof McBlockState block) || !block.isPlaced() ||
                    block.getWorld() != world || block.getX() != frame[i] || block.getY() != frame[i+1] ||
                    block.getZ() != frame[i+2] || block.getStateId() != frame[i+4] ||
                    frame[i+3] != frame[i+4] && !border.isInside(block.getLocation())) return false;
        }
        return true;
    }

    static int use(McPlayer player, McWorld world, PlayerInventoryImpl inventory, HandSlot held, EquipmentSlot hand,
                   int x, int y, int z, int expected, BlockFace face, float cx, float cy, float cz) {
        int dimension = world.dimensionId();
        GameMode mode = player.getGameMode();
        Block clicked = world.getBlockAt(x, y, z);
        Block at = clicked.getRelative(face);
        boolean paid = false;
        try {
            if (dimension != 0 && dimension != 1 || mode != GameMode.SURVIVAL && mode != GameMode.CREATIVE ||
                    !Float.isFinite(cx) || !Float.isFinite(cy) || !Float.isFinite(cz) ||
                    cx < 0 || cx > 1 || cy < 0 || cy > 1 || cz < 0 || cz > 1 ||
                    !world.getWorldBorder().isInside(at.getLocation())) return 1;
            Location eye = player.getEyeLocation();
            double reach = PlayerProtection.attribute(player, Attribute.BLOCK_INTERACTION_RANGE)
                    + (mode == GameMode.CREATIVE ? .5 : 0.);
            if (!(reach > 0 && Double.isFinite(reach)) ||
                    eye.distanceSquared(clicked.getLocation().add(cx, cy, cz)) > reach * reach + 1e-6 ||
                    !current(player, world, inventory, held, mode, eye) ||
                    NativeBridge.worldStateInDimension(dimension, x, y, z) != expected) return 1;

            var plugins = BukkitBridge.pluginManager();
            if (plugins != null) {
                var interact = new PlayerInteractEvent(player, Action.RIGHT_CLICK_BLOCK, held.proposal(),
                        clicked, face, hand, new Vector(cx, cy, cz));
                plugins.call(interact);
                if (interact.useItemInHand() == Event.Result.DENY || interact.useInteractedBlock() == Event.Result.DENY ||
                        !current(player, world, inventory, held, mode, eye) ||
                        NativeBridge.worldStateInDimension(dimension, x, y, z) != expected) return 1;
            }
            int[] frame = NativeBridge.worldPortalFrame(dimension, at.getX(), at.getY(), at.getZ());
            var proposed = proposed(world, frame, at);
            if (proposed == null || !unchanged(world, frame, proposed)) return 1;
            boolean tool = held.before().getType() == Material.FLINT_AND_STEEL;
            if (plugins != null) {
                var ignite = new BlockIgniteEvent(at, tool ? BlockIgniteEvent.IgniteCause.FLINT_AND_STEEL :
                        BlockIgniteEvent.IgniteCause.FIREBALL, player);
                plugins.call(ignite);
                if (ignite.isCancelled() || !current(player, world, inventory, held, mode, eye)) return 1;
                var create = new PortalCreateEvent(proposed, world, player, PortalCreateEvent.CreateReason.FIRE);
                plugins.call(create);
                if (create.isCancelled() || !current(player, world, inventory, held, mode, eye) ||
                        !unchanged(world, frame, proposed)) return 1;
            }
            var wear = tool ? new CombatItem(held.index(), held.before()) : null;
            ItemStack next;
            if (tool) next = PlayerProtection.preparedWear(player, wear, 1, false);
            else {
                next = held.proposal();
                if (mode != GameMode.CREATIVE) next.setAmount(next.getAmount() - 1);
            }
            if (!current(player, world, inventory, held, mode, eye) ||
                    !unchanged(world, frame, proposed) ||
                    NativeBridge.worldStateInDimension(dimension, x, y, z) != expected) return 1;
            paid = inventory.commitBucket(held, next, null,
                    () -> NativeBridge.worldIgnitePortal(dimension, frame)) == 1;
            if (paid && tool && next == null) PlayerProtection.broken(player, wear);
            return paid ? 2 : 1;
        } finally {
            if (player.isOnline() && player.getWorld() == world && !PlayerTeleports.transferring(player)) {
                player.updateInventory();
                if (!paid) {
                    PlayerBuckets.correct(player, clicked);
                    PlayerBuckets.correct(player, at);
                }
            }
        }
    }
}
