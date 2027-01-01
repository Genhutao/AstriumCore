package com.mcchajian.rt.bukkit;

import com.mcchajian.rt.Bootstrap;
import com.mcchajian.rt.NativeBridge;
import com.mcchajian.rt.player.PlayerRegistry;
import java.lang.ref.WeakReference;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.WeakHashMap;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Sound;
import org.bukkit.entity.AbstractArrow.PickupStatus;
import org.bukkit.entity.AbstractArrow;
import org.bukkit.entity.Arrow;
import org.bukkit.entity.SpectralArrow;
import org.bukkit.entity.EnderPearl;
import org.bukkit.entity.ThrownExpBottle;
import org.bukkit.entity.ThrownPotion;
import com.mcchajian.rt.inventory.PotionMetaImpl;
import org.bukkit.entity.Projectile;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.util.BoundingBox;
import org.bukkit.util.Vector;

/**
 * One Bukkit handle per native UUID while a plugin retains it. Event proposals
 * have a reserved ID but are deliberately absent from all live world queries.
 * JNI calls copy values. No native row pointer can outlive a tick or compaction.
 */
final class ProjectileView implements InvocationHandler, AutoCloseable {
    static final int PICKUP = 1, CREATIVE = 2, CRITICAL = 4, FIRE = 8, PEARL = 128, CROSSBOW = 256;
    static final int PIERCE_SHIFT = 9, SPECTRAL = 1 << 23, BOTTLE = 1 << 24;
    static final int SNOWBALL = 1 << 25, EGG = 1 << 26, COLD = 1 << 27, WARM = 1 << 28;
    static final int MOB_SHOT = 1 << 29, POTION = 1 << 30;
    private static final int SMALL = PEARL | BOTTLE | SNOWBALL | EGG | POTION;
    private static final int DEFAULT_GLOW_TICKS = 200;
    private static final int GROUND = 16, NO_GRAVITY = 32, LEFT = 64;
    private static final int STRIDE = 22;
    private static final WeakHashMap<UUID, WeakReference<ProjectileView>> CACHE = new WeakHashMap<>();
    private static boolean supported = true, indexed = true;

    private final long[] row = new long[STRIDE];
    private final int id;
    private final UUID uuid;
    private final McWorld world;
    private final Projectile projectile;
    private final boolean thrown, spectral;
    private final EntityType type;
    private final Material itemType;
    private boolean reserved, removed;
    private long observed = -1;
    private ItemStack weapon;

    private ProjectileView(McWorld world, int id, UUID uuid, int flags, int variant) {
        this.world = world;
        this.id = id;
        this.uuid = uuid;
        row[0] = id;
        row[1] = world.dimensionId();
        row[2] = uuid.getMostSignificantBits();
        row[3] = uuid.getLeastSignificantBits();
        this.thrown = (flags & SMALL) != 0;
        this.spectral = (flags & SPECTRAL) != 0;
        Class<? extends Projectile> contract;
        if ((flags & PEARL) != 0) {
            contract = EnderPearl.class;
            type = EntityType.ENDER_PEARL;
            itemType = Material.ENDER_PEARL;
        } else if ((flags & BOTTLE) != 0) {
            contract = ThrownExpBottle.class;
            type = EntityType.EXPERIENCE_BOTTLE;
            itemType = Material.EXPERIENCE_BOTTLE;
        } else if ((flags & POTION) != 0) {
            boolean lingering = variant == PotionCloudView.LINGERING;
            contract = lingering ? org.bukkit.entity.LingeringPotion.class : org.bukkit.entity.SplashPotion.class;
            type = lingering ? EntityType.LINGERING_POTION : EntityType.SPLASH_POTION;
            itemType = lingering ? Material.LINGERING_POTION : Material.SPLASH_POTION;
        } else if ((flags & SNOWBALL) != 0) {
            contract = org.bukkit.entity.Snowball.class;
            type = EntityType.SNOWBALL;
            itemType = Material.SNOWBALL;
        } else if ((flags & EGG) != 0) {
            contract = org.bukkit.entity.Egg.class;
            type = EntityType.EGG;
            itemType = (flags & COLD) != 0 ? Material.BLUE_EGG : (flags & WARM) != 0 ? Material.BROWN_EGG : Material.EGG;
        } else {
            contract = spectral ? SpectralArrow.class : Arrow.class;
            type = spectral ? EntityType.SPECTRAL_ARROW : EntityType.ARROW;
            itemType = spectral ? Material.SPECTRAL_ARROW : Material.ARROW;
        }
        projectile = (Projectile) Proxy.newProxyInstance(contract.getClassLoader(), new Class<?>[]{contract}, this);
    }

