package com.mcchajian.rt.command.builtin;

import com.mcchajian.rt.inventory.ContainerStackCodec;
import com.mcchajian.rt.inventory.Nbt;
import com.mcchajian.rt.mixin.RealShadowRuntime;
import org.bukkit.World;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.ExperienceOrb;
import org.bukkit.entity.Item;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** Only read paths use this resolver. Never pass its targets to player inventory or account commands. */
final class EntityQueries {
    private EntityQueries() {}

    static String validateType(String raw) {
        String key = CommandResources.id(raw, "entity type");
        if (!key.startsWith("minecraft:")) {
            if (RealShadowRuntime.contentFind("minecraft:entity_type", key) != null
                    && RealShadowRuntime.runtimeEntityTypeId(key) > 0) return key;
            throw new IllegalArgumentException("Unknown entity type: " + raw);
        }
        EntityType type = EntityType.fromName(key.substring(10));
        if (type == null || type == EntityType.UNKNOWN || !type.getKey().toString().equals(key)) {
            throw new IllegalArgumentException("Unknown entity type: " + raw);
        }
        if (type != EntityType.PLAYER && type != EntityType.ITEM
                && type != EntityType.EXPERIENCE_ORB && !type.isAlive()) {
            throw new IllegalArgumentException("No runtime entity view for " + raw);
        }
        return key;
    }

    static String type(Entity entity) {
        if (entity instanceof Player) return "minecraft:player";
        if (entity instanceof Item) return "minecraft:item";
        EntityType type = entity.getType();
        return type == EntityType.UNKNOWN ? entity.getName() : type.getKey().toString();
    }

    private static boolean readable(Entity entity) {
        return entity instanceof Item || entity instanceof LivingEntity || entity instanceof ExperienceOrb;
    }

    static List<Entity> candidates(CommandSender sender, boolean spatial, boolean includePlayers) {
        var server = CommandSupport.server(sender);
        var items = new ArrayList<Entity>();
        // Use the online registry for players. World entity lists may include synthetic
        // handles and already contain the players, and must not count them a second time.
        if (includePlayers && server != null) items.addAll(server.getOnlinePlayers());
        if (spatial || server == null) {
            addWorld(items, CommandSupport.world(sender));
        } else {
            for (World world : server.getWorlds()) addWorld(items, world);
        }
        return items;
    }

    private static void addWorld(List<Entity> items, World world) {
        if (world == null) return;
        for (Entity entity : world.getEntities()) {
            if (!(entity instanceof Player) && readable(entity)) items.add(entity);
        }
    }

    static List<? extends Entity> find(CommandSender sender, String token) {
        try {
            if (token.startsWith("@e") || token.startsWith("@n")) {
                if (!CommandSupport.canUseSelectors(sender)) {
                    throw new IllegalArgumentException("You do not have permission to use entity selectors.");
                }
                return PlayerSelector.entities(sender, token);
            }
            List<Player> players = CommandSupport.playerTargets(sender, token);
            if (!players.isEmpty() || token.length() != 36 || token.startsWith("@")) return players;
            var server = CommandSupport.server(sender);
            if (server == null) return List.of();
            UUID id;
            try {
                id = UUID.fromString(token);
            } catch (IllegalArgumentException invalid) {
                return List.of();
            }
            for (World world : server.getWorlds()) {
                Entity found = world.getEntity(id);
                if (found != null && !(found instanceof Player) && readable(found) && !found.isDead()) {
                    return List.of(found);
                }
            }
            return List.of();
        } catch (IllegalStateException | UnsupportedOperationException unavailable) {
            throw new IllegalArgumentException("Entity query unavailable: " + unavailable.getMessage(), unavailable);
        }
    }

    static Entity single(CommandSender sender, String token, String syntax) {
        var found = find(sender, token);
        if (found.isEmpty()) throw new IllegalArgumentException("No entity was found: " + token);
        if (found.size() > 1) {
            if (syntax == null) throw new IllegalArgumentException("Only one entity is allowed, but the"
                    + " provided selector allows more than one");
            String kind = found.stream().allMatch(Player.class::isInstance) ? " players" : " entities";
            throw new IllegalArgumentException("No entity was found: " + token + " (matched " + found.size()
                    + kind + "; " + syntax + " requires exactly one target)");
        }
        Entity entity = found.getFirst();
        if (entity instanceof Player player) {
            entity = DataCommand.entityPlayer(player);
            if (entity == null) throw new IllegalArgumentException("No entity was found: " + token
                    + " (unsupported player implementation)");
        }
        return entity;
    }

