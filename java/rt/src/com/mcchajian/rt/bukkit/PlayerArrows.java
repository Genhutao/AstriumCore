package com.mcchajian.rt.bukkit;

import com.destroystokyo.paper.event.player.PlayerReadyArrowEvent;
import com.mcchajian.rt.entity.MobViews;
import com.mcchajian.rt.entity.WireEntityUuid;
import com.mcchajian.rt.inventory.PlayerInventoryImpl;
import com.mcchajian.rt.inventory.PlayerInventoryImpl.CombatItem;
import com.mcchajian.rt.inventory.PlayerInventoryImpl.HandSlot;
import com.mcchajian.rt.player.PlayerRegistry;
import java.lang.reflect.Proxy;
import java.util.UUID;
import java.util.function.Consumer;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Sound;
import org.bukkit.SoundCategory;
import org.bukkit.block.BlockFace;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.AbstractArrow.PickupStatus;
import org.bukkit.entity.AbstractArrow;
import org.bukkit.entity.Arrow;
import org.bukkit.entity.SpectralArrow;
import org.bukkit.entity.ThrownExpBottle;
import org.bukkit.event.entity.ExpBottleEvent;
import org.bukkit.event.entity.EntityPotionEffectEvent;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.Item;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Projectile;
import org.bukkit.event.entity.EntityShootBowEvent;
import org.bukkit.event.entity.ProjectileHitEvent;
import org.bukkit.event.entity.ProjectileLaunchEvent;
import org.bukkit.event.player.PlayerPickupArrowEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.util.Vector;

/** Draw, launch and contact callbacks run on the host tick, never an IO worker. */
public final class PlayerArrows {
    private PlayerArrows() {}

    record Aim(float yaw, float pitch, float initialYaw, float initialPitch) {
        void apply(Location eye) {
            if (Float.isFinite(yaw) && Float.isFinite(pitch) &&
                    eye.getYaw() == initialYaw && eye.getPitch() == initialPitch) {
                eye.setYaw(yaw);
                eye.setPitch(pitch);
            }
        }
    }

    static boolean ready(McPlayer player, McWorld world, GameMode mode) {
        return player != null && player.getHealth() > 0 && player.getWorld() == world &&
                player.getGameMode() == mode && mode != GameMode.SPECTATOR && player.isOnline() &&
                PlayerRegistry.get(player.getNetworkEntityId()) == player && !PlayerTeleports.transferring(player);
    }

    static HandSlot choose(McPlayer player, CombatItem bow, PlayerInventoryImpl inventory) {
        var plugins = BukkitBridge.pluginManager();
        for (var candidate : inventory.plainArrows(bow)) {
            if (plugins != null && PlayerReadyArrowEvent.getHandlerList().getRegisteredListeners().length != 0) {
                var ready = new PlayerReadyArrowEvent(player,bow.before().clone(),candidate.proposal());
                plugins.call(ready);
                if (ready.isCancelled() || !inventory.currentHandSlot(candidate)) continue;
            }
            return candidate;
        }
        return null;
    }

    static boolean launchAllowed(AbstractArrow arrow) { return launchAllowed((Projectile) arrow); }

    static boolean launchAllowed(Projectile arrow) {
        var event = new ProjectileLaunchEvent(arrow);
        var plugins = BukkitBridge.pluginManager();
        if (plugins != null) plugins.call(event);
        return !event.isCancelled() && !arrow.isDead();
    }

