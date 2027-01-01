package com.mcchajian.rt.bukkit;

import com.mcchajian.rt.NativeBridge;
import com.mcchajian.rt.entity.McItem;
import com.mcchajian.rt.inventory.PlayerInventoryImpl;
import com.mcchajian.rt.inventory.WaterBottles;
import com.mcchajian.rt.inventory.PlayerInventoryImpl.HandSlot;
import com.mcchajian.rt.player.PlayerRegistry;
import org.bukkit.FluidCollisionMode;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.SoundCategory;
import org.bukkit.attribute.Attribute;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.data.Lightable;
import org.bukkit.block.data.Waterlogged;
import org.bukkit.block.data.type.Slab;
import org.bukkit.event.Event;
import org.bukkit.event.block.Action;
import org.bukkit.event.player.PlayerBucketEmptyEvent;
import org.bukkit.event.player.PlayerBucketEvent;
import org.bukkit.event.player.PlayerBucketFillEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;

/** A 0x40 bucket or bottle use is resolved from the packet aim on the host thread. */
final class PlayerBuckets {
    private PlayerBuckets() {}

    /** The optional second row checks an unchanged support under the same world write lock. */
    record Plan(Block block, long[] rows, Material result, Sound sound, boolean evaporate) {
        boolean commit(McWorld world) {
            int count = rows.length / 6;
            return NativeBridge.worldApplyCommandBlocks(world.dimensionId(), rows, count, false) == count;
        }

        void feedback(McWorld world) {
            var at = block.getLocation().add(0.5, 0.5, 0.5);
            world.playSound(at, sound, SoundCategory.BLOCKS, evaporate ? 0.5f : 1f, evaporate ? 2.6f : 1f);
            if (evaporate) world.spawnParticle(Particle.LARGE_SMOKE, at, 8, 0.25, 0.25, 0.25, 0.0);
        }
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
        var material = held.before().getType();
        boolean bottle = material == Material.GLASS_BOTTLE;
        boolean fill = bottle || material == Material.BUCKET;
        // BottleItem resolves dragon breath before considering water. A listener
        // invalidating this proposal must not turn a cloud click into a water fill.
        final int actor = player.getNetworkEntityId();
        final int cloud = bottle && world.dimensionId() == 2 ? dragonCloud(actor) : 0;
        double reach = PlayerProtection.attribute(player, Attribute.BLOCK_INTERACTION_RANGE);
        if (!Double.isFinite(reach) || reach <= 0.0) return "UNAVAILABLE";
        if (mode == GameMode.CREATIVE) reach += 0.5;
        var hit = world.rayTraceBlocks(eye, eye.getDirection(), Math.min(reach, 64.0),
                fill ? FluidCollisionMode.SOURCE_ONLY : FluidCollisionMode.NEVER, false);
        Block clicked = hit == null ? null : hit.getHitBlock();
        BlockFace face = hit == null ? BlockFace.SELF : hit.getHitBlockFace();
        var plan = cloud != 0 || clicked == null || face == null ? null
                : plan(world, clicked, face, material, player.isSneaking());
        var plugins = BukkitBridge.pluginManager();
        boolean applied = false;
        try {
            if (plugins != null && PlayerInteractEvent.getHandlerList().getRegisteredListeners().length > 0) {
                var position = clicked == null ? null : hit.getHitPosition().subtract(clicked.getLocation().toVector());
                var event = new PlayerInteractEvent(player,
                        clicked == null ? Action.RIGHT_CLICK_AIR : Action.RIGHT_CLICK_BLOCK,
                        held.proposal(), clicked, face, hand, position);
                plugins.call(event);
                if (event.useItemInHand() == Event.Result.DENY) return "UNAVAILABLE";
            }
            if ((mode != GameMode.SURVIVAL && mode != GameMode.CREATIVE)
                    || !current(player, inventory, held, world, mode, eye)) return "UNAVAILABLE";
            if (cloud != 0) {
                if (cloud < 0 || player.isSleeping() || player.hasCooldown(Material.GLASS_BOTTLE)
                        || !PlayerInventoryImpl.plainGlassBottle(held.before())) return "UNAVAILABLE";
                applied = exchange(player, inventory, held, world, new ItemStack(Material.DRAGON_BREATH), mode, true,
                        () -> NativeBridge.dragonBreath(actor, cloud) == cloud);
                if (!applied) return "UNAVAILABLE";
                world.playSound(player.getLocation(), Sound.ITEM_BOTTLE_FILL_DRAGONBREATH, SoundCategory.NEUTRAL, 1f, 1f);
                return "BUCKET";
            }
            if (plan == null) return "UNAVAILABLE";
            ItemStack output;
            if (bottle) {
                output = WaterBottles.filled();
            } else {
                output = new ItemStack(plan.result);
                PlayerBucketEvent event = fill
                        ? new PlayerBucketFillEvent(player, plan.block, clicked, face, material, output, hand)
                        : new PlayerBucketEmptyEvent(player, plan.block, clicked, face, material, output, hand);
                if (plugins != null) plugins.call(event);
                if (event.isCancelled() || !current(player, inventory, held, world, mode, eye)) return "UNAVAILABLE";
                output = event.getItemStack();
            }
            applied = finish(player, inventory, held, world, plan, output, mode, fill);
            if (!applied) return "UNAVAILABLE";
            if (bottle) world.playSound(player.getLocation(), plan.sound, SoundCategory.NEUTRAL, 1f, 1f);
            else plan.feedback(world);
            return "BUCKET";
        } finally {
            if (player.isOnline() && player.getWorld() == world && !PlayerTeleports.transferring(player)) {
                player.updateInventory();
                if (!applied && clicked != null) {
                    correct(player, clicked);
                    if (plan != null && plan.block != clicked) correct(player, plan.block);
                }
            }
        }
    }