    static ProjectileView reserve(McPlayer shooter, Location start, Vector velocity, ItemStack bow,
                             double damage, int flags, int punch) {
        return reserve(shooter, start, velocity, bow, damage, flags, punch, 0);
    }

    static ProjectileView reservePotion(McPlayer shooter, Location start, Vector velocity, ItemStack item) {
        int kind = item.getType() == Material.LINGERING_POTION ? PotionCloudView.LINGERING : 0;
        return reserve(shooter, start, velocity, null, 0, POTION, kind, PotionMetaImpl.encode(item));
    }

    static ProjectileView reserveMob(LivingEntity shooter, Location start, Vector velocity,
                                     ItemStack bow, double damage, int effect) {
        return reserve(shooter, start, velocity, bow, damage, MOB_SHOT, 0, effect);
    }

    private static ProjectileView reserve(LivingEntity shooter, Location start, Vector velocity, ItemStack bow,
                                          double damage, int flags, int punch, int effect) {
        McWorld.requireEntityThread();
        if (!(start.getWorld() instanceof McWorld world) || shooter.getWorld() != world ||
                !world.isChunkLoaded(start.getBlockX() >> 4, start.getBlockZ() >> 4)) return null;
        checkVector(velocity);
        int id;
        try { id = NativeBridge.reserveArrow(); }
        catch (UnsatisfiedLinkError olderHost) { return null; }
        if (id <= 0) return null;
        boolean prepared = false;
        try {
            ProjectileView result = new ProjectileView(world,id,UUID.randomUUID(),flags,punch);
            result.reserved = true;
            result.shooter(shooter);
            result.weapon = bow == null ? null : bow.clone();
            result.number(6,start.getX());
            result.number(7,start.getY());
            result.number(8,start.getZ());
            result.velocity(velocity);
            result.number(12,damage);
            result.row[13] = flags | ((long)(result.spectral ? DEFAULT_GLOW_TICKS : effect) << 32);
            result.row[14] = punch;
            prepared = true;
            return result;
        } finally {
            if (!prepared) NativeBridge.writeArrow(id,true,null);
        }
    }

    Projectile handle() { return projectile; }

    boolean publish() {
        if (!reserved || removed) return false;
        if (!NativeBridge.writeArrow(id,true,row)) return false;
        reserved = false;
        observed = Bootstrap.playerTick();
        CACHE.put(uuid,new WeakReference<>(this));
        return true;
    }

    @Override public void close() {
        if (!reserved) return;
        NativeBridge.writeArrow(id,true,null);
        reserved = false;
        removed = true;
    }

    private static boolean attached() {
        McWorld.requireEntityThread();
        return supported && com.mcchajian.rt.store.StoreView.isAttached();
    }

    private static long[] query(int dimension,int wanted) {
        if (!attached()) return null;
        try { return NativeBridge.arrowSnapshot(dimension,wanted); }
        catch (UnsatisfiedLinkError olderHost) { supported = false; return null; }
    }

    private static ProjectileView restore(long[] source,int first) {
        int id = (int)source[first];
        UUID uuid = new UUID(source[first+2],source[first+3]);
        var world = BukkitBridge.world((int)source[first+1]);
        var reference = CACHE.get(uuid);
        ProjectileView view = reference == null ? null : reference.get();
        if (view == null || view.id != id || view.world != world) {
            view = new ProjectileView(world,id,uuid,(int)source[first+13],(int) source[first+14]);
            CACHE.put(uuid,new WeakReference<>(view));
        }
        System.arraycopy(source,first,view.row,0,STRIDE);
        view.observed = Bootstrap.playerTick();
        return view;
    }

