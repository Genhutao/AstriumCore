package com.mcchajian.rt.entity;

import com.mcchajian.rt.bukkit.EntityExposure;

import com.mcchajian.rt.NativeBridge;
import com.mcchajian.rt.bukkit.McDragonBattle;
import com.mcchajian.rt.bukkit.McWorld;
import com.mcchajian.rt.player.PlayerRegistry;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.EnderDragon;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.LivingEntity;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.util.BoundingBox;
import org.bukkit.util.Vector;

/**
 * World and event handle. Recheck the pool ID before reading or changing a mob.
 * A retained damage event must never start referring to a later slot occupant.
 */
public final class CombatMob implements InvocationHandler {
    private static final ConcurrentHashMap<EntityType, Class<?>> TYPES = new ConcurrentHashMap<>();
    private static boolean arrowEffectsAvailable = true;
    private static boolean potionEffectsAvailable = true;
    private static final class Effects {
        static final PotionEffectType[] TYPES = PotionEffectType.values();
    }
    private final int id, slot;
    private final EntityType type;
    private final String name;
    private final UUID uuid;
    private final World world;
    private final double maxHealth;
    private final double[] state = new double[4];
    private final LivingEntity api;
    private long motionTick = Long.MIN_VALUE;
    private int age, targetId, glowTicks, growthTicks, hatchVariant;
    private int spawnOrigin, cooldown, loveTicks;
    private boolean pendingSpawn, charging, aggressive, screaming, stared, shellOpen;
    private int drawTicks;
    private org.bukkit.inventory.EntityEquipment equipment;
    private float yaw, pitch;
    private boolean onGround;
    private double width, height, eyeHeight, vx, vy, vz;
    private Vector pendingVelocity;
    private org.bukkit.event.entity.EntityDamageEvent lastHit;
    private boolean dying;
    private DragonParts dragonParts;

    public static void deathCallback(org.bukkit.event.entity.EntityDamageEvent hit, boolean active) {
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
        this.uuid = identity(world,type,id);
        var defaults = EntityDefaults.forType(type);
        this.width = defaults.width();
        this.height = defaults.height();
        this.eyeHeight = defaults.eyeHeight();
        this.api = proxy();
    }

    private static UUID identity(World world, EntityType type, int id) {
        if (type == EntityType.VILLAGER && world instanceof com.mcchajian.rt.bukkit.McWorld level) {
            try {
                VillagerState state = VillagerState.read(level.dimensionId(),id);
                if (state != null) return state.uuid();
            } catch (UnsatisfiedLinkError oldHost) {
                // A legacy host still publishes the wire-derived UUID.
            }
        }
        return WireEntityUuid.MOB.encode(id);
    }

    private static Class<?> apiClass(EntityType type) {
        if (type == EntityType.VILLAGER) return org.bukkit.entity.Villager.class;
        if (type == EntityType.UNKNOWN || type == EntityType.PLAYER) return LivingEntity.class;
        var api = type.getEntityClass();
        return api != null && api.isInterface() && LivingEntity.class.isAssignableFrom(api)
                ? api : LivingEntity.class;
    }

    private LivingEntity proxy() {
        var contract = TYPES.computeIfAbsent(type, CombatMob::apiClass);
        try {
            return (LivingEntity) Proxy.newProxyInstance(contract.getClassLoader(), new Class<?>[]{contract}, this);
        } catch (IllegalArgumentException | LinkageError unsupported) {
            if (contract == LivingEntity.class) throw unsupported;
            TYPES.put(type, LivingEntity.class);
            return (LivingEntity) Proxy.newProxyInstance(LivingEntity.class.getClassLoader(),
                    new Class<?>[]{LivingEntity.class}, this);
        }
    }

    boolean matches(World level, int wire) { return level == world && wire == id; }

    static CombatMob resolve(World world, int id, int slot, String name, double maxHealth) {
        CombatMob view = MobViews.cached(slot, id, world);
        if (view == null) {
            view = new CombatMob(world, id, slot, name, maxHealth);
            if (!McEntity.sampleMob(slot, id, view.state)) return null;
            MobViews.remember(slot, view);
        } else if (!view.sample()) return null;
        return view;
    }