    private static int dragonCloud(int actor) {
        try {
            return NativeBridge.dragonBreath(actor, 0);
        } catch (UnsatisfiedLinkError olderHost) {
            return 0;
        }
    }

    static void correct(McPlayer player, Block block) {
        player.sendBlockChange(block.getLocation(), block.getBlockData());
    }

    static boolean current(McPlayer player, PlayerInventoryImpl inventory, HandSlot held,
                                   McWorld world, GameMode mode, Location eye) {
        return player.isOnline() && player.getHealth() > 0 && !player.isHandRaised()
                && !PlayerTeleports.transferring(player) && PlayerRegistry.get(player.getNetworkEntityId()) == player
                && player.getWorld() == world && player.getGameMode() == mode
                && player.getEyeLocation().distanceSquared(eye) < 1.0e-8 && inventory.currentHandSlot(held);
    }

    static boolean finish(McPlayer player, PlayerInventoryImpl inventory, HandSlot held,
                                  McWorld world, Plan plan, ItemStack output, GameMode mode, boolean fill) {
        return exchange(player, inventory, held, world, output, mode, fill, () -> plan.commit(world));
    }

    private static boolean exchange(McPlayer player, PlayerInventoryImpl inventory, HandSlot held,
                                    McWorld world, ItemStack output, GameMode mode, boolean fill,
                                    java.util.function.BooleanSupplier commit) {
        ItemStack result = output == null || output.isEmpty() ? null : output.clone();
        if (result != null && result.getAmount() > result.getMaxStackSize()) return false;
        var next = held.proposal();
        ItemStack extra = null;
        if (mode == GameMode.CREATIVE) {
            if (fill && result != null && !inventory.containsAtLeast(result, 1)) extra = result;
        } else if (next.getAmount() == 1) {
            next = result;
        } else {
            next.setAmount(next.getAmount() - 1);
            extra = result;
        }
        int applied = inventory.commitBucket(held, next, extra, commit);
        if (applied >= 0) return applied == 1;
        // Creative grants are best-effort. Survival must reserve the filled bucket first.
        final var replacement = next;
        if (mode == GameMode.CREATIVE) {
            return inventory.commitBucket(held, replacement, null, commit) == 1;
        }
        return McItem.spawnPrepared(extra, player.getLocation(), world, 10, world.dimensionId(),
                player.getUniqueId(), null,
                () -> inventory.commitBucket(held, replacement, null, commit) == 1) != null;
    }

