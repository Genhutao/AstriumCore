package com.mcchajian.rt.bukkit;

import com.mcchajian.rt.BlockRegistry;
import com.mcchajian.rt.NativeBridge;
import com.mcchajian.rt.entity.McItem;
import org.bukkit.GameRule;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.entity.LivingEntity;
import org.bukkit.event.block.EntityBlockFormEvent;
import org.bukkit.event.entity.EntityDropItemEvent;
import org.bukkit.inventory.ItemStack;

/** A Wither kill produces one rose after death settlement, independently of the loot table. */
public final class WitherRoses {
    private WitherRoses() {}

    public static void publish(LivingEntity victim, Location at) {
        if (!(at.getWorld() instanceof McWorld world)) return;
        try {
            if (form(victim, world, at.getBlockX(), at.getBlockY(), at.getBlockZ())) return;
            McItem.spawnPrepared(new ItemStack(Material.WITHER_ROSE), at, world, 10, world.dimensionId(),
                    null, item -> {
                        var drop = new EntityDropItemEvent(victim, item);
                        var plugins = BukkitBridge.pluginManager();
                        if (plugins != null) plugins.call(drop);
                        return !drop.isCancelled();
                    }, null);
        } catch (RuntimeException | LinkageError failure) {
            // Never retry a settled death if a secondary world edit or a drop fails.
            System.err.println("[wither] rose at " + at + " failed: " + failure);
        }
    }

    private static boolean form(LivingEntity victim, McWorld world, int x, int y, int z) {
        if (y <= world.getMinHeight() || y >= world.getMaxHeight() ||
                Boolean.FALSE.equals(world.getGameRuleValue(GameRule.MOB_GRIEFING))) return false;
        int rose = BukkitBridge.stateOfMaterial(Material.WITHER_ROSE);
        var target = McBlock.prepareChange(world, x, y, z, rose);
        if (target == null || !BlockRegistry.materialOfState((int) target[1]).isAir()) return false;
        var floor = McBlock.prepareChange(world, x, y - 1, z, 0);
        if (floor == null || !BlockPlacementSupport.mayPlace(rose, world, x, y, z)) return false;
        floor[3] = floor[1];

        var proposal = new McBlockState(world, x, y, z, (int) target[1]);
        proposal.setType(Material.WITHER_ROSE);
        var event = new EntityBlockFormEvent(victim, world.getBlockAt(x, y, z), proposal);
        var plugins = BukkitBridge.pluginManager();
        if (plugins != null) plugins.call(event);

        // A listener can apply the proposed snapshot itself. Avoid a second item
        // even when the listener vetoes our attempt or removes the support.
        if (world.stateAt(x, y, z) == rose) return true;
        if (event.isCancelled() || Boolean.FALSE.equals(world.getGameRuleValue(GameRule.MOB_GRIEFING))) return false;
        target[3] = proposal.getStateId();
        var batch = new long[12];
        System.arraycopy(floor, 0, batch, 0, 6);
        System.arraycopy(target, 0, batch, 6, 6);
        return NativeBridge.worldApplyCommandBlocks(world.dimensionId(), batch, 2, false) == 2;
    }
}