    public static LivingEntity view(World world, int id, int slot, String name, double maxHealth) {
        CombatMob view = resolve(world, id, slot, name, maxHealth);
        if (view == null) return null;
        synchronized (view) {
            view.motionTick = Long.MIN_VALUE;  // AI and damage can run in the same tick.
            return view.api;
        }
    }

    synchronized LivingEntity update(long[] row, int i, long tick, MobViews.Type spec) {
        onGround = (row[i + 1] & 1) != 0;
        glowTicks = (int)row[i + 1] >>> 1;
        age = (int) (row[i + 2] >>> 32);
        targetId = (int)row[i + 2];
        long traits = row[i + 7];
        pendingSpawn = (traits & 0x40000) != 0;
        hatchVariant = (int)(traits >>> 16) & 3;
        spawnOrigin = MobViews.originCode(traits);
        growthTicks = (int)traits & 0xffff;
        cooldown = (int)(traits >>> 32) & 0xffff;
        charging = (traits & (1L << 48)) != 0;
        aggressive = (traits & (1L << 49)) != 0;
        drawTicks = (int)(traits >>> 50) & 31;
        screaming = (traits & (1L << 55)) != 0;
        stared = (traits & (1L << 56)) != 0;
        shellOpen = (traits & (1L << 58)) != 0;
        loveTicks = ((int)traits) >>> 22;
        double scale = type == EntityType.SLIME && spawnOrigin == 7 ? 2 : growthTicks == 0 ? 1 : .5;
        width = spec.width() * scale;
        height = type == EntityType.SHULKER
                ? 1.5 - .5 * Math.cos(Math.PI * Math.min(20, traits >>> 59) / 20.)
                : spec.height() * scale;
        eyeHeight = type == EntityType.UNKNOWN ? height * .85 : EntityDefaults.forType(type).eyeHeight() * scale;
        yaw = Float.intBitsToFloat((int) (row[i + 3] >>> 32));
        pitch = Float.intBitsToFloat((int) row[i + 3]);
        vx = Double.longBitsToDouble(row[i + 4]);
        vy = Double.longBitsToDouble(row[i + 5]);
        vz = Double.longBitsToDouble(row[i + 6]);
        motionTick = tick;
        return api;
    }

    synchronized void invalidateSpawn() { motionTick = Long.MIN_VALUE; }

    private UUID breedCause() {
        if (!(world instanceof McWorld level) || !sample()) return null;
        try {
            long[] uuid = NativeBridge.mobBreedCause(level.dimensionId(), id);
            return uuid != null && uuid.length == 2 ? new UUID(uuid[0], uuid[1]) : null;
        } catch (UnsatisfiedLinkError olderHost) {
            return null;
        }
    }

    private int draw() {
        return refresh() && SkeletonEquipment.supported(type) ? drawTicks : 0;
    }

    private long arrowEffects() {
        if (!arrowEffectsAvailable || dying || !sample()) return 0L;
        try {
            return NativeBridge.mobArrowEffects(id);
        } catch (UnsatisfiedLinkError olderHost) {
            arrowEffectsAvailable = false;
            return 0L;
        }
    }

    private int[] potionEffects() {
        if (!potionEffectsAvailable || dying) return null;
        // The wire-indexed snapshot already rejects dead and uncommitted
        // entities. Avoid a separate sample transaction on every attack.
        MobViews.requirePrimary();
        try {
            return NativeBridge.mobPotionEffects(id);
        } catch (UnsatisfiedLinkError olderHost) {
            potionEffectsAvailable = false;
            return null;
        }
    }

    private static PotionEffectType typeOf(int row) {
        int index = row >>> 24;
        return index < Effects.TYPES.length ? Effects.TYPES[index] : null;
    }