    private static Entity restoreAny(long[] source, int first) {
        return PotionCloudView.matches(source, first) ? PotionCloudView.view(source, first)
                : restore(source, first).projectile;
    }

    static Projectile byId(int id) {
        if (id <= 0) return null;
        var source = query(-1,id);
        return source == null || source.length != STRIDE || PotionCloudView.matches(source, 0)
                ? null : restore(source,0).projectile;
    }

    static ProjectileView mobArrow(McWorld world, int wire) {
        if (wire <= 0) return null;
        int dimension = world == null ? -1 : world.dimensionId();
        var source = query(dimension, wire);
        if (source == null || source.length != STRIDE || source[0] != wire ||
                (dimension >= 0 && source[1] != dimension) || (source[13] & (SMALL | MOB_SHOT | SPECTRAL)) != MOB_SHOT)
            return null;
        return restore(source, 0);
    }

    int tippedEffect() {
        return tippedEffect(row[13]);
    }

    static int tippedEffect(long packed) {
        return (packed & (SMALL | MOB_SHOT | SPECTRAL)) == MOB_SHOT ? (int)(packed >>> 32) : 0;
    }

    static Entity byUuid(McWorld world, UUID uuid) {
        if (uuid == null || !attached()) return null;
        if (indexed) {
            try {
                var source = NativeBridge.projectileByUuid(world.dimensionId(),
                        uuid.getMostSignificantBits(),uuid.getLeastSignificantBits());
                return source == null || source.length != STRIDE ? null : restoreAny(source,0);
            } catch (UnsatisfiedLinkError olderHost) { indexed = false; }
        }
        var reference = CACHE.get(uuid);
        var view = reference == null ? null : reference.get();
        if (view != null && view.world == world) return view.refresh(true) ? view.projectile : null;
        var source = query(world.dimensionId(),0);
        if (source != null) for (int i=0;i+STRIDE<=source.length;i+=STRIDE) {
            if (source[i+2] == uuid.getMostSignificantBits() && source[i+3] == uuid.getLeastSignificantBits()) {
                return restoreAny(source,i);
            }
        }
        return null;
    }

    static List<Entity> snapshot(McWorld world, BoundingBox box, boolean anchors) {
        if (box != null && indexed && attached()) {
            try {
                var filtered = NativeBridge.projectilesInBox(world.dimensionId(),box.getMinX(),box.getMinY(),
                        box.getMinZ(),box.getMaxX(),box.getMaxY(),box.getMaxZ(),anchors);
                return decode(filtered,null,false);
            } catch (UnsatisfiedLinkError olderHost) { indexed = false; }
        }
        return decode(query(world.dimensionId(),0),box,anchors);
    }

    private static List<Entity> decode(long[] source, BoundingBox box, boolean anchors) {
        if (source == null) return List.of();
        List<Entity> result = new ArrayList<>(source.length / STRIDE);
        for (int i=0;i+STRIDE<=source.length;i+=STRIDE) {
            if (box != null) {
                double x = Double.longBitsToDouble(source[i+6]);
                double y = Double.longBitsToDouble(source[i+7]);
                double z = Double.longBitsToDouble(source[i+8]);
                boolean small = (source[i+13] & SMALL) != 0;
                boolean cloud = PotionCloudView.matches(source, i);
                double radius = cloud ? Double.longBitsToDouble(source[i+12]) : small ? .125 : .25;
                double height = cloud ? .5 : 2*radius;
                // Chunk queries supply an XZ footprint with zero height. Use
                // the projectile's own chunk even if its box crosses a seam.
                if (anchors ? x < box.getMinX() || x >= box.getMaxX() ||
                        z < box.getMinZ() || z >= box.getMaxZ() :
                        x+radius <= box.getMinX() || x-radius >= box.getMaxX() ||
                        y+height <= box.getMinY() || y >= box.getMaxY() ||
                        z+radius <= box.getMinZ() || z-radius >= box.getMaxZ()) continue;
            }
            result.add(restoreAny(source,i));
        }
        return result;
    }