    static Nbt.CompoundTag nbt(Entity entity, String key) {
        if (entity instanceof com.mcchajian.rt.bukkit.McPlayer player) return DataCommand.playerNbt(player, key);
        try {
            if (entity.isDead()) throw new IllegalArgumentException("Entity is no longer available");
            var root = new Nbt.CompoundTag();
            if (key == null || "id".equals(key)) root.putString("id", type(entity));
            if (key == null || "UUID".equals(key)) root.put("UUID", uuid(entity.getUniqueId()));
            if (key == null || "Dimension".equals(key)) {
                World world = entity.getWorld();
                root.putString("Dimension", world instanceof com.mcchajian.rt.bukkit.McWorld live
                        ? ExecuteCommand.dimensionName(live.dimensionId()) : world.getKey().toString());
            }
            if (key == null || "Pos".equals(key) || "Rotation".equals(key)) {
                var loc = entity.getLocation();
                if (key == null || "Pos".equals(key)) root.put("Pos", vector(loc.getX(), loc.getY(), loc.getZ()));
                if (key == null || "Rotation".equals(key)) {
                    root.put("Rotation", new Nbt.ListTag(Nbt.TAG_FLOAT, List.of(
                            new Nbt.FloatTag(loc.getYaw()), new Nbt.FloatTag(loc.getPitch()))));
                }
            }
            if (key == null || "Motion".equals(key)) {
                var v = entity.getVelocity();
                root.put("Motion", vector(v.getX(), v.getY(), v.getZ()));
            }
            if (key == null || "OnGround".equals(key)) root.putByte("OnGround", (byte) (entity.isOnGround() ? 1 : 0));
            if (entity instanceof LivingEntity mob && (key == null || "Health".equals(key))) {
                root.put("Health", new Nbt.FloatTag((float) mob.getHealth()));
            }
            if (entity instanceof Item dropped) itemTags(root, dropped, key);
            if (entity instanceof ExperienceOrb orb) {
                if (key == null || "Age".equals(key)) root.put("Age", new Nbt.ShortTag((short) orb.getTicksLived()));
                if (key == null || "Value".equals(key)) root.putInt("Value", orb.getExperience());
                if (key == null || "Count".equals(key)) root.putInt("Count", orb.getCount());
            }
            return root;
        } catch (IllegalStateException | UnsupportedOperationException unavailable) {
            throw new IllegalArgumentException("Entity data unavailable: " + unavailable.getMessage(), unavailable);
        }
    }

    private static Nbt.IntArrayTag uuid(UUID id) {
        return new Nbt.IntArrayTag(new int[] {(int) (id.getMostSignificantBits() >>> 32),
                (int) id.getMostSignificantBits(), (int) (id.getLeastSignificantBits() >>> 32),
                (int) id.getLeastSignificantBits()});
    }

    private static Nbt.ListTag vector(double x, double y, double z) {
        return new Nbt.ListTag(Nbt.TAG_DOUBLE, List.of(new Nbt.DoubleTag(x), new Nbt.DoubleTag(y), new Nbt.DoubleTag(z)));
    }

    private static void itemTags(Nbt.CompoundTag root, Item item, String key) {
        if (key == null || "Item".equals(key)) {
            var stack = item.getItemStack();
            var entry = new Nbt.CompoundTag().putString("id", ItemArgument.id(stack)).putInt("count", stack.getAmount());
            byte[] payload = ContainerStackCodec.encodeDiskStack(stack);
            if (payload.length > 0) {
                var components = new Nbt.BoundedReader(2 * 1024 * 1024, 128, 131072, 262144).read(payload, true);
                entry.put("components", components.child("components"));
            }
            root.put("Item", entry);
        }
        if (key == null || "Age".equals(key)) root.put("Age", new Nbt.ShortTag((short) item.getTicksLived()));
        if (key == null || "PickupDelay".equals(key)) {
            root.put("PickupDelay", new Nbt.ShortTag((short) item.getPickupDelay()));
        }
        if (key == null || "Owner".equals(key)) {
            UUID owner = item.getOwner();
            if (owner != null) root.put("Owner", uuid(owner));
        }
        if (key == null || "Thrower".equals(key)) {
            UUID thrower = item.getThrower();
            if (thrower != null) root.put("Thrower", uuid(thrower));
        }
    }
}
