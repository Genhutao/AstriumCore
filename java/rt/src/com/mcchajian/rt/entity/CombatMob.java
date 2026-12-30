package com.mcchajian.rt.entity;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.LivingEntity;

/**
 * A read-only Bukkit event handle. Recheck the pool ID before reading a mob.
 * A retained damage event must never start referring to a later slot occupant.
 */
public final class CombatMob implements InvocationHandler {
    private static final ConcurrentHashMap<EntityType, Class<?>> TYPES = new ConcurrentHashMap<>();
    private final int id, slot;
    private final EntityType type;
    private final String name;
    private final UUID uuid;
    private final World world;
    private final double maxHealth;
    private final double[] state = new double[4];
    private org.bukkit.event.entity.EntityDamageByEntityEvent lastHit;
    private boolean dying;

    public static void deathCallback(org.bukkit.event.entity.EntityDamageByEntityEvent hit, boolean active) {
        if (!Proxy.isProxyClass(hit.getEntity().getClass()) ||
                !(Proxy.getInvocationHandler(hit.getEntity()) instanceof CombatMob target)) {
            throw new IllegalArgumentException("Death callback requires a live mob handle");
        }
        synchronized (target) {
            target.lastHit = hit;
            target.dying = active;
        }
    }

    private CombatMob(World world, int id, int slot, String name, double health) {
        this.world = world;
        this.id = id;
        this.slot = slot;
        this.name = name;
        this.maxHealth = health;
        EntityType known = EntityType.fromName(name);
        this.type = known == null ? EntityType.UNKNOWN : known;
        this.uuid = new UUID(0x4d434d4f42534000L | ((id >>> 16) & 0xfff),
                0x80006d6f62730001L | ((long) (id & 0x3fff) << 48) |
                ((long) (((id >>> 24) & 0xf0) | ((id >>> 14) & 3)) << 8));
    }

    private static Class<?> apiClass(EntityType type) {
        if (type == EntityType.UNKNOWN || type == EntityType.PLAYER) return LivingEntity.class;
        StringBuilder name = new StringBuilder("org.bukkit.entity.");
        for (String part : type.name().toLowerCase(Locale.ROOT).split("_")) {
            name.append(Character.toUpperCase(part.charAt(0))).append(part.substring(1));
        }
        try {
            Class<?> api = Class.forName(name.toString(), false, LivingEntity.class.getClassLoader());
            if (api.isInterface() && LivingEntity.class.isAssignableFrom(api)) return api;
        } catch (ClassNotFoundException | LinkageError unavailable) {
            // Some versions have no separate interface for an entity type.
        }
        return LivingEntity.class;
    }

    public static LivingEntity view(World world, int id, int slot, String name, double maxHealth) {
        CombatMob view = new CombatMob(world, id, slot, name, maxHealth);
        if (!McEntity.sampleMob(slot, id, view.state)) return null;
        var api = TYPES.computeIfAbsent(view.type, CombatMob::apiClass);
        try {
            return (LivingEntity) Proxy.newProxyInstance(api.getClassLoader(), new Class<?>[]{api}, view);
        } catch (IllegalArgumentException | LinkageError unsupported) {
            if (api == LivingEntity.class) throw unsupported;
            TYPES.put(view.type, LivingEntity.class);
            return (LivingEntity) Proxy.newProxyInstance(LivingEntity.class.getClassLoader(),
                    new Class<?>[]{LivingEntity.class}, view);
        }
    }

    @Override public synchronized Object invoke(Object proxy, Method method, Object[] args) {
        String operation = method.getName();
        return switch (operation) {
            case "getEntityId" -> id;
            case "getUniqueId" -> uuid;
            case "getType" -> type;
            case "getName" -> name;
            case "getWorld" -> world;
            case "getServer" -> org.bukkit.Bukkit.getServer();
            case "isValid", "isInWorld" -> McEntity.sampleMob(slot, id, state);
            case "getLastDamageCause" -> lastHit;
            case "getKiller" -> lastHit == null ? null : lastHit.getDamager();
            case "isDead" -> dying || !McEntity.sampleMob(slot, id, state);
            case "getHealth" -> !dying && McEntity.sampleMob(slot, id, state) ? state[3] : 0d;
            case "getMaxHealth" -> maxHealth;
            case "getX", "getY", "getZ" -> {
                McEntity.sampleMob(slot, id, state);
                yield state[operation.charAt(3) - 'X'];
            }
            case "getLocation" -> {
                McEntity.sampleMob(slot, id, state);
                if (args == null || args.length == 0) yield new Location(world, state[0], state[1], state[2]);
                Location output = (Location) args[0];
                if (output != null) {
                    output.setWorld(world);
                    output.setX(state[0]);
                    output.setY(state[1]);
                    output.setZ(state[2]);
                    output.setPitch(0);
                    output.setYaw(0);
                }
                yield output;
            }
            case "equals" -> proxy == args[0] || (args[0] != null && Proxy.isProxyClass(args[0].getClass()) &&
                    Proxy.getInvocationHandler(args[0]) instanceof CombatMob other && other.id == id);
            case "hashCode" -> uuid.hashCode();
            case "toString" -> "Mob[" + name + ",id=" + id + "]";
            default -> throw new UnsupportedOperationException("Read-only mob damage handle: " + operation);
        };
    }
}
