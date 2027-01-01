package com.mcchajian.rt.bukkit;

import org.bukkit.GameMode;
import org.bukkit.Material;
import org.bukkit.Sound;
import org.bukkit.block.BlockFace;
import org.bukkit.block.data.BlockData;
import org.bukkit.event.Event;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.CauldronLevelChangeEvent;
import org.bukkit.event.block.CauldronLevelChangeEvent.ChangeReason;
import org.bukkit.event.player.PlayerBucketEmptyEvent;
import org.bukkit.event.player.PlayerBucketEvent;
import org.bukkit.event.player.PlayerBucketFillEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.util.Vector;

/** Primary-thread 0x3f item exchanges. Block placement still gets unrelated items. */
public final class PlayerBlockItems {
    private PlayerBlockItems() {}

    record Exchange(ChangeReason reason, int state, ItemStack result, Sound sound) {}

    private static Exchange resolve(BlockData old, ItemStack item) {
        if (old instanceof org.bukkit.block.data.type.Beehive hive) {
            if (item.getType() != Material.GLASS_BOTTLE || hive.getHoneyLevel() != hive.getMaximumHoneyLevel()) {
                return null;
            }
            hive.setHoneyLevel(0);
            return new Exchange(null, BukkitBridge.stateOfData(hive),
                    new ItemStack(Material.HONEY_BOTTLE), Sound.ITEM_BOTTLE_FILL);
        }
        return PlayerCauldrons.resolve(old, item);
    }

    public static int use(McPlayer player, int dimension, int x, int y, int z,
                          int handId, int expected, BlockFace face, float cx, float cy, float cz) {
        if (!(player.getWorld() instanceof McWorld world) || world.dimensionId() != dimension) return 1;
        var inventory = PlayerProtection.inventory(player);
        var hand = handId == 0 ? EquipmentSlot.HAND : EquipmentSlot.OFF_HAND;
        var source = inventory.handSlot(hand);
        if (source == null) return 0;
        var clicked = BukkitBridge.materialOfState(expected);
        if (PlayerFieldItems.harvestable(clicked) && !player.isSneaking()) {
            int result = PlayerFieldItems.use(player, world, inventory, source, hand,
                    x, y, z, expected, face, cx, cy, cz);
            if (result != 0) return result;
        }
        if (source.before() == null || source.before().isModItem()) return 0;
        if (source.before().getType() == Material.END_CRYSTAL) {
            return PlayerCrystals.use(player, world, inventory, source, hand, x, y, z, expected, face, cx, cy, cz);
        }
        if ((source.before().getType() == Material.FLINT_AND_STEEL ||
                source.before().getType() == Material.FIRE_CHARGE) &&
                BukkitBridge.materialOfState(expected) == Material.OBSIDIAN) {
            return PlayerPortalIgnition.use(player, world, inventory, source, hand, x, y, z, expected, face, cx, cy, cz);
        }
        if (PlayerFieldItems.accepts(source.before().getType())) {
            if (PlayerFieldItems.harvestable(clicked) && !player.isSneaking()) return 0;
            return PlayerFieldItems.use(player, world, inventory, source, hand,
                    x, y, z, expected, face, cx, cy, cz);
        }
        if (player.isSneaking()) return 0;
        var block = world.getBlockAt(x, y, z);
        var row = McBlock.prepareChange(world, x, y, z, 0);
        if (row == null || row[1] != expected) return 1;
        var exchange = resolve(BukkitBridge.blockDataOf(expected), source.before());
        if (exchange == null) return 0;

        boolean committed = false;
        try {
            GameMode mode = player.getGameMode();
            if ((mode != GameMode.SURVIVAL && mode != GameMode.CREATIVE) || player.hasCooldown(source.before())) return 1;
            var eye = player.getEyeLocation();
            double reach = PlayerProtection.attribute(player, org.bukkit.attribute.Attribute.BLOCK_INTERACTION_RANGE)
                    + (mode == GameMode.CREATIVE ? 0.5 : 0.0);
            if (!Float.isFinite(cx) || !Float.isFinite(cy) || !Float.isFinite(cz)
                    || cx < 0 || cx > 1 || cy < 0 || cy > 1 || cz < 0 || cz > 1
                    || !Double.isFinite(reach) || reach <= 0 || eye.distanceSquared(block.getLocation().add(cx, cy, cz))
                    > reach * reach + 1.0e-6) return 1;
            if (!PlayerBuckets.current(player, inventory, source, world, mode, eye)) return 1;
            if (source.before().getType() == Material.LAVA_BUCKET
                    || source.before().getType() == Material.POWDER_SNOW_BUCKET) {
                // Recheck the water-above prohibition in the same transaction as the fill.
                if (y + 1 < world.getMaxHeight()) {
                    long[] above = McBlock.prepareChange(world, x, y + 1, z, 0);
                    if (above == null || BlockShapes.fluid((int) above[1]) == 1) return 1;
                    above[3] = above[1];
                    row = java.util.Arrays.copyOf(row, 12);
                    System.arraycopy(above, 0, row, 6, 6);
                }
            }
            var plugins = BukkitBridge.pluginManager();
            var result = exchange.result;
            var state = new McBlockState(world, x, y, z, exchange.state);
            if (plugins != null) {
                var interact = new PlayerInteractEvent(player, Action.RIGHT_CLICK_BLOCK, source.proposal(),
                        block, face, hand, new Vector(cx, cy, cz));
                plugins.call(interact);
                if (interact.useInteractedBlock() == Event.Result.DENY || interact.useItemInHand() == Event.Result.DENY
                        || !PlayerBuckets.current(player, inventory, source, world, mode, eye)) return 1;
                if (exchange.reason == ChangeReason.BUCKET_FILL || exchange.reason == ChangeReason.BUCKET_EMPTY) {
                    var type = source.before().getType();
                    PlayerBucketEvent event = exchange.reason == ChangeReason.BUCKET_FILL
                            ? new PlayerBucketFillEvent(player, block, block, face, type, result, hand)
                            : new PlayerBucketEmptyEvent(player, block, block, face, type, result, hand);
                    plugins.call(event);
                    if (event.isCancelled() || !PlayerBuckets.current(player, inventory, source, world, mode, eye)) return 1;
                    result = event.getItemStack();
                }
                if (exchange.reason != null) {
                    var change = new CauldronLevelChangeEvent(block, player, exchange.reason, state);
                    plugins.call(change);
                    if (change.isCancelled() || !PlayerCauldrons.cauldron(state.getType())
                            || !PlayerBuckets.current(player, inventory, source, world, mode, eye)) return 1;
                }
            }
            row[3] = state.getStateId();
            var plan = new PlayerBuckets.Plan(block, row, exchange.result.getType(), exchange.sound, false);
            committed = PlayerBuckets.finish(player, inventory, source, world, plan, result, mode, true);
            if (!committed) return 1;
            plan.feedback(world);
            return 2;
        } finally {
            if (!committed && player.isOnline() && player.getWorld() == world && !PlayerTeleports.transferring(player)) {
                player.updateInventory();
                PlayerBuckets.correct(player, block);
            }
        }
    }
}
