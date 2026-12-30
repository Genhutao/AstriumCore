package com.mcchajian.rt.player;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.UUID;

import com.destroystokyo.paper.event.player.PlayerPickupExperienceEvent;
import com.mcchajian.rt.bukkit.BukkitBridge;
import com.mcchajian.rt.bukkit.McPlayer;
import com.mcchajian.rt.inventory.PlayerInventoryImpl;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.ExperienceOrb;
import org.bukkit.event.player.PlayerExpChangeEvent;
import org.bukkit.event.player.PlayerExpCooldownChangeEvent;
import org.bukkit.event.player.PlayerItemMendEvent;

/** Host-tick XP pickup. No entity-pool slot or Java object is allocated per idle orb. */
public final class PlayerExperience {
    private PlayerExperience() {}

    public static long collect(McPlayer player, int id, int amount, int count,
                               double x, double y, double z, long most, long least,
                               long triggerMost, long triggerLeast) {
        return collect(player, id, amount, count, x, y, z, most, least, triggerMost, triggerLeast, 0);
    }

    public static long collect(McPlayer player, int id, int amount, int count,
                               double x, double y, double z, long most, long least,
                               long triggerMost, long triggerLeast, int source) {
        if (player == null || player.getHealth() <= 0 || player.getGameMode() == GameMode.SPECTATOR ||
                player.getExpCooldown() > 0 || amount <= 0 || count <= 0) return -1;
        final var plugins = BukkitBridge.pluginManager();
        final var reason = switch (source) {
            case 0 -> ExperienceOrb.SpawnReason.PLAYER_DEATH;
            case 1 -> ExperienceOrb.SpawnReason.ENTITY_DEATH;
            case 2 -> ExperienceOrb.SpawnReason.GRINDSTONE;
            default -> ExperienceOrb.SpawnReason.UNKNOWN;
        };
        final var orb = new Orb(player, id, amount, count, x, y, z, most, least,
                triggerMost, triggerLeast, reason);
        try {
            if (plugins != null && PlayerPickupExperienceEvent.getHandlerList().getRegisteredListeners().length > 0) {
                final var event = new PlayerPickupExperienceEvent(player, orb.handle());
                plugins.call(event);
                if (event.isCancelled() || orb.count == 0 || orb.value <= 0) return orb.result(false);
            }
            player.changeExpCooldown(2, PlayerExpCooldownChangeEvent.ChangeReason.PICKUP_ORB);
            int award = mend(player, orb.value, orb);
            if (award > 0 && plugins != null && PlayerExpChangeEvent.getHandlerList().getRegisteredListeners().length > 0) {
                final var event = new PlayerExpChangeEvent(player, orb.handle(), award);
                plugins.call(event);
                award = event.getAmount();
            }
            if (award != 0) player.giveExp(award);
            orb.count = Math.max(0, orb.count - 1);
            return orb.result(true);
        } finally {
            orb.active = false;
        }
    }

    public static int applyMending(McPlayer player, int points) {
        if (points <= 0) return points;
        final var orb = new Orb(player, 0, points, 1, 0, 0, 0, 0, 0, 0, 0, ExperienceOrb.SpawnReason.CUSTOM);
        try {
            return mend(player, points, orb);
        } finally {
            orb.active = false;
        }
    }

    private static int mend(McPlayer player, int points, Orb orb) {
        final var inventory = (PlayerInventoryImpl) player.getInventory();
        final var plugins = BukkitBridge.pluginManager();
        // One API call to applyMending chooses one item. A real pickup can repair
        // multiple pieces, limited to the six equipment slots even if a listener
        // changes the repair amount to zero or keeps replacing damaged gear.
        for (int n = 0; points > 0 && n < (orb.id == 0 ? 1 : 6); ++n) {
            final var target = inventory.randomMendingTarget();
            if (target == null) break;
            final var stack = target.before().clone();
            int repair = (int) Math.min((long) points * 2, stack.getDurability());
            final int cost = repair / 2;
            if (plugins != null && PlayerItemMendEvent.getHandlerList().getRegisteredListeners().length > 0) {
                final var event = new PlayerItemMendEvent(player, stack, target.equipment(),
                        orb.handle(), repair, cost);
                plugins.call(event);
                if (event.isCancelled()) break;
                repair = event.getRepairAmount();
            }
            if (repair <= 0) break;
            stack.setDurability((short) Math.max(0, stack.getDurability() - repair));
            if (!inventory.publishMend(target, stack)) break;
            orb.mended = true;
            points -= cost;
        }
        return points;
    }

