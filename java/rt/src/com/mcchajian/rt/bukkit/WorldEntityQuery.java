package com.mcchajian.rt.bukkit;

import com.mcchajian.rt.entity.McEntity;
import com.mcchajian.rt.entity.McItem;
import com.mcchajian.rt.entity.MobViews;
import com.mcchajian.rt.player.ExperienceOrbView;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import org.bukkit.entity.Entity;
import org.bukkit.entity.ExperienceOrb;
import org.bukkit.entity.Item;
import org.bukkit.entity.Player;
import org.bukkit.util.BoundingBox;

/**
 * Select entity sources before materializing native snapshots. The generic
 * pool may contain plugin subclasses and is always checked. Class filters
 * still run against actual instances, including compound Bukkit interfaces.
 */
final class WorldEntityQuery {
    private WorldEntityQuery() {}

    private static final int DROPS = 1, MOBS = 2, ORBS = 4, PROJECTILES = 8, CRYSTALS = 16, FIREBALLS = 32, HOOKS = 64, FRAMES = 128, ROCKETS = 256;
    static final int ALL = DROPS | MOBS | ORBS | PROJECTILES | CRYSTALS | FIREBALLS | HOOKS | FRAMES | ROCKETS;

    private static int sources(Class<?> type) {
        if (type == null || type.isAssignableFrom(Entity.class)) return ALL;
        if (Player.class.isAssignableFrom(type) || McEntity.class.isAssignableFrom(type)) return 0;
        int result = 0;
        if (type.isAssignableFrom(McItem.class)) result |= DROPS;
        if (type.isAssignableFrom(org.bukkit.entity.EnderCrystal.class) || type.isAssignableFrom(Proxy.class)
                || org.bukkit.entity.EnderCrystal.class.isAssignableFrom(type)) result |= CRYSTALS;
        if (type.isAssignableFrom(org.bukkit.entity.ItemFrame.class) || type.isAssignableFrom(Proxy.class)
                || org.bukkit.entity.ItemFrame.class.isAssignableFrom(type)) result |= FRAMES;
        if (type.isAssignableFrom(ExperienceOrb.class) || type.isAssignableFrom(Proxy.class)
                || ExperienceOrb.class.isAssignableFrom(type)) result |= ORBS;
        if (type.isAssignableFrom(org.bukkit.entity.LargeFireball.class) ||
                type.isAssignableFrom(org.bukkit.entity.SmallFireball.class) ||
                type.isAssignableFrom(org.bukkit.entity.ShulkerBullet.class) ||
                type.isAssignableFrom(org.bukkit.entity.WitherSkull.class) || type.isAssignableFrom(Proxy.class))
            result |= FIREBALLS;
        if (type.isAssignableFrom(org.bukkit.entity.Firework.class) || type.isAssignableFrom(Proxy.class) ||
                org.bukkit.entity.Firework.class.isAssignableFrom(type)) result |= ROCKETS;
        if (type.isAssignableFrom(org.bukkit.entity.FishHook.class) ||
                org.bukkit.entity.FishHook.class.isAssignableFrom(type)) result |= HOOKS;
        if (type.isAssignableFrom(org.bukkit.entity.Arrow.class) ||
                type.isAssignableFrom(org.bukkit.entity.SpectralArrow.class) ||
                type.isAssignableFrom(org.bukkit.entity.ThrownExpBottle.class) ||
                type.isAssignableFrom(org.bukkit.entity.SplashPotion.class) ||
                type.isAssignableFrom(org.bukkit.entity.LingeringPotion.class) ||
                type.isAssignableFrom(org.bukkit.entity.AreaEffectCloud.class) ||
                type.isAssignableFrom(org.bukkit.entity.Snowball.class) ||
                type.isAssignableFrom(org.bukkit.entity.Egg.class) ||
                type.isAssignableFrom(org.bukkit.entity.EnderPearl.class) || type.isAssignableFrom(Proxy.class)
                || org.bukkit.entity.AbstractArrow.class.isAssignableFrom(type)) result |= PROJECTILES;
        // A mob may implement ageable, vehicle, inventory holder, etc. Only
        // exclude families which cannot be native living-mob handles.
        if (!Item.class.isAssignableFrom(type) && !ExperienceOrb.class.isAssignableFrom(type)
                && !org.bukkit.entity.EnderCrystal.class.isAssignableFrom(type)
                && !org.bukkit.entity.ItemFrame.class.isAssignableFrom(type)
                && !org.bukkit.entity.AreaEffectCloud.class.isAssignableFrom(type)
                && !org.bukkit.entity.Projectile.class.isAssignableFrom(type)) result |= MOBS;
        return result;
    }