    private boolean refresh(boolean force) {
        if (removed) return false;
        if (reserved) return true;
        if (!force && observed == Bootstrap.playerTick()) return true;
        var source = query(world.dimensionId(),id);
        if (source == null || source.length != STRIDE || source[2] != row[2] || source[3] != row[3]) return false;
        System.arraycopy(source,0,row,0,STRIDE);
        observed = Bootstrap.playerTick();
        return true;
    }

    private double number(int field) { return Double.longBitsToDouble(row[field]); }
    private void number(int field,double value) { row[field] = Double.doubleToRawLongBits(value); }
    private void bit(int mask,boolean set) { row[13] = set ? row[13] | mask : row[13] & ~mask; }
    private boolean bit(int mask) { return (row[13] & mask) != 0; }
    private boolean grounded() { return bit(GROUND); }
    private UUID shooterId() { return (row[4] | row[5]) == 0 ? null : new UUID(row[4],row[5]); }
    private void shooter(LivingEntity player) {
        if (player != null && player.getWorld() != world) throw new IllegalArgumentException("Shooter world");
        var key = player == null ? null : player.getUniqueId();
        row[4] = key == null ? 0 : key.getMostSignificantBits();
        row[5] = key == null ? 0 : key.getLeastSignificantBits();
    }

    private static void checkVector(Vector v) {
        if (v == null || !(Math.abs(v.getX()) <= 16 && Math.abs(v.getY()) <= 16 && Math.abs(v.getZ()) <= 16))
            throw new IllegalArgumentException("Invalid projectile velocity");
    }

    private void velocity(Vector v) {
        checkVector(v);
        number(9,v.getX());
        number(10,v.getY());
        number(11,v.getZ());
        if (v.lengthSquared() > 0) {
            bit(GROUND,false);
            row[16] = row[20] = row[21] = 0;
        }
    }

    private Set<Player> trackers() {
        if (reserved || !refresh(true)) return Set.of();
        int[] ids;
        try { ids = NativeBridge.arrowTrackers(world.dimensionId(),id); }
        catch (UnsatisfiedLinkError olderHost) { return Set.of(); }
        var result = new LinkedHashSet<Player>();
        if (ids != null) for (int other : ids) {
            var viewer = PlayerRegistry.get(other);
            if (viewer != null && viewer.getWorld() == world) result.add(viewer);
        }
        return Set.copyOf(result);
    }

    private float yaw() { return (float)Math.toDegrees(Math.atan2(number(9),number(11))); }
    private float pitch() { return (float)Math.toDegrees(Math.atan2(number(10),Math.hypot(number(9),number(11)))); }
    private BoundingBox bounds() {
        double r = thrown ? .125 : .25;
        return new BoundingBox(number(6)-r,number(7),number(8)-r,number(6)+r,number(7)+2*r,number(8)+r);
    }
    private Location location(Location into) {
        if (into != null) {
            into.setWorld(world);
            into.setX(number(6)); into.setY(number(7)); into.setZ(number(8));
            into.setYaw(yaw()); into.setPitch(pitch());
        }
        return into;
    }

