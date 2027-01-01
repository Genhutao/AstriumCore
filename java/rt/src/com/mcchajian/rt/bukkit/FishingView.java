package com.mcchajian.rt.bukkit;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.FishHook;
import org.bukkit.entity.Player;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.util.Vector;

/** Paper handle with the same lifetime and identity as its reserved or published line. */
final class FishingView implements InvocationHandler {
    private final Fishing line;

    private FishingView(Fishing line) { this.line = line; }

    static FishHook create(Fishing line) {
        return (FishHook) Proxy.newProxyInstance(FishHook.class.getClassLoader(),
                new Class<?>[]{FishHook.class}, new FishingView(line));
    }

    private Set<Player> viewers() {
        if (!line.visible()) return Set.of();
        var result = new LinkedHashSet<Player>();
        result.add(line.owner);
        int cx = line.position.getBlockX() >> 4, cz = line.position.getBlockZ() >> 4;
        for (var player : line.owner.getTrackedBy()) {
            if (player instanceof McPlayer viewer && viewer.seesChunk(line.world, cx, cz)) result.add(player);
        }
        return Collections.unmodifiableSet(result);
    }

    private Location location(Location out) {
        if (out == null) return null;
        var src = line.position;
        out.setWorld(line.world);
        out.setX(src.getX());
        out.setY(src.getY());
        out.setZ(src.getZ());
        out.setYaw(src.getYaw());
        out.setPitch(src.getPitch());
        return out;
    }

    private void velocity(Vector value) {
        if (value == null || !(value.lengthSquared() <= 10000))
            throw new IllegalArgumentException("Invalid fishing velocity");
        line.velocity = value.clone();
        line.grounded = false;
    }

    @Override public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
        String name = method.getName();
        var exposure = EntityExposure.forMethod(name);
        var pos = line.position;
        var times = line.timers;
        if (exposure != null) return !line.removed &&
                exposure.test(line.world, pos.getX(), pos.getY(), pos.getZ(), .25, .25, .2125);
        if (name.startsWith("set") || name.equals("remove") || name.equals("retrieve")
                || name.equals("pullHookedEntity") || name.equals("resetFishingState")) McWorld.requireEntityThread();
        switch (name) {
            case "setWaitTime":
                if (args.length == 1) times.wait = (int)args[0];
                else times.waitRange((int)args[0], (int)args[1]);
                return null;
            case "setMinWaitTime": times.waitRange((int)args[0], times.maxWait); return null;
            case "setMaxWaitTime": times.waitRange(times.minWait, (int)args[0]); return null;
            case "setMinLureTime": times.lureRange((int)args[0], times.maxLure); return null;
            case "setMaxLureTime": times.lureRange(times.minLure, (int)args[0]); return null;
            case "setLureTime": times.lureRange((int)args[0], (int)args[1]); return null;
            case "setMinLureAngle": times.angles((float)args[0], times.maxAngle); return null;
            case "setMaxLureAngle": times.angles(times.minAngle, (float)args[0]); return null;
            case "setLureAngle": times.angles((float)args[0], (float)args[1]); return null;
            case "setApplyLure": times.applyLure = (boolean)args[0]; return null;
            case "setSkyInfluenced": times.sky = (boolean)args[0]; return null;
            case "setRainInfluenced": times.rain = (boolean)args[0]; return null;
            case "setBiteChance": times.chance((double)args[0]); return null;
            case "setTimeUntilBite": times.setApproach((int)args[0], ThreadLocalRandom.current()); return null;
            case "resetFishingState": times.reset(ThreadLocalRandom.current()); return null;
            case "setHookedEntity": line.attach((Entity)args[0]); return null;
            case "setVelocity": velocity((Vector)args[0]); return null;
            case "setHasLeftShooter": line.leftOwner = (boolean)args[0]; return null;
            case "setGravity": line.gravity = (boolean)args[0]; return null;
            case "remove": line.remove(); return null;
        }
        return switch (name) {
            case "hashCode" -> System.identityHashCode(proxy);
            case "equals" -> proxy == args[0];
            case "toString" -> "FishingBobber[" + line.wire + ", " + line.state + "]";
            case "getEntityId" -> line.wire;
            case "getUniqueId" -> line.id;
            case "getType" -> EntityType.FISHING_BOBBER;
            case "getName" -> "fishing_bobber";
            case "getWorld" -> line.world;
            case "getServer" -> Bukkit.getServer();
            case "getHeight", "getWidth" -> .25;
            case "getLocation" -> args == null ? pos.clone() : location((Location)args[0]);
            case "getOrigin" -> line.origin.clone();
            case "getX" -> pos.getX();
            case "getY" -> pos.getY();
            case "getZ" -> pos.getZ();
            case "getYaw" -> pos.getYaw();
            case "getPitch" -> pos.getPitch();
            case "getVelocity" -> line.velocity.clone();
            case "getBoundingBox" -> line.bounds();
            case "getChunk" -> line.world.getChunkAt(pos.getBlockX() >> 4, pos.getBlockZ() >> 4);
            case "isOnGround" -> line.grounded;
            case "hasGravity" -> line.gravity;
            case "isValid", "isInWorld" -> line.visible();
            case "isDead" -> line.removed;
            case "getTicksLived" -> line.age;
            case "getShooter" -> line.owner;
            case "getOwnerUniqueId" -> line.owner.getUniqueId();
            case "hasBeenShot" -> line.published;
            case "hasLeftShooter" -> line.leftOwner;
            case "canHitEntity" -> line.canHook((Entity)args[0]);
            case "getTrackedBy", "getTrackedPlayers" -> viewers();
            case "isTrackedBy" -> viewers().contains(args[0]);
            case "getNearbyEntities" -> new ArrayList<>(line.world.getNearbyEntities(line.bounds().expand(
                    (double)args[0], (double)args[1], (double)args[2]), other -> other != proxy));
            case "getMinWaitTime" -> times.minWait;
            case "getMaxWaitTime" -> times.maxWait;
            case "getWaitTime" -> times.wait;
            case "getMinLureTime" -> times.minLure;
            case "getMaxLureTime" -> times.maxLure;
            case "getMinLureAngle" -> times.minAngle;
            case "getMaxLureAngle" -> times.maxAngle;
            case "getApplyLure" -> times.applyLure;
            case "getBiteChance" -> times.chance >= 0 ? times.chance : line.raining() ? 1d / 300 : 1d / 500;
            case "isSkyInfluenced" -> times.sky;
            case "isRainInfluenced" -> times.rain;
            case "getTimeUntilBite" -> times.approach;
            case "isInOpenWater" -> line.openWater();
            case "getHookedEntity" -> line.target;
            case "pullHookedEntity" -> line.pull();
            case "getState" -> line.state;
            case "retrieve" -> line.apiRetrieve((EquipmentSlot)args[0]);
            default -> {
                if (method.isDefault()) yield InvocationHandler.invokeDefault(proxy, method, args);
                throw new UnsupportedOperationException("FishHook." + name);
            }
        };
    }
}