    private PotionEffect effect(PotionEffectType type) {
        if (type == null) return null;
        if (dying) return null;
        if (MobPotionEffects.available() && world instanceof McWorld level) {
            var live = MobPotionEffects.get(level, id, type);
            if (MobPotionEffects.available()) return live;
        }
        if (type == PotionEffectType.GLOWING)
            return refresh() && glowTicks > 0 ? new PotionEffect(type, glowTicks, 0) : null;
        var all = potionEffects();
        if (all != null) for (int row : all) {
            if (typeOf(row) == type) return new PotionEffect(type, row & 0xffff, (row >>> 16) & 0xff);
        }
        if (potionEffectsAvailable) return null;
        int ticks = arrowTicks(arrowEffects(), type);
        return ticks > 0 ? new PotionEffect(type, ticks, 0) : null;
    }

    static int arrowTicks(long packed, PotionEffectType type) {
        if (type == PotionEffectType.SLOWNESS) return (int)packed & 0xffff;
        if (type == PotionEffectType.POISON) return (int)(packed >>> 16) & 0xffff;
        if (type == PotionEffectType.WEAKNESS) return (int)(packed >>> 32) & 0xffff;
        return 0;
    }

    private static void addEffect(ArrayList<PotionEffect> effects, PotionEffectType type, int remaining) {
        if (remaining > 0) effects.add(new PotionEffect(type, remaining, 0));
    }

    private java.util.List<PotionEffect> activeEffects() {
        if (dying) return java.util.List.of();
        if (MobPotionEffects.available() && world instanceof McWorld level) {
            var live = MobPotionEffects.all(level, id);
            if (MobPotionEffects.available()) return live;
        }
        if (!refresh()) return java.util.List.of();
        var all = potionEffects();
        long arrows = potionEffectsAvailable ? 0L : arrowEffects();
        if (arrows == 0 && all == null) return glowTicks <= 0 ? java.util.List.of() :
                java.util.List.of(new PotionEffect(PotionEffectType.GLOWING, glowTicks, 0));
        var active = new ArrayList<PotionEffect>(4);
        addEffect(active, PotionEffectType.GLOWING, glowTicks);
        if (all != null) for (int row : all) {
            var type = typeOf(row);
            if (type != null) active.add(new PotionEffect(type, row & 0xffff, (row >>> 16) & 0xff));
        }
        addEffect(active, PotionEffectType.SLOWNESS, arrowTicks(arrows, PotionEffectType.SLOWNESS));
        addEffect(active, PotionEffectType.POISON, arrowTicks(arrows, PotionEffectType.POISON));
        addEffect(active, PotionEffectType.WEAKNESS, arrowTicks(arrows, PotionEffectType.WEAKNESS));
        return java.util.List.copyOf(active);
    }

    private org.bukkit.entity.Chicken.Variant chickenVariant() {
        if (type != EntityType.CHICKEN) throw new UnsupportedOperationException("No variant for " + type);
        refresh();
        return switch (hatchVariant) {
            case 2 -> org.bukkit.entity.Chicken.Variant.COLD;
            case 3 -> org.bukkit.entity.Chicken.Variant.WARM;
            default -> org.bukkit.entity.Chicken.Variant.TEMPERATE;
        };
    }

    /** Living types marked fireImmune by the 1.21.11 entity registry. */
    public static boolean fireImmune(EntityType type) {
        return switch (type) {
            case BLAZE, ENDER_DRAGON, GHAST, MAGMA_CUBE, SHULKER, STRIDER, VEX, WARDEN,
                    WITHER, WITHER_SKELETON, ZOGLIN, ZOMBIFIED_PIGLIN -> true;
            default -> false;
        };
    }

    private synchronized boolean sample() {
        MobViews.requirePrimary();
        return McEntity.sampleMob(slot, id, state);
    }

    private boolean refresh() {
        if (!sample()) return false;
        if (!(world instanceof McWorld level)) return true;
        long tick = NativeBridge.unsafeTicks();
        return tick == motionTick || MobViews.refresh(this, level, id, slot, tick);
    }

    public static int resistance(LivingEntity entity) {
        if (!Proxy.isProxyClass(entity.getClass()) ||
                !(Proxy.getInvocationHandler(entity) instanceof CombatMob mob)) return 0;
        var buff = mob.effect(PotionEffectType.RESISTANCE);
        return buff == null ? 0 : buff.getAmplifier() + 1;
    }