    /**
     * A callback-scoped view of a native row. The entity can be mutated by the
     * pickup listener. Native receives those changes even if pickup was cancelled.
     */
    private static final class Orb implements InvocationHandler {
        final McPlayer player;
        final int id;
        final double x, y, z;
        final long most, least, triggerMost, triggerLeast;
        final ExperienceOrb.SpawnReason reason;
        int value, count;
        boolean active = true, mended;
        private ExperienceOrb handle;
        private org.bukkit.World pickupWorld;

        Orb(McPlayer player, int id, int value, int count,
            double x, double y, double z, long most, long least, long triggerMost, long triggerLeast,
            ExperienceOrb.SpawnReason reason) {
            this.reason = reason;
            this.player = player;
            this.id = id;
            this.value = value;
            this.count = count;
            this.x = x;
            this.y = y;
            this.z = z;
            this.most = most;
            this.least = least;
            this.triggerMost = triggerMost;
            this.triggerLeast = triggerLeast;
        }

        ExperienceOrb handle() {
            if (handle == null) {
                // A listener may transfer the player to a different dimension.
                // A retained physical orb must keep the world it was picked up in.
                if (id != 0) pickupWorld = player.getWorld();
                handle = (ExperienceOrb) Proxy.newProxyInstance(ExperienceOrb.class.getClassLoader(),
                        new Class<?>[]{ExperienceOrb.class}, this);
            }
            return handle;
        }

        long result(boolean picked) {
            return (picked ? 0L : Long.MIN_VALUE) | ((long) count << 32) |
                    (mended ? 0x80000000L : 0L) | value;
        }

        @Override public Object invoke(Object proxy, Method method, Object[] args) {
            final String name = method.getName();
            if (!active && (name.startsWith("set") || name.equals("remove"))) {
                throw new IllegalStateException("Experience orb callback ended");
            }
            return switch (name) {
                case "getExperience" -> value;
                case "setExperience" -> { value = Math.max(0, (int) args[0]); yield null; }
                case "getCount" -> count;
                case "setCount" -> { count = Math.max(0, (int) args[0]); yield null; }
                case "remove" -> { count = 0; yield null; }
                case "isDead" -> count == 0;
                case "isValid", "isInWorld" -> active && id != 0 && count > 0;
                case "getType" -> EntityType.EXPERIENCE_ORB;
                case "getSourceEntityId" -> id == 0 ? null : new UUID(most, least);
                case "getTriggerEntityId" -> (triggerMost | triggerLeast) == 0
                        ? null : new UUID(triggerMost, triggerLeast);
                case "isFromBottle" -> false;
                case "getSpawnReason" -> reason;
                case "getEntityId" -> id;
                case "getUniqueId" -> new UUID(0x4d43585000003000L | (id & 0xffff0fffL),
                        0x8000000000495445L | ((long) id << 24));
                case "getWorld" -> id == 0 ? player.getWorld() : pickupWorld;
                case "getLocation" -> {
                    final Location location = id == 0 ? player.getLocation() : new Location(pickupWorld, x, y, z);
                    if (args == null || args.length == 0) yield location;
                    final Location target = (Location) args[0];
                    if (target != null) {
                        target.setWorld(location.getWorld());
                        target.setX(location.getX());
                        target.setY(location.getY());
                        target.setZ(location.getZ());
                        target.setPitch(location.getPitch());
                        target.setYaw(location.getYaw());
                    }
                    yield target;
                }
                case "getX" -> id == 0 ? player.getLocation().getX() : x;
                case "getY" -> id == 0 ? player.getLocation().getY() : y;
                case "getZ" -> id == 0 ? player.getLocation().getZ() : z;
                case "getServer" -> player.getServer();
                case "equals" -> proxy == args[0];
                case "hashCode" -> System.identityHashCode(proxy);
                case "toString" -> "ExperienceOrb[id=" + id + ", value=" + value + ", count=" + count + "]";
                default -> throw new UnsupportedOperationException("ExperienceOrb callback: " + name);
            };
        }
    }
}