    static List<Entity> snapshot(McWorld world, int sources) {
        return snapshot(world, sources, null, false);
    }

    private static List<Entity> snapshot(McWorld world, int sources, BoundingBox box, boolean anchors) {
        McWorld.requireEntityThread();
        var base = McEntity.snapshotInWorld(world);
        var drops = (sources & DROPS) != 0 ? McItem.snapshotInWorld(world) : List.<Entity>of();
        var mobs = (sources & MOBS) != 0 ? MobViews.snapshotInWorld(world) : List.<Entity>of();
        var orbs = (sources & ORBS) != 0 ? ExperienceOrbView.candidates(world, box, anchors) : List.<Entity>of();
        var projectiles = (sources & PROJECTILES) != 0 ? ProjectileView.snapshot(world, box, anchors) : List.<Entity>of();
        var crystals = (sources & CRYSTALS) != 0 ? CrystalView.snapshot(world, box, anchors, 0) : List.<Entity>of();
        var fireballs = (sources & FIREBALLS) != 0 ? FireballView.snapshot(world, box, anchors) : List.<Entity>of();
        var result = new ArrayList<Entity>(base.size() + drops.size() + mobs.size() + orbs.size()
                + projectiles.size() + crystals.size() + fireballs.size());
        result.addAll(base);
        if (!drops.isEmpty()) result.addAll(drops);
        if (!mobs.isEmpty()) result.addAll(mobs);
        if (!orbs.isEmpty()) result.addAll(orbs);
        if (!projectiles.isEmpty()) result.addAll(projectiles);
        if (!crystals.isEmpty()) result.addAll(crystals);
        if (!fireballs.isEmpty()) result.addAll(fireballs);
        if ((sources & HOOKS) != 0) Fishing.addTo(result, world, box, anchors);
        if ((sources & ROCKETS) != 0) RocketBoost.addTo(result, world, box, anchors);
        if ((sources & FRAMES) != 0) ShipFrameView.addTo(result, world, box, anchors);
        return result;
    }

    static <T extends Entity> List<T> ofClass(McWorld world, Class<T> type) {
        var result = new ArrayList<T>();
        if (type != null) {
            for (var entity : snapshot(world, sources(type))) {
                if (type.isInstance(entity)) result.add(type.cast(entity));
            }
        }
        return result;
    }

    static List<Entity> ofClasses(McWorld world, Class<?>[] types) {
        var result = new ArrayList<Entity>();
        if (types == null || types.length == 0) return result;
        int mask = 0;
        for (var type : types) if (type != null) mask |= sources(type);
        for (var entity : snapshot(world, mask)) {
            for (var type : types) {
                if (type != null && type.isInstance(entity)) {
                    result.add(entity);
                    break;
                }
            }
        }
        return result;
    }

    static Entity[] chunk(McWorld world, int x, int z) {
        double x0 = 16d * x, z0 = 16d * z;
        var box = new BoundingBox(x0, 0, z0, x0 + 16, 0, z0 + 16);
        var candidates = snapshot(world, ALL, box, true);
        candidates.removeIf(entity -> {
            var location = entity.getLocation();
            return location.getWorld() != world || location.getBlockX() >> 4 != x || location.getBlockZ() >> 4 != z;
        });
        return candidates.toArray(Entity[]::new);
    }

    static List<Entity> nearby(McWorld world, Class<?> type, BoundingBox box,
                               java.util.function.Predicate<? super Entity> filter) {
        var result = new ArrayList<Entity>();
        if (box == null) return result;
        for (var entity : snapshot(world, sources(type), box, false)) {
            if (type != null && !type.isInstance(entity)) continue;
            if (!entity.isValid() || !box.overlaps(entity.getBoundingBox())) continue;
            if (filter == null || filter.test(entity)) result.add(entity);
        }
        return result;
    }
}