    // Verified across the protocol-774 state palette by BucketProfileProbe.
    // A second pour over a wet slab consumes water in place. Secondary use
    // bypasses the clicked container and targets the neighboring cell instead.
    private static boolean waterlog(long[] row, boolean evaporate) {
        var data = BukkitBridge.blockDataOf((int) row[1]);
        if (!(data instanceof Waterlogged logged)
                || (data instanceof Slab slab && slab.getType() == Slab.Type.DOUBLE)) return false;
        if (!evaporate && !logged.isWaterlogged()) {
            logged.setWaterlogged(true);
            if (data instanceof Lightable light && light.isLit()) light.setLit(false);
        }
        row[3] = BukkitBridge.stateOfData(data);
        return true;
    }

    private static Plan plan(McWorld world, Block clicked, BlockFace face, Material item, boolean sneaking) {
        long[] support = McBlock.prepareChange(world, clicked.getX(), clicked.getY(), clicked.getZ(), 0);
        if (support == null) return null;
        int state = (int) support[1];
        if (item == Material.GLASS_BOTTLE) {
            if (BlockShapes.fluid(state) != 1) return null;
            // A bottle verifies the hit but never removes the water source.
            support[3] = state;
            return new Plan(clicked, support, Material.POTION, Sound.ITEM_BOTTLE_FILL, false);
        }
        if (item == Material.BUCKET) {
            var data = BukkitBridge.blockDataOf(state);
            if (data.getMaterial() == Material.POWDER_SNOW) {
                return new Plan(clicked, support, Material.POWDER_SNOW_BUCKET, Sound.ITEM_BUCKET_FILL_POWDER_SNOW, false);
            }
            if (!BlockShapes.source(state)) return null;
            if (data.getMaterial() == Material.LAVA) {
                return new Plan(clicked, support, Material.LAVA_BUCKET, Sound.ITEM_BUCKET_FILL_LAVA, false);
            }
            if (data instanceof Waterlogged logged && logged.isWaterlogged()) {
                logged.setWaterlogged(false);
                support[3] = BukkitBridge.stateOfData(data);
            } else if (data.getMaterial() != Material.WATER && data.getMaterial() != Material.BUBBLE_COLUMN) {
                return null;
            }
            return new Plan(clicked, support, Material.WATER_BUCKET, Sound.ITEM_BUCKET_FILL, false);
        }
        boolean water = item == Material.WATER_BUCKET;
        boolean evaporate = water && world.isUltraWarm();
        var sound = evaporate ? Sound.BLOCK_FIRE_EXTINGUISH : water ? Sound.ITEM_BUCKET_EMPTY :
                item == Material.LAVA_BUCKET ? Sound.ITEM_BUCKET_EMPTY_LAVA : Sound.ITEM_BUCKET_EMPTY_POWDER_SNOW;
        if (water && !sneaking && waterlog(support, evaporate)) {
            return new Plan(clicked, support, Material.BUCKET, sound, evaporate);
        }
        Block target = clicked.getRelative(face);
        Material fluid = water ? Material.WATER :
                item == Material.LAVA_BUCKET ? Material.LAVA : Material.POWDER_SNOW;
        long[] row = McBlock.prepareChange(world, target.getX(), target.getY(), target.getZ(),
                BukkitBridge.stateOfMaterial(fluid));
        if (row == null) return null;
        if (!water || !waterlog(row, evaporate)) {
            if (!org.bukkit.block.BlockBehavior.isReplaceable((int) row[1])) return null;
            int existing = BlockShapes.fluid((int) row[1]);
            if (existing != 0 && existing != (water ? 1 : item == Material.LAVA_BUCKET ? 2 : 0)) return null;
            if (evaporate) row[3] = row[1];
        }
        support[3] = state;
        long[] both = java.util.Arrays.copyOf(row, 12);
        System.arraycopy(support, 0, both, 6, 6);
        return new Plan(target, both, Material.BUCKET, sound, evaporate);
    }
}
