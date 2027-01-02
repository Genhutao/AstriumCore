package com.mcchajian.rt.bukkit;

import com.mcchajian.rt.BlockRegistry;
import com.mcchajian.rt.NativeBridge;
import com.mcchajian.rt.entity.McItem;
import com.mcchajian.rt.entity.MobPotionEffects;
import com.mcchajian.rt.entity.MobViews;
import com.mcchajian.rt.player.PlayerRegistry;
import io.papermc.paper.event.entity.EntityInsideBlockEvent;
import org.bukkit.Difficulty;
import org.bukkit.GameMode;
import org.bukkit.GameRule;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.entity.LivingEntity;
import org.bukkit.event.block.EntityBlockFormEvent;
import org.bukkit.event.entity.EntityDropItemEvent;
import org.bukkit.event.entity.EntityPotionEffectEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;

/** A Wither kill produces one rose after death settlement, independently of the loot table. */
public final class WitherRoses {
    private WitherRoses() {}

    public static long playerSize(int wire) {
        var player = PlayerRegistry.get(wire);
        if (player == null || !player.isOnline() || player.isDead() || PlayerTeleports.transferring(player)) return 0;
        return (long) Float.floatToIntBits((float) player.getWidth()) << 32 |
                Integer.toUnsignedLong(Float.floatToIntBits((float) player.getHeight()));
    }

    private static boolean touching(LivingEntity actor, McWorld world, int x, int y, int z) {
        if (actor.getWorld() != world || actor.isDead() || !actor.isValid() ||
                actor instanceof McPlayer p && (p.getGameMode() == GameMode.SPECTATOR ||
                        PlayerTeleports.transferring(p)) ||
                world.stateAt(x,y,z) != BukkitBridge.stateOfMaterial(Material.WITHER_ROSE)) return false;
        var box = actor.getBoundingBox();
        return box.getMinX() < x + 1. - 1.e-5 && box.getMaxX() > x + 1.e-5 &&
                box.getMinY() < y + 1. - 1.e-5 && box.getMaxY() > y + 1.e-5 &&
                box.getMinZ() < z + 1. - 1.e-5 && box.getMaxZ() > z + 1.e-5;
    }

    private static boolean vulnerable(LivingEntity actor, McWorld world, int x, int y, int z) {
        return touching(actor,world,x,y,z) && world.getDifficulty() != Difficulty.PEACEFUL &&
                (!(actor instanceof McPlayer p) || p.getGameMode() != GameMode.CREATIVE && !p.isInvulnerable());
    }

    public static void contact(int dimension, int wire, int x, int y, int z) {
        McWorld.requireEntityThread();
        var world = BukkitBridge.world(dimension);
        if (world == null || wire <= 0) return;
        var player = PlayerRegistry.get(wire);
        LivingEntity actor = player != null ? player : MobViews.byWire(world, wire);
        if (actor == null || !touching(actor,world,x,y,z)) return;
        var manager = BukkitBridge.pluginManager();
        if (manager != null) {
            var event = new EntityInsideBlockEvent(actor, world.getBlockAt(x,y,z));
            manager.call(event);
            if (event.isCancelled()) return;
        }
        if (!vulnerable(actor,world,x,y,z)) return;
        var next = new PotionEffect(PotionEffectType.WITHER,40,0);
        var active = actor.getPotionEffect(next.getType());
        if (active != null && (active.getAmplifier() > 0 || !active.isShorterThan(next))) return;
        MobPotionEffects.give(actor,next,EntityPotionEffectEvent.Cause.WITHER_ROSE,
                () -> vulnerable(actor,world,x,y,z));
    }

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
