package com.mcchajian.rt.entity;

import com.mcchajian.rt.bukkit.EntityExposure;

import com.mcchajian.rt.NativeBridge;
import com.mcchajian.rt.bukkit.McWorld;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.UUID;
import org.bukkit.Location;
import org.bukkit.entity.ComplexEntityPart;
import org.bukkit.entity.EnderDragon;
import org.bukkit.entity.EnderDragonPart;
import org.bukkit.util.BoundingBox;

/** Eight stable part handles share one checked native collision snapshot per tick. */
final class DragonParts {
    private static final int COUNT = 8, STRIDE = 5;
    private final EnderDragon dragon;
    private final Set<ComplexEntityPart> parts;
    private long tick = Long.MIN_VALUE;
    private double[] boxes;

    DragonParts(EnderDragon dragon) {
        this.dragon = dragon;
        var result = new LinkedHashSet<ComplexEntityPart>();
        for (int index = 0; index < COUNT; index++) {
            result.add((EnderDragonPart)Proxy.newProxyInstance(EnderDragonPart.class.getClassLoader(),
                    new Class<?>[]{EnderDragonPart.class}, new Part(index)));
        }
        parts = Collections.unmodifiableSet(result);
    }

    Set<ComplexEntityPart> parts() {
        snapshot();
        return parts;
    }

    static void validate(double[] values) {
        if (values == null || values.length != COUNT * STRIDE)
            throw new IllegalStateException("End dragon parts unavailable");
        for (int i = 0; i < values.length; i++) {
            if (!Double.isFinite(values[i]) || (i % STRIDE >= 3 && values[i] <= 0))
                throw new IllegalStateException("Invalid End dragon collision shape");
        }
    }

    private double[] snapshot() {
        MobViews.requirePrimary();
        long now = NativeBridge.unsafeTicks();
        if (boxes == null || tick != now) {
            int dimension = ((McWorld)dragon.getWorld()).dimensionId();
            double[] current = NativeBridge.endDragonParts(dimension, dragon.getEntityId());
            validate(current);
            boxes = current;
            tick = now;
        }
        return boxes;
    }

    private final class Part implements InvocationHandler {
        private final int offset, id;
        private final UUID uuid;

        Part(int index) {
            offset = index * STRIDE;
            id = Math.addExact(dragon.getEntityId(), index + 1);
            uuid = WireEntityUuid.MOB.encode(id);
        }

        private Location location(Object[] args) {
            var output = args == null ? new Location(dragon.getWorld(), 0, 0, 0) : (Location)args[0];
            if (output == null) return null;
            double[] values = snapshot();
            output.setWorld(dragon.getWorld());
            output.setX(values[offset]);
            output.setY(values[offset + 1]);
            output.setZ(values[offset + 2]);
            output.setYaw(0);
            output.setPitch(0);
            return output;
        }

        @Override public Object invoke(Object proxy, Method method, Object[] args) {
            var exposure = EntityExposure.forMethod(method.getName());
            if (exposure != null) {
                if (!dragon.isValid()) return false;
                var values = snapshot();
                double height = values[offset + 4];
                return exposure.test(dragon.getWorld(), values[offset], values[offset + 1], values[offset + 2],
                        values[offset + 3], height, height * .85);
            }
            return switch (method.getName()) {
                case "getParent" -> dragon;
                case "getType" -> dragon.getType();
                case "getWorld" -> dragon.getWorld();
                case "getEntityId" -> id;
                case "getUniqueId" -> uuid;
                case "getHealth" -> dragon.getHealth();
                case "getMaxHealth" -> dragon.getMaxHealth();
                case "isValid", "isInWorld" -> dragon.isValid();
                case "isDead" -> dragon.isDead();
                case "getLocation" -> location(args);
                case "getX" -> snapshot()[offset];
                case "getY" -> snapshot()[offset + 1];
                case "getZ" -> snapshot()[offset + 2];
                case "getWidth" -> snapshot()[offset + 3];
                case "getHeight" -> snapshot()[offset + 4];
                case "getBoundingBox" -> {
                    double[] values = snapshot();
                    double x = values[offset], y = values[offset + 1], z = values[offset + 2];
                    double r = values[offset + 3] * 0.5;
                    yield new BoundingBox(x - r, y, z - r, x + r, y + values[offset + 4], z + r);
                }
                case "equals" -> proxy == args[0];
                case "hashCode" -> uuid.hashCode();
                case "toString" -> "EnderDragonPart[id=" + id + "]";
                default -> throw new UnsupportedOperationException("Read-only dragon part: " + method.getName());
            };
        }
    }
}