    /** Preserve the pre-hit velocity while both knockback callbacks inspect the same mob. */
    public static Vector duringKnockback(LivingEntity entity, Vector velocity) {
        if (!Proxy.isProxyClass(entity.getClass()) ||
                !(Proxy.getInvocationHandler(entity) instanceof CombatMob mob)) return null;
        synchronized (mob) {
            Vector old = mob.pendingVelocity;
            mob.pendingVelocity = velocity;
            mob.motionTick = Long.MIN_VALUE;
            return old;
        }
    }

    private BoundingBox bounds() {
        refresh();
        double r = width * .5;
        return new BoundingBox(state[0] - r, state[1], state[2] - r,
                state[0] + r, state[1] + height, state[2] + r);
    }

    @Override public synchronized Object invoke(Object proxy, Method method, Object[] args) {
        String operation = method.getName();
        if (type == EntityType.WITHER && WitherActions.handles(operation))
            return WitherActions.invoke((org.bukkit.entity.Wither)api, operation, args);
        var exposure = EntityExposure.forMethod(operation);
        if (exposure != null) return refresh() && exposure.test(world, state[0], state[1], state[2],
                width, height, eyeHeight);
        return switch (operation) {
            case "getEntityId" -> id;
            case "getUniqueId" -> uuid;
            case "getType" -> type;
            case "getName" -> name;
            case "getWorld" -> world;
            case "getServer" -> org.bukkit.Bukkit.getServer();
            case "isValid", "isInWorld" -> refresh() && !pendingSpawn;
            case "getFireTicks" -> !sample() || fireImmune(type) ? 0 : CombatState.fireTicks(slot);
            case "setFireTicks" -> {
                if (!sample()) throw new IllegalStateException("Mob is no longer in the world");
                CombatState.setFireTicks(slot, fireImmune(type) ? 0 : (int)args[0]);
                yield null;
            }
            case "getAge" -> { refresh(); yield growthTicks == 0 ? cooldown : -growthTicks; }
            case "isAdult" -> { refresh(); yield growthTicks == 0; }
            case "canBreed" -> { refresh(); yield growthTicks == 0 && cooldown == 0; }
            case "getDragonBattle" -> McDragonBattle.of((EnderDragon)api);
            case "getBossBar" -> {
                var battle = api instanceof EnderDragon dragon ? McDragonBattle.of(dragon) : null;
                yield battle == null ? null : battle.getBossBar();
            }
            case "getPhase" -> McDragonBattle.phaseOf((EnderDragon)api);
            case "setPhase" -> {
                McDragonBattle.setPhase((EnderDragon)api, (EnderDragon.Phase)args[0]);
                yield null;
            }
            case "getDeathAnimationTicks" -> McDragonBattle.deathTicks((EnderDragon)api);
            case "getPodium" -> McDragonBattle.podium((EnderDragon)api);
            case "getParts" -> {
                if (dragonParts == null) dragonParts = new DragonParts((EnderDragon)api);
                yield dragonParts.parts();
            }
            case "getBreedCause" -> breedCause();
            case "isBreedItem" -> AnimalFoods.matches(type, args[0]);
            case "getMaxFuseTicks", "getFuseTicks", "getExplosionRadius", "isPowered", "isIgnited",
                    "getIgniter", "setMaxFuseTicks", "setFuseTicks", "setExplosionRadius", "setPowered",
                    "setIgnited", "explode", "ignite" -> {
                if (!(api instanceof org.bukkit.entity.Creeper creeper))
                    throw new UnsupportedOperationException(type + "." + operation);
                yield com.mcchajian.rt.bukkit.CreeperActions.invoke(creeper, operation, args);
            }
            case "isScreaming", "hasBeenStaredAt", "setScreaming", "setHasBeenStaredAt",
                    "teleport", "teleportRandomly", "teleportTowards", "getCarriedBlock" -> {
                if (!(api instanceof org.bukkit.entity.Enderman mob) ||
                        operation.equals("teleport") && method.getParameterCount() != 0)
                    throw new UnsupportedOperationException(type + "." + operation);
                if (operation.equals("getCarriedBlock")) yield null;
                if (operation.equals("isScreaming")) yield refresh() && screaming;
                if (operation.equals("hasBeenStaredAt")) yield refresh() && stared;
                int op = switch (operation) {
                    case "setScreaming" -> 0;
                    case "setHasBeenStaredAt" -> 1;
                    case "teleportTowards" -> 3;
                    default -> 2;
                };
                boolean ok = com.mcchajian.rt.bukkit.EndermanActions.perform(mob, op, args == null ? null : args[0]);
                if (ok) motionTick = Long.MIN_VALUE;
                if (op >= 2) yield ok;
                if (!ok) throw new IllegalStateException("Enderman state is unavailable");
                yield null;
            }
            case "getExplosionPower" -> {
                if (type != EntityType.GHAST) throw new UnsupportedOperationException(type + ".getExplosionPower");
                yield 1;
            }
            case "getPeek" -> {
                if (type != EntityType.SHULKER) throw new UnsupportedOperationException(type + ".getPeek");
                refresh();
                yield shellOpen ? 1f : 0f;
            }
            case "getAttachedFace" -> {
                if (type != EntityType.SHULKER) throw new UnsupportedOperationException(type + ".getAttachedFace");
                yield org.bukkit.block.BlockFace.DOWN;
            }
            case "getColor" -> {
                if (type != EntityType.SHULKER) throw new UnsupportedOperationException(type + ".getColor");
                yield null;
            }
            case "isCharging" -> {
                if (type != EntityType.GHAST) throw new UnsupportedOperationException(type + ".isCharging");
                refresh();
                yield charging;
            }
            case "isLoveMode" -> { refresh(); yield loveTicks > 0; }
            case "getLoveModeTicks" -> { refresh(); yield loveTicks; }
            case "isBaby" -> { refresh(); yield growthTicks > 0; }
            case "getAgeLock", "isChickenJockey" -> false;
            case "getVariant" -> chickenVariant();
            case "getEntitySpawnReason" -> { refresh(); yield MobViews.origin(spawnOrigin); }
            case "getWidth" -> { refresh(); yield width; }
            case "getHeight" -> { refresh(); yield height; }
            case "getBoundingBox" -> bounds();
            case "getEyeHeight" -> { refresh(); yield eyeHeight; }
            case "getEyeLocation" -> {
                refresh();
                yield new Location(world, state[0], state[1] + eyeHeight, state[2], yaw, pitch);
            }
            case "getYaw" -> { refresh(); yield yaw; }
            case "getPitch" -> { refresh(); yield pitch; }
            case "getVelocity" -> {
                refresh();
                yield pendingVelocity == null ? new Vector(vx, vy, vz) : pendingVelocity.clone();
            }
            case "getTarget" -> {
                var target = refresh() && targetId > 0 ? PlayerRegistry.get(targetId) : null;
                yield target != null && target.getWorld() == world && target.isOnline() ? target : null;
            }
            case "getTicksLived" -> { refresh(); yield age; }
            case "isOnGround" -> refresh() && onGround;
            case "isGlowing" -> effect(PotionEffectType.GLOWING) != null;
            case "isInvisible" -> effect(PotionEffectType.INVISIBILITY) != null;
            case "shouldBurnInDay" -> SkeletonEquipment.burnFlag(api, 2);
            case "setShouldBurnInDay" -> {
                SkeletonEquipment.burnFlag(api, (boolean)args[0] ? 4 : 3);
                yield null;
            }
            case "getEquipment" -> {
                if (!SkeletonEquipment.hasHead(type)) throw new UnsupportedOperationException("Equipment for " + type);
                if (equipment == null) equipment = SkeletonEquipment.view(api);
                yield equipment;
            }
            case "isAggressive" -> {
                if (!SkeletonEquipment.supported(type)) throw new UnsupportedOperationException("Aggression for " + type);
                yield refresh() && aggressive;
            }
            case "isLeftHanded" -> false;
            case "isHandRaised", "hasActiveItem" -> draw() > 0;
            case "getItemInUse", "getActiveItem" -> SkeletonEquipment.item(draw() > 0);
            case "getActiveItemUsedTime", "getHandRaisedTime" -> draw();
            case "getActiveItemRemainingTime", "getItemInUseTicks" -> {
                int held = draw();
                yield held == 0 ? 0 : 72000 - held;
            }
            case "getActiveItemHand", "getHandRaised" -> org.bukkit.inventory.EquipmentSlot.HAND;
            case "addPotionEffect" -> MobPotionEffects.give(api, (PotionEffect)args[0],
                    org.bukkit.event.entity.EntityPotionEffectEvent.Cause.PLUGIN);
            case "addPotionEffects" -> MobPotionEffects.addAll(api, (java.util.Collection<?>)args[0]);
            case "removePotionEffect" -> {
                MobPotionEffects.clear(api, java.util.Objects.requireNonNull((PotionEffectType)args[0]),
                        org.bukkit.event.entity.EntityPotionEffectEvent.Cause.PLUGIN);
                yield null;
            }
            case "clearActivePotionEffects" -> MobPotionEffects.clear(api, null,
                    org.bukkit.event.entity.EntityPotionEffectEvent.Cause.PLUGIN);
            case "hasPotionEffect" -> effect((PotionEffectType)args[0]) != null;
            case "getPotionEffect" -> effect((PotionEffectType)args[0]);
            case "getActivePotionEffects" -> activeEffects();
            case "getTrackedBy", "getTrackedPlayers" ->
                refresh() && world instanceof McWorld level ? MobViews.trackers(level, id) : Set.of();
            case "getChunk" -> {
                if (!refresh()) throw new IllegalStateException("Mob is no longer in a loaded chunk");
                yield world.getChunkAt((int) Math.floor(state[0]) >> 4, (int) Math.floor(state[2]) >> 4);
            }
            case "getNearbyEntities" -> {
                if (!refresh()) yield new ArrayList<>();
                var area = bounds().expand((double) args[0], (double) args[1], (double) args[2]);
                yield new ArrayList<>(world.getNearbyEntities(area, other -> !api.equals(other)));
            }
            case "getLastDamageCause" -> lastHit;
            case "getKiller" -> lastHit != null && lastHit.getDamageSource().getCausingEntity()
                    instanceof org.bukkit.entity.Player player ? player : null;
            case "isDead" -> dying || !sample();
            case "getHealth" -> !dying && sample() ? state[3] : 0d;
            case "getMaxHealth" -> {
                if (type == EntityType.SLIME) refresh();
                yield type == EntityType.SLIME && spawnOrigin == 7 ? 4d : maxHealth;
            }
            case "getSize" -> {
                if (type != EntityType.SLIME && type != EntityType.MAGMA_CUBE)
                    throw new UnsupportedOperationException("Size unavailable for " + type);
                refresh();
                yield type == EntityType.SLIME && spawnOrigin == 7 ? 2 : 1;
            }
            case "getX", "getY", "getZ" -> {
                sample();
                yield state[operation.charAt(3) - 'X'];
            }
            case "getLocation" -> {
                refresh();
                if (args == null || args.length == 0) yield new Location(world, state[0], state[1], state[2], yaw, pitch);
                Location output = (Location) args[0];
                if (output != null) {
                    output.setWorld(world);
                    output.setX(state[0]);
                    output.setY(state[1]);
                    output.setZ(state[2]);
                    output.setPitch(pitch);
                    output.setYaw(yaw);
                }
                yield output;
            }
            case "equals" -> proxy == args[0] || (args[0] != null && Proxy.isProxyClass(args[0].getClass()) &&
                    Proxy.getInvocationHandler(args[0]) instanceof CombatMob other && other.matches(world, id));
            case "hashCode" -> uuid.hashCode();
            case "toString" -> "Mob[" + name + ",id=" + id + "]";
            default -> {
                if (api instanceof org.bukkit.entity.Villager villager)
                    yield VillagerActions.invoke(villager,operation,args);
                throw new UnsupportedOperationException("Read-only mob handle: " + operation);
            }
        };
    }
}
