package com.mcchajian.rt.command.builtin;

import com.mcchajian.rt.inventory.ContainerStackCodec;
import com.mcchajian.rt.inventory.Nbt;
import com.mcchajian.rt.mixin.RealShadowRuntime;
import org.bukkit.World;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.AbstractArrow;
import org.bukkit.entity.AreaEffectCloud;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.ExperienceOrb;
import org.bukkit.entity.Item;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.entity.EnderCrystal;
import org.bukkit.entity.Ghast;
import org.bukkit.entity.LargeFireball;
import org.bukkit.entity.SizedFireball;
import org.bukkit.entity.WitherSkull;
import org.bukkit.entity.SmallFireball;
import org.bukkit.entity.Projectile;
import org.bukkit.entity.SpectralArrow;
import org.bukkit.entity.ThrowableProjectile;
import org.bukkit.inventory.ItemStack;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** Read queries and explicitly entity-aware commands. Player inventory and account commands use playerTargets. */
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
                && type != EntityType.EXPERIENCE_ORB && type != EntityType.ARROW
                && type != EntityType.SPECTRAL_ARROW && type != EntityType.ENDER_PEARL
                && type != EntityType.EXPERIENCE_BOTTLE && type != EntityType.EGG
                && type != EntityType.SPLASH_POTION && type != EntityType.LINGERING_POTION
                && type != EntityType.AREA_EFFECT_CLOUD
                && type != EntityType.SNOWBALL && type != EntityType.END_CRYSTAL && type != EntityType.FISHING_BOBBER
                && type != EntityType.FIREBALL && type != EntityType.SMALL_FIREBALL
                && type != EntityType.WITHER_SKULL && !type.isAlive()) {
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
        return entity instanceof Item || entity instanceof LivingEntity || entity instanceof ExperienceOrb
                || entity instanceof AbstractArrow || entity instanceof ThrowableProjectile
                || entity instanceof org.bukkit.entity.FishHook
                || entity instanceof EnderCrystal || entity instanceof org.bukkit.entity.Fireball || entity instanceof AreaEffectCloud;
    }

    // Select one native pool before taking entity snapshots. Inverted-only
    // selectors can span several pools, so retain the unfiltered route for them.
    static Class<? extends Entity> family(String type) {
        return switch (type) {
            case "minecraft:item" -> Item.class;
            case "minecraft:experience_orb" -> ExperienceOrb.class;
            case "minecraft:end_crystal" -> EnderCrystal.class;
            case "minecraft:fishing_bobber" -> org.bukkit.entity.FishHook.class;
            case "minecraft:fireball" -> LargeFireball.class;
            case "minecraft:small_fireball" -> SmallFireball.class;
            case "minecraft:wither_skull" -> WitherSkull.class;
            case "minecraft:arrow", "minecraft:spectral_arrow" -> AbstractArrow.class;
            case "minecraft:area_effect_cloud" -> AreaEffectCloud.class;
            case "minecraft:splash_potion", "minecraft:lingering_potion" -> org.bukkit.entity.ThrownPotion.class;
            case "minecraft:ender_pearl", "minecraft:experience_bottle", "minecraft:egg", "minecraft:snowball"
                    -> ThrowableProjectile.class;
            default -> LivingEntity.class;
        };
    }

    static List<Entity> candidates(CommandSender sender, boolean spatial, boolean includePlayers,
                                   Class<? extends Entity> family) {
        var server = CommandSupport.server(sender);
        var items = new ArrayList<Entity>();
        // Use the online registry for players. World entity lists may include synthetic
        // handles and already contain the players, and must not count them a second time.
        if (includePlayers && server != null) items.addAll(server.getOnlinePlayers());
        if (spatial || server == null) {
            addWorld(items, CommandSupport.world(sender), family);
        } else {
            for (World world : server.getWorlds()) addWorld(items, world, family);
        }
        return items;
    }

    private static void addWorld(List<Entity> items, World world, Class<? extends Entity> family) {
        if (world == null) return;
        var candidates = family != null && world instanceof com.mcchajian.rt.bukkit.McWorld
                ? world.getEntitiesByClass(family) : world.getEntities();
        for (Entity entity : candidates) {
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

    static void putEffects(Nbt.CompoundTag root, LivingEntity living, String key) {
        if (key != null && !"active_effects".equals(key)) return;
        try {
            var effects = living.getActivePotionEffects();
            if (effects.isEmpty()) return;
            var list = new ArrayList<Nbt.Tag>(effects.size());
            for (var effect : effects) {
                var row = new Nbt.CompoundTag();
                row.putString("id", effect.getType().getKey().toString());
                row.putInt("amplifier", effect.getAmplifier());
                row.putInt("duration", effect.getDuration());
                row.putByte("ambient", (byte)(effect.isAmbient() ? 1 : 0));
                row.putByte("show_particles", (byte)(effect.hasParticles() ? 1 : 0));
                row.putByte("show_icon", (byte)(effect.hasIcon() ? 1 : 0));
                list.add(row);
            }
            root.put("active_effects", new Nbt.ListTag(Nbt.TAG_COMPOUND, list));
        } catch (IllegalStateException | UnsupportedOperationException missing) {
            if (key != null) throw new IllegalArgumentException("Entity effects unavailable", missing);
        }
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
            if (entity instanceof LivingEntity active) putEffects(root, active, key);
            if (entity instanceof LivingEntity mob && (key == null || "Health".equals(key))) {
                root.put("Health", new Nbt.FloatTag((float) mob.getHealth()));
            }
            if (entity instanceof EnderCrystal crystal) {
                if (key == null || "ShowBottom".equals(key))
                    root.putByte("ShowBottom", (byte) (crystal.isShowingBottom() ? 1 : 0));
                if (key == null || "Invulnerable".equals(key))
                    root.putByte("Invulnerable", (byte) (crystal.isInvulnerable() ? 1 : 0));
                if (key == null || "beam_target".equals(key)) {
                    var point = crystal.getBeamTarget();
                    if (point != null) root.put("beam_target", new Nbt.IntArrayTag(new int[]{
                            point.getBlockX(), point.getBlockY(), point.getBlockZ()}));
                }
            }
            if (entity instanceof org.bukkit.entity.Creeper creeper && (key == null ||
                    "powered".equals(key) || "ignited".equals(key) || "Fuse".equals(key) || "ExplosionRadius".equals(key))) {
                var state = com.mcchajian.rt.bukkit.CreeperActions.snapshot(creeper);
                if (state != null) {
                    root.putByte("powered", (byte) (state.powered() ? 1 : 0));
                    root.putByte("ignited", (byte) (state.ignited() ? 1 : 0));
                    root.put("Fuse", new Nbt.ShortTag((short) state.maxFuse()));
                    root.putByte("ExplosionRadius", (byte) state.radius());
                }
            }
            if (entity instanceof Ghast ghast && (key == null || "ExplosionPower".equals(key)))
                root.putByte("ExplosionPower", (byte) ghast.getExplosionPower());
            if (entity instanceof AreaEffectCloud cloud && (key == null || CLOUD_FIELDS.contains(key)))
                cloudTags(root, cloud);
            if (entity instanceof Item dropped) itemTags(root, dropped, key);
            if (entity instanceof Projectile projectile) projectileTags(root, projectile, key);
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

    private static final java.util.Set<String> CLOUD_FIELDS = java.util.Set.of(
            "Age", "Duration", "WaitTime", "ReapplicationDelay", "DurationOnUse",
            "Radius", "RadiusOnUse", "RadiusPerTick", "Owner", "potion_duration_scale", "potion_contents");

    private static void cloudTags(Nbt.CompoundTag root, AreaEffectCloud cloud) {
        var snapshot = com.mcchajian.rt.bukkit.PotionCloudView.snapshot(cloud);
        if (snapshot == null) throw new IllegalArgumentException("Cloud is no longer available");
        root.putInt("Age", snapshot.age());
        root.putInt("Duration", snapshot.duration());
        root.putInt("WaitTime", snapshot.waitTime());
        root.putInt("ReapplicationDelay", snapshot.reapplicationDelay());
        root.putInt("DurationOnUse", snapshot.durationOnUse());
        root.put("Radius", new Nbt.FloatTag(snapshot.radius()));
        root.put("RadiusOnUse", new Nbt.FloatTag(snapshot.radiusOnUse()));
        root.put("RadiusPerTick", new Nbt.FloatTag(snapshot.radiusPerTick()));
        root.put("potion_duration_scale", new Nbt.FloatTag(snapshot.durationScale()));
        if (snapshot.owner() != null) root.put("Owner", uuid(snapshot.owner()));
        if (snapshot.potion() != null) root.put("potion_contents",
                new Nbt.CompoundTag().putString("potion", snapshot.potion().getKey().toString()));
    }

    private static Nbt.IntArrayTag uuid(UUID id) {
        return new Nbt.IntArrayTag(new int[] {(int) (id.getMostSignificantBits() >>> 32),
                (int) id.getMostSignificantBits(), (int) (id.getLeastSignificantBits() >>> 32),
                (int) id.getLeastSignificantBits()});
    }

    private static Nbt.ListTag vector(double x, double y, double z) {
        return new Nbt.ListTag(Nbt.TAG_DOUBLE, List.of(new Nbt.DoubleTag(x), new Nbt.DoubleTag(y), new Nbt.DoubleTag(z)));
    }

    private static Nbt.CompoundTag stackTag(ItemStack stack) {
        var entry = new Nbt.CompoundTag().putString("id", ItemArgument.id(stack)).putInt("count", stack.getAmount());
        byte[] payload = ContainerStackCodec.encodeDiskStack(stack);
        if (payload.length > 0) {
            var components = new Nbt.BoundedReader(2 * 1024 * 1024, 128, 131072, 262144).read(payload, true);
            entry.put("components", components.child("components"));
        }
        return entry;
    }

    private static void projectileTags(Nbt.CompoundTag root, Projectile entity, String key) {
        if (key == null || "Owner".equals(key)) {
            UUID owner = entity.getOwnerUniqueId();
            if (owner != null) root.put("Owner", uuid(owner));
        }
        if (entity instanceof WitherSkull skull) {
            if (key == null || "dangerous".equals(key)) root.putByte("dangerous", (byte)(skull.isCharged() ? 1 : 0));
            return;
        }
        if (entity instanceof SizedFireball shot) {
            if (shot instanceof LargeFireball && (key == null || "ExplosionPower".equals(key)))
                root.putByte("ExplosionPower", (byte) shot.getYield());
            if (key == null || "Item".equals(key)) root.put("Item", stackTag(shot.getDisplayItem()));
            return;
        }
        if ((key == null || "LeftOwner".equals(key)) && entity.hasLeftShooter()) root.putByte("LeftOwner", (byte) 1);
        if (key == null || "HasBeenShot".equals(key)) root.putByte("HasBeenShot", (byte) (entity.hasBeenShot() ? 1 : 0));
        if (entity instanceof ThrowableProjectile thrown) {
            if (key == null || "Item".equals(key)) root.put("Item", stackTag(thrown.getItem()));
            return;
        }
        if (!(entity instanceof AbstractArrow arrow)) return;
        if (key == null || "life".equals(key)) root.put("life", new Nbt.ShortTag((short) arrow.getLifetimeTicks()));
        if (key == null || "inGround".equals(key)) root.putByte("inGround", (byte) (arrow.isInBlock() ? 1 : 0));
        if (key == null || "pickup".equals(key)) {
            int pickup = switch (arrow.getPickupStatus()) {
                case DISALLOWED -> 0;
                case ALLOWED -> 1;
                case CREATIVE_ONLY -> 2;
            };
            root.putByte("pickup", (byte) pickup);
        }
        if (key == null || "damage".equals(key)) root.put("damage", new Nbt.DoubleTag(arrow.getDamage()));
        if (key == null || "crit".equals(key)) root.putByte("crit", (byte) (arrow.isCritical() ? 1 : 0));
        if (key == null || "PierceLevel".equals(key)) root.putByte("PierceLevel", (byte) arrow.getPierceLevel());
        if (key == null || "item".equals(key)) root.put("item", stackTag(arrow.getItemStack()));
        if (key == null || "weapon".equals(key)) {
            ItemStack weapon = arrow.getWeapon();
            if (weapon != null) root.put("weapon", stackTag(weapon));
        }
        if (arrow instanceof SpectralArrow spectral && (key == null || "Duration".equals(key))) {
            root.putInt("Duration", spectral.getGlowingTicks());
        }
    }

    private static void itemTags(Nbt.CompoundTag root, Item item, String key) {
        if (key == null || "Item".equals(key)) root.put("Item", stackTag(item.getItemStack()));
        if (key == null || "Age".equals(key)) {
            int age = item instanceof com.mcchajian.rt.entity.McItem live ? live.despawnAge() : item.getTicksLived();
            root.put("Age", new Nbt.ShortTag((short) age));
        }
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