    private void mutate(String name,Object value) {
        McWorld.requireEntityThread();
        if (!refresh(true)) throw new IllegalStateException("Projectile is no longer loaded");
        switch (name) {
            case "setVelocity" -> velocity((Vector)value);
            case "setItem", "setPotionMeta" -> {
                if (!bit(POTION)) throw new UnsupportedOperationException("Projectile: " + name);
                ItemStack stack;
                if (value instanceof ItemStack supplied && supplied.getType() == itemType && supplied.getAmount() > 0) {
                    stack = supplied;
                } else if (value instanceof org.bukkit.inventory.meta.PotionMeta meta) {
                    stack = new ItemStack(itemType);
                    stack.setItemMeta(meta);
                } else throw new IllegalArgumentException("Expected " + itemType);
                row[13] = (row[13] & 0xffffffffL) | (long) PotionMetaImpl.encode(stack) << 32;
            }
            case "setKnockbackStrength" -> {
                int knockback = (int)value;
                if (knockback < 0 || knockback > 255) throw new IllegalArgumentException("Invalid punch level");
                row[14] = knockback;
            }
            case "setDamage" -> {
                double damage = (double)value;
                if (!(damage >= 0 && damage <= 1_000_000)) throw new IllegalArgumentException("Invalid damage");
                number(12,damage);
            }
            case "setGlowingTicks" -> {
                int ticks = (int)value;
                if (!spectral || ticks < 0) throw new IllegalArgumentException("Invalid spectral arrow duration");
                row[13] = (row[13] & 0xffffffffL) | ((long)ticks << 32);
            }
            case "setCritical" -> bit(CRITICAL,(boolean)value);
            case "setShotFromCrossbow" -> bit(CROSSBOW,(boolean)value);
            case "setPierceLevel" -> {
                int level = (int)value;
                if (level < 0 || level > 127) throw new IllegalArgumentException("Invalid piercing level");
                row[13] = (row[13] & ~(127 << PIERCE_SHIFT)) | (level << PIERCE_SHIFT);
            }
            case "setGravity" -> bit(NO_GRAVITY,!(boolean)value);
            case "setFireTicks" -> bit(FIRE,(int)value > 0);
            case "setPickupStatus" -> row[13] = (row[13] & ~3) | switch ((PickupStatus)value) {
                case ALLOWED -> PICKUP;
                case CREATIVE_ONLY -> CREATIVE;
                case DISALLOWED -> 0;
            };
            case "setLifetimeTicks" -> {
                int lifetime = (int)value;
                if (lifetime < 0 || lifetime >= 1200) throw new IllegalArgumentException("Invalid arrow lifetime");
                row[16] = lifetime;
            }
            case "setHasLeftShooter" -> bit(LEFT,(boolean)value);
            case "setShooter" -> {
                if (bit(MOB_SHOT)) {
                    if (value instanceof LivingEntity entity && entity.getWorld() == world &&
                            entity.getUniqueId().equals(shooterId())) return;
                    throw new IllegalArgumentException("Cannot replace a mob arrow's owner");
                }
                if (value != null && !(value instanceof McPlayer)) throw new IllegalArgumentException("Player owner required");
                shooter((McPlayer)value);
            }
            case "setWeapon" -> {
                weapon = value == null ? null : ((ItemStack)value).clone();
                return;
            }
            default -> throw new UnsupportedOperationException("Projectile: " + name);
        }
        if (!reserved && !NativeBridge.writeArrow(id,false,row)) {
            observed = -1;
            throw new IllegalStateException("Projectile was changed during publication");
        }
    }