    static void release(McPlayer player, CombatItem bow, EquipmentSlot hand, GameMode mode,
                        McWorld world, int held, Aim aim) {
        float charge = held / 20f;
        float force = Math.min(1f,(charge * charge + 2f * charge) / 3f);
        if (force < .1f || !ready(player,world,mode)) return;
        var inventory = PlayerProtection.inventory(player);
        var ammo = choose(player,bow,inventory);
        boolean creative = mode == GameMode.CREATIVE;
        if ((!creative && ammo == null) || !inventory.matchesEquipment(bow) || !ready(player,world,mode)) return;
        boolean spectral = ammo != null && ammo.before().getType() == Material.SPECTRAL_ARROW;
        boolean consume = !creative && (spectral || PlayerProtection.level(bow,Enchantment.INFINITY) == 0);
        int power = PlayerProtection.level(bow,Enchantment.POWER);
        double base = 2 + (power == 0 ? 0 : .5 * (power + 1));
        int flags = (consume ? ProjectileView.PICKUP : ProjectileView.CREATIVE)
                | (spectral ? ProjectileView.SPECTRAL : 0)
                | (force >= 1 ? ProjectileView.CRITICAL : 0)
                | (PlayerProtection.level(bow,Enchantment.FLAME) > 0 ? ProjectileView.FIRE : 0);
        var eye = player.getEyeLocation().subtract(0,.1,0);
        if (aim != null) aim.apply(eye);
        Vector velocity = eye.getDirection().multiply(force * 3);
        var plugins = BukkitBridge.pluginManager();
        try (var candidate = ProjectileView.reserve(player,eye,velocity,bow.before(),base,flags,
                PlayerProtection.level(bow,Enchantment.PUNCH))) {
            if (candidate == null) return;
            var arrow = (AbstractArrow) candidate.handle();
            var projectileItem = ammo == null ? new ItemStack(Material.ARROW) : ammo.proposal();
            var shoot = new EntityShootBowEvent(player,bow.before().clone(),projectileItem,arrow,hand,force,consume);
            if (plugins != null) plugins.call(shoot);
            if (shoot.isCancelled() || !ready(player,world,mode) || !inventory.matchesEquipment(bow) ||
                    (ammo != null && !inventory.currentHandSlot(ammo))) return;
            final boolean chargeAmmo = !creative && shoot.shouldConsumeItem();
            final boolean own = shoot.getProjectile() == arrow;
            if (own) {
                if (arrow.isDead()) return;
                if (!chargeAmmo && arrow.getPickupStatus() == PickupStatus.ALLOWED)
                    arrow.setPickupStatus(PickupStatus.CREATIVE_ONLY);
                else if (chargeAmmo && !consume && arrow.getPickupStatus() == PickupStatus.CREATIVE_ONLY)
                    arrow.setPickupStatus(PickupStatus.ALLOWED);
                if (!launchAllowed(arrow)) return;
            } else if (!(shoot.getProjectile() instanceof Projectile replacement) ||
                    !replacement.isValid() || replacement.getWorld() != world) return;
            if (!ready(player,world,mode) || !inventory.matchesEquipment(bow) ||
                    (ammo != null && !inventory.currentHandSlot(ammo))) return;
            var replacement = PlayerProtection.preparedWear(player,bow,1,false);
            if (!ready(player,world,mode) || !inventory.commitBow(bow,ammo,chargeAmmo,replacement,
                    () -> !own || candidate.publish())) return;
            if (replacement == null) PlayerProtection.broken(player,bow);
            world.playSound(player.getLocation(),Sound.ENTITY_ARROW_SHOOT,SoundCategory.PLAYERS,1f,
                    1f / 1.2f + force * .5f);
        }
    }

    @SuppressWarnings({"rawtypes","unchecked"})
    static Projectile launch(McPlayer player, Class type, Vector velocity, Consumer setup) {
        McWorld.requireEntityThread();
        var thrown = PlayerThrowables.forType(type);
        if (thrown != null) return thrown.api(player,velocity,setup);
        if (type != Arrow.class && type != SpectralArrow.class)
            throw new UnsupportedOperationException("Unsupported projectile: " + type);
        var mode = player.getGameMode();
        if (!(player.getWorld() instanceof McWorld world) || !ready(player,world,mode)) return null;
        var eye = player.getEyeLocation().subtract(0,.1,0);
        if (velocity == null) velocity = eye.getDirection().multiply(3);
        int flags = type == SpectralArrow.class ? ProjectileView.SPECTRAL : 0;
        try (var candidate = ProjectileView.reserve(player,eye,velocity,null,2,flags,0)) {
            if (candidate == null) return null;
            var arrow = (AbstractArrow) candidate.handle();
            if (setup != null) setup.accept(arrow);
            return !arrow.isDead() && launchAllowed(arrow) && ready(player,world,mode) && candidate.publish()
                    ? arrow : null;
        }
    }

