package com.mcchajian.rt.bukkit;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.bukkit.FluidCollisionMode;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Item;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.util.BlockIterator;
import org.bukkit.util.RayTraceResult;
import org.bukkit.util.Vector;

/** Player views of material traversal, exact targeting, and occlusion. */
final class PlayerSight {
    private PlayerSight() {}

    static List<Block> line(Player player, Set<?> transparent, int max, int keep) {
        var result = new ArrayList<Block>();
        // A standalone BlockIterator accepts zero for unlimited iteration.
        // A player query must terminate even when looking into the sky.
        BlockIterator blocks = new BlockIterator(player, max == 0 ? 120 : Math.min(120, max));
        while (blocks.hasNext()) {
            Block block = blocks.next();
            if (keep > 0 && result.size() == keep) result.removeFirst();
            result.add(block);
            Material material = block.getType();
            if (!(transparent == null ? material.isAir() : transparent.contains(material))) break;
        }
        return result;
    }

    static boolean sees(Player viewer, Entity target) {
        if (target == null || target.getWorld() != viewer.getWorld()) return false;
        Location end;
        if (target instanceof LivingEntity living) {
            end = living.getEyeLocation();
        } else {
            double eyes = target instanceof com.mcchajian.rt.entity.McEntity entity
                    ? entity.defaultEyeHeight() : target.getHeight() * 0.85;
            end = target.getLocation().add(0, eyes, 0);
        }
        return sees(viewer, end);
    }

    static boolean sees(Player viewer, Location end) {
        if (end == null || end.getWorld() != viewer.getWorld()) return false;
        Location from = viewer.getEyeLocation();
        Vector delta = end.toVector().subtract(from.toVector());
        double length = delta.lengthSquared();
        if (!(length <= 128 * 128)) return false;
        if (length == 0) return true;
        return viewer.getWorld().rayTraceBlocks(from, delta, Math.sqrt(length),
                FluidCollisionMode.NEVER, true) == null;
    }

    static RayTraceResult target(Player viewer, int distance, boolean ignoreBlocks) {
        if (distance < 1 || distance > 120) throw new IllegalArgumentException("maxDistance must be between 1-120");
        Location eye = viewer.getEyeLocation();
        Vector origin = eye.toVector();
        Vector direction = eye.getDirection();
        Vector delta = direction.clone().multiply(distance);
        VoxelRay ray = new VoxelRay(origin, delta);
        var area = viewer.getBoundingBox().expandDirectional(delta).expand(1);
        double best = Double.MAX_VALUE;
        RayTraceResult result = null;
        for (Entity target : viewer.getWorld().getNearbyEntities(area)) {
            if (target == viewer || target instanceof Item || target.isDead()) continue;
            if (target instanceof Player player && (player.getGameMode() == GameMode.SPECTATOR
                    || !viewer.canSee(player))) continue;
            Vector point = ray.entry(target.getBoundingBox());
            if (point == null) continue;
            double squared = origin.distanceSquared(point);
            if (squared < best) {
                result = new RayTraceResult(point, target);
                best = squared;
            }
        }
        if (result == null || ignoreBlocks) return result;
        var obstacle = viewer.getWorld().rayTraceBlocks(eye, direction, distance, FluidCollisionMode.NEVER);
        return obstacle != null && origin.distanceSquared(obstacle.getHitPosition()) <= best ? null : result;
    }
}