    @Override public Object invoke(Object proxy,Method method,Object[] args) throws Throwable {
        String name = method.getName();
        var exposure = EntityExposure.forMethod(name);
        if (exposure != null) {
            double side = thrown ? .25 : .5;
            return refresh(false) && exposure.test(world, number(6), number(7), number(8),
                    side, side, com.mcchajian.rt.entity.EntityDefaults.forType(type).eyeHeight());
        }
        if (name.startsWith("set")) {
            mutate(name,args[0]);
            return null;
        }
        switch (name) {
            case "getEntityId": return id;
            case "getUniqueId": return uuid;
            case "getWorld": return world;
            case "getServer": return Bukkit.getServer();
            case "getType": return type;
            case "getName": return type.name().toLowerCase(java.util.Locale.ROOT);
            case "equals": return proxy == args[0];
            case "hashCode": return System.identityHashCode(proxy);
            case "toString": return proxy.getClass().getInterfaces()[0].getSimpleName() + "[id=" + id + ", uuid=" + uuid + "]";
            case "isValid": case "isInWorld": return !reserved && refresh(true);
            case "isDead": return !refresh(true);
            case "remove":
                McWorld.requireEntityThread();
                if (!removed && (reserved || NativeBridge.writeArrow(id,false,null))) removed = true;
                return null;
            default: break;
        }
        refresh(false);
        return switch (name) {
            case "getX" -> number(6);
            case "getY" -> number(7);
            case "getZ" -> number(8);
            case "getYaw" -> yaw();
            case "getPitch" -> pitch();
            case "getLocation" -> location(args == null ? new Location(world,0,0,0) : (Location)args[0]);
            case "getChunk" -> {
                if (!refresh(true)) throw new IllegalStateException("Projectile left loaded chunks");
                yield world.getChunkAt((int)Math.floor(number(6)) >> 4,(int)Math.floor(number(8)) >> 4);
            }
            case "getWidth","getHeight" -> thrown ? .25 : .5;
            case "getBoundingBox" -> bounds();
            case "getVelocity" -> grounded() ? new Vector() : new Vector(number(9),number(10),number(11));
            case "getKnockbackStrength" -> (int)row[14];
            case "getDamage" -> number(12);
            case "getGlowingTicks" -> (int)(row[13] >>> 32);
            case "getTicksLived" -> (int)row[15];
            case "getLifetimeTicks" -> (int)row[16];
            case "isCritical" -> bit(CRITICAL);
            case "getFireTicks" -> bit(FIRE) ? 100 : 0;
            case "hasGravity" -> !bit(NO_GRAVITY);
            case "isOnGround","isInBlock" -> grounded();
            case "getAttachedBlock" -> grounded() ? world.getBlockAt((int)row[17],(int)row[18],(int)row[19]) : null;
            case "getAttachedBlocks" -> grounded() ? List.of(((AbstractArrow)projectile).getAttachedBlock()) : List.of();
            case "getPickupStatus" -> bit(PICKUP) ? PickupStatus.ALLOWED :
                    bit(CREATIVE) ? PickupStatus.CREATIVE_ONLY : PickupStatus.DISALLOWED;
            case "isShotFromCrossbow" -> bit(CROSSBOW);
            case "doesBounce" -> false;
            case "hasCustomEffects" -> SkeletonArrows.effect(tippedEffect()) != null;
            case "hasCustomEffect" -> {
                var effect = SkeletonArrows.effect(tippedEffect());
                yield effect != null && effect.getType() == args[0];
            }
            case "getCustomEffects" -> {
                var effect = SkeletonArrows.effect(tippedEffect());
                yield effect == null ? List.of() : List.of(effect);
            }
            case "getPierceLevel" -> (int)(row[13] >>> PIERCE_SHIFT) & 127;
            case "getBasePotionType" -> null;
            case "getColor" -> {
                var effect = SkeletonArrows.effect(tippedEffect());
                yield effect == null ? null : effect.getType().getColor();
            }
            case "getHitSound" -> bit(CROSSBOW) ? Sound.ITEM_CROSSBOW_HIT : Sound.ENTITY_ARROW_HIT;
            case "getItem","getItemStack" -> bit(POTION)
                    ? PotionMetaImpl.stack(itemType, (int) (row[13] >>> 32)) : new ItemStack(itemType, 1);
            case "getPotionMeta" -> PotionMetaImpl.stack(itemType, (int) (row[13] >>> 32)).getItemMeta();
            case "getEffects" -> {
                var base = PotionMetaImpl.decode((int) (row[13] >>> 32));
                yield base == null ? List.of() : List.copyOf(base.getPotionEffects());
            }
            case "splash" -> {
                McWorld.requireEntityThread();
                if (reserved) throw new IllegalStateException("Potion not yet launched");
                if (refresh(true)) PotionImpacts.splash((ThrownPotion) projectile);
                yield null;
            }
            case "getWeapon" -> weapon != null ? weapon.clone() :
                    bit(MOB_SHOT) ? new ItemStack(Material.BOW, 1) : null;
            case "getOwnerUniqueId" -> shooterId();
            case "getShooter" -> {
                var owner = shooterId();
                yield owner == null ? null : bit(MOB_SHOT)
                        ? com.mcchajian.rt.entity.MobViews.byUuid(world, owner) : PlayerRegistry.byUuid(owner);
            }
            case "hasLeftShooter" -> bit(LEFT);
            case "hasBeenShot" -> !reserved;
            case "canHitEntity" -> args[0] instanceof LivingEntity target && target.isValid() &&
                    target.getWorld() == world && !target.getUniqueId().equals(shooterId());
            case "getTrackedBy","getTrackedPlayers" -> trackers();
            case "getNearbyEntities" -> new ArrayList<>(world.getNearbyEntities(
                    bounds().expand((double)args[0],(double)args[1],(double)args[2]), other -> other != projectile));
            default -> {
                if (method.isDefault()) yield InvocationHandler.invokeDefault(proxy,method,args);
                throw new UnsupportedOperationException("Projectile: " + name);
            }
        };
    }
}