    static LivingEntity target(Projectile arrow,int id) {
        if (id <= 0 || !(arrow.getWorld() instanceof McWorld world)) return null;
        var player = PlayerRegistry.get(id);
        if (player != null) return player.getWorld() == world ? player : null;
        return MobViews.byUuid(world,WireEntityUuid.MOB.encode(id));
    }

    private static final BlockFace[] FACES = {
        BlockFace.DOWN,BlockFace.UP,BlockFace.NORTH,BlockFace.SOUTH,BlockFace.WEST,BlockFace.EAST
    };

    static ProjectileHitEvent contactEvent(int id,int entity,int x,int y,int z,int face) {
        var arrow = ProjectileView.byId(id);
        if (arrow == null) return null;
        org.bukkit.entity.Entity victim = target(arrow,entity);
        if (entity > 0 && victim == null && arrow.getWorld() instanceof McWorld world) {
            victim = CrystalView.byId(world, entity);
            if (victim == null) victim = ShipFrameView.byId(world, entity);
        }
        if (entity > 0 && victim == null) return null;
        if (arrow instanceof AbstractArrow && victim instanceof McPlayer target && arrow.getShooter() instanceof McPlayer shooter
                && !PlayerMelee.permitsFriendlyFire(target, shooter)) return null;
        var event = new ProjectileHitEvent(arrow,victim,entity == 0 ? arrow.getWorld().getBlockAt(x,y,z) : null,
                face >= 0 && face < FACES.length ? FACES[face] : null);
        var plugins = BukkitBridge.pluginManager();
        if (plugins != null) plugins.call(event);
        return event;
    }

    /**
     * Bit 33 confirms the impact, bit 32 requests the splash, low bits carry XP.
     * A cancelled entity hit lets the projectile continue. Cancelling interaction
     * with a solid block still breaks the bottle, as in the server hit pipeline.
     */
    public static long bottleImpact(int id,int entity,int x,int y,int z,int face) {
        var hit = contactEvent(id,entity,x,y,z,face);
        if (hit == null || !(hit.getEntity() instanceof ThrownExpBottle bottle) || !bottle.isValid()
                || (entity != 0 && hit.isCancelled())) return 0;
        var random = java.util.concurrent.ThreadLocalRandom.current();
        var event = new ExpBottleEvent(bottle, hit.getHitEntity(), hit.getHitBlock(), hit.getHitBlockFace(),
                3 + random.nextInt(5) + random.nextInt(5));
        var plugins = BukkitBridge.pluginManager();
        if (plugins != null) plugins.call(event);
        if (!bottle.isValid()) return 0;
        // In Paper these two fields determine the result independently. To
        // suppress the reward a listener sets the experience to zero.
        return (1L << 33) | (event.getShowEffect() ? 1L << 32 : 0) | Math.max(0,event.getExperience());
    }

    /** Impact callbacks may change the proposed count and species before any pool slot is reserved. */
    public static byte[] hatch(int id) {
        if (!(ProjectileView.byId(id) instanceof org.bukkit.entity.Egg egg) || !egg.isValid()) return null;
        var random = java.util.concurrent.ThreadLocalRandom.current();
        boolean hatching = random.nextInt(8) == 0;
        byte count = (byte)(!hatching ? 0 : random.nextInt(32) == 0 ? 4 : 1);
        var type = EntityType.CHICKEN;
        var plugins = BukkitBridge.pluginManager();
        if (plugins != null && egg.getShooter() instanceof org.bukkit.entity.Player player) {
            var playerEvent = new org.bukkit.event.player.PlayerEggThrowEvent(player,egg,hatching,count,type);
            plugins.call(playerEvent);
            if (!egg.isValid()) return null;
            hatching = playerEvent.isHatching();
            count = hatching ? playerEvent.getNumHatches() : 0;
            type = playerEvent.getHatchingType();
        }
        if (plugins != null) {
            var hatch = new com.destroystokyo.paper.event.entity.ThrownEggHatchEvent(egg,hatching,count,type);
            plugins.call(hatch);
            if (!egg.isValid()) return null;
            hatching = hatch.isHatching();
            count = hatch.getNumHatches();
            type = hatch.getHatchingType();
        }
        if (!hatching || count <= 0 || !type.isAlive() || !type.isSpawnable()) return null;
        var contract = type.getEntityClass();
        if (contract == null) return null;
        byte[] name = type.getKey().getKey().getBytes(java.nio.charset.StandardCharsets.US_ASCII);
        byte[] result = new byte[2 + name.length];
        result[0] = count;
        result[1] = (byte)(org.bukkit.entity.Ageable.class.isAssignableFrom(contract) ? 1 : 0);
        System.arraycopy(name,0,result,2,name.length);
        return result;
    }

    public static boolean contact(int id,int entity,int x,int y,int z,int face) {
        var event = contactEvent(id,entity,x,y,z,face);
        if (event == null) return false;
        var arrow = event.getEntity();
        if (event.isCancelled() || !arrow.isValid()) return false;
        if (arrow instanceof org.bukkit.entity.EnderPearl pearl) PlayerPearls.impact(pearl);
        return true;
    }

    public static PlayerMelee damage(int id,int source,int entity,int resistance) {
        return damage(id, source, entity, resistance, 0);
    }

    public static PlayerMelee damage(int id, int source, int entity, int resistance, int part) {
        var arrow = ProjectileView.byId(id);
        if (!(arrow instanceof AbstractArrow || arrow instanceof org.bukkit.entity.Egg ||
                arrow instanceof org.bukkit.entity.Snowball)) return null;
        var player = PlayerRegistry.get(source);
        if (player == null || arrow.getShooter() != player ||
                !ready(player,(McWorld)arrow.getWorld(),player.getGameMode())) return null;
        var victim = target(arrow,entity);
        if (victim == null || victim == player || !victim.isValid() || victim.isDead()) return null;
        if (victim instanceof McPlayer other && (other.getGameMode() == GameMode.SPECTATOR ||
                other.getGameMode() == GameMode.CREATIVE || other.isInvulnerable() ||
                PlayerTeleports.transferring(other) || !player.canSee(other)
                || !PlayerMelee.permitsFriendlyFire(player, other))) return null;
        if (part < 0 || part > 8 || (part > 0 && !(victim instanceof org.bukkit.entity.EnderDragon))) return null;
        return new PlayerMelee(victim, player, arrow, resistance, part);
    }

    // A positive return tells the native host to commit the effect to this
    // exact mob slot. Players use their existing potion store and expiry index.
    static boolean illuminate(SpectralArrow arrow, LivingEntity target) {
        int ticks = arrow.getGlowingTicks();
        if (ticks <= 0) return false;
        return applyEffect(arrow, target, new PotionEffect(PotionEffectType.GLOWING,ticks,0))
                && !(target instanceof McPlayer);
    }

    static boolean applyEffect(AbstractArrow arrow, LivingEntity target, PotionEffect next) {
        if (target.isDead() || !target.isValid() || target.getWorld() != arrow.getWorld()) return false;
        var previous = target.getPotionEffect(next.getType());
        int ticks = next.getDuration();
        boolean improve = previous == null || (!previous.isInfinite() && previous.getAmplifier() == 0
                && previous.getDuration() < ticks);
        var event = new EntityPotionEffectEvent(target,previous,next,EntityPotionEffectEvent.Cause.ARROW,
                previous == null ? EntityPotionEffectEvent.Action.ADDED : EntityPotionEffectEvent.Action.CHANGED,
                improve);
        var plugins = BukkitBridge.pluginManager();
        if (plugins != null) plugins.call(event);
        if (event.isCancelled() || (previous != null && !event.isOverride()) ||
                !arrow.isValid() || (arrow instanceof SpectralArrow spectral && spectral.getGlowingTicks() != ticks) ||
                target.isDead() || !target.isValid() || target.getWorld() != arrow.getWorld() ||
                !java.util.Objects.equals(previous,target.getPotionEffect(next.getType()))) return false;
        if (!(target instanceof McPlayer player)) return true;
        return ready(player,(McWorld)arrow.getWorld(),player.getGameMode()) && player.addPotionEffect(next,true);
    }

    static void ignite(AbstractArrow arrow, McPlayer player) {
        var event = new org.bukkit.event.entity.EntityCombustByEntityEvent(arrow, player, 5f);
        var plugins = BukkitBridge.pluginManager();
        if (plugins != null) plugins.call(event);
        float duration = event.getDuration();
        if (event.isCancelled() || !Float.isFinite(duration) || duration <= 0 || player.isDead() ||
                player.getWorld() != arrow.getWorld() || PlayerTeleports.transferring(player) ||
                PlayerRegistry.get(player.getNetworkEntityId()) != player) return;
        int ticks = (int)Math.ceil(duration * 20d);
        if (player.getFireTicks() < ticks) player.setFireTicks(ticks);
    }

    /** The event's temporary Item is not a second world entity or a real drop-pool slot. */
    private static final class Pickup {
        private ItemStack stack;
        Pickup(AbstractArrow arrow) { stack = arrow.getItemStack(); }
        private final UUID uuid = UUID.randomUUID();
        private boolean removed;
        Item item(AbstractArrow arrow) {
            return (Item)Proxy.newProxyInstance(Item.class.getClassLoader(),new Class<?>[]{Item.class},
                    (proxy,method,args) -> switch (method.getName()) {
                        case "getItemStack" -> stack;
                        case "setItemStack" -> { stack = args[0] == null ? null : ((ItemStack)args[0]).clone(); yield null; }
                        case "getEntityId" -> -1;
                        case "getUniqueId" -> uuid;
                        case "getType" -> EntityType.ITEM;
                        case "getWorld" -> arrow.getWorld();
                        case "getLocation" -> args == null ? arrow.getLocation() : arrow.getLocation((Location)args[0]);
                        case "remove" -> { removed = true; yield null; }
                        case "isValid","isInWorld" -> false;
                        case "isDead" -> removed;
                        case "equals" -> proxy == args[0];
                        case "hashCode" -> System.identityHashCode(proxy);
                        case "toString" -> "PickupArrow[" + uuid + "]";
                        default -> throw new UnsupportedOperationException("Pickup item: " + method.getName());
                    });
        }
    }

    public static boolean pickup(int id,int picker) {
        if (!(ProjectileView.byId(id) instanceof AbstractArrow arrow)) return false;
        var player = PlayerRegistry.get(picker);
        if (player == null || !arrow.isInBlock()) return false;
        final var world = (McWorld)arrow.getWorld();
        final var mode = player.getGameMode();
        if (!ready(player,world,mode)) return false;
        if (arrow.getPickupStatus() == PickupStatus.CREATIVE_ONLY) return mode == GameMode.CREATIVE;
        if (arrow.getPickupStatus() != PickupStatus.ALLOWED) return false;
        var item = new Pickup(arrow);
        var inventory = PlayerProtection.inventory(player);
        if (inventory.storageCapacityFor(item.stack) <= 0) return false;
        var event = new PlayerPickupArrowEvent(player,item.item(arrow),arrow);
        var plugins = BukkitBridge.pluginManager();
        if (plugins != null) plugins.call(event);
        if (event.isCancelled() || item.removed || item.stack == null || item.stack.isEmpty() ||
                item.stack.getAmount() != 1 || item.stack.isModItem() || !ready(player,world,mode) ||
                !arrow.isValid() || !arrow.isInBlock() || arrow.getPickupStatus() != PickupStatus.ALLOWED ||
                player.getLocation().distanceSquared(arrow.getLocation()) > 12) return false;
        return inventory.giveToStorage(item.stack.clone()) == 0;
    }
}
