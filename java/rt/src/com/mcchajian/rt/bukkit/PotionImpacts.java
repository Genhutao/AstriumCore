package com.mcchajian.rt.bukkit;

import com.mcchajian.rt.NativeBridge;
import com.mcchajian.rt.entity.MobViews;
import com.mcchajian.rt.entity.WireEntityUuid;
import com.mcchajian.rt.player.PlayerRegistry;
import io.papermc.paper.event.entity.WaterBottleSplashEvent;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Set;
import org.bukkit.GameMode;
import org.bukkit.Material;
import org.bukkit.Tag;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.data.Lightable;
import org.bukkit.damage.DamageSource;
import org.bukkit.damage.DamageType;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.LingeringPotion;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.ThrownPotion;
import org.bukkit.event.Event;
import org.bukkit.event.entity.EntityChangeBlockEvent;
import org.bukkit.event.entity.EntityPotionEffectEvent;
import org.bukkit.event.entity.EntityPotionEffectEvent.Cause;
import org.bukkit.event.entity.EntityRegainHealthEvent;
import org.bukkit.event.entity.EntityRegainHealthEvent.RegainReason;
import org.bukkit.event.entity.EntitySpawnEvent;
import org.bukkit.event.entity.LingeringPotionSplashEvent;
import org.bukkit.event.entity.PotionSplashEvent;
import org.bukkit.event.entity.ProjectileHitEvent;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.potion.PotionType;
import org.bukkit.util.BoundingBox;

/** Host-thread potion impact events and effect application for either hand. */
public final class PotionImpacts {
    private PotionImpacts() {}
    private static final Set<Integer> SPLASHING = new HashSet<>();
    private static final java.util.List<PotionEffectType> EFFECTS = java.util.List.of(PotionEffectType.values());

    private static void call(Event event) {
        var manager = BukkitBridge.pluginManager();
        if (manager != null) manager.call(event);
    }

    /** 0 ignores an entity contact, 1 consumes the bottle, 2 also emits its break effect. */
    public static int contact(int wire, int target, int x, int y, int z, int face) {
        McWorld.requireEntityThread();
        if (!SPLASHING.add(wire)) return 0;
        try {
            var hit = PlayerArrows.contactEvent(wire, target, x, y, z, face);
            if (hit == null || target > 0 && hit.isCancelled()) return 0;
            if (!(hit.getEntity() instanceof ThrownPotion potion) || !potion.isValid()) return 1;
            return applySplash(potion, hit) ? 2 : 1;
        } finally {
            SPLASHING.remove(wire);
        }
    }

    static void splash(ThrownPotion potion) {
        int id = potion.getEntityId();
        if (!SPLASHING.add(id)) return;
        try {
            if (applySplash(potion, new ProjectileHitEvent(potion)) && potion.isValid()) {
                try {
                    NativeBridge.splashPotion(id);
                } catch (UnsatisfiedLinkError olderHost) {
                    // The original host can remove the projectile but cannot emit this level event.
                }
            }
        } finally {
            SPLASHING.remove(id);
            if (potion.isValid()) potion.remove();
        }
    }

    public static void reset() {
        SPLASHING.clear();
        PotionCloudView.reset();
    }

    public static void cloud(int wire) { PotionCloudView.tick(wire); }

    static Entity source(McWorld world, int wire) {
        long[] row = NativeBridge.arrowSnapshot(world.dimensionId(), wire);
        if (row == null || row.length != 22 || (row[13] & ProjectileView.POTION) == 0) return null;
        return PotionCloudView.matches(row, 0) ? PotionCloudView.view(row, 0) : ProjectileView.byId(wire);
    }

    static boolean eligible(LivingEntity entity, World world) {
        if (entity == null || entity.getWorld() != world || !entity.isValid() || entity.isDead()
                || entity.getType() == EntityType.ENDER_DRAGON || entity.getType() == EntityType.WITHER) return false;
        return !(entity instanceof McPlayer player) || (player.getGameMode() != GameMode.SPECTATOR &&
                !PlayerTeleports.transferring(player) && PlayerRegistry.get(player.getNetworkEntityId()) == player);
    }

    static double intensity(BoundingBox origin, BoundingBox entity, double margin) {
        double x = Math.max(0, Math.max(origin.getMinX() - entity.getMaxX(), entity.getMinX() - origin.getMaxX()) - margin);
        double y = Math.max(0, Math.max(origin.getMinY() - entity.getMaxY(), entity.getMinY() - origin.getMaxY()) - margin);
        double z = Math.max(0, Math.max(origin.getMinZ() - entity.getMaxZ(), entity.getMinZ() - origin.getMaxZ()) - margin);
        return Math.max(0, 1 - Math.sqrt(x*x + y*y + z*z) / 4.);
    }

    private static boolean applySplash(ThrownPotion potion, ProjectileHitEvent hit) {
        if (potion.getPotionMeta().getBasePotionType() == PotionType.WATER) return water(potion, hit);
        if (potion instanceof LingeringPotion) {
            try (var cloud = PotionCloudView.propose(potion)) {
                if (cloud == null) return false;
                var event = new LingeringPotionSplashEvent(potion, hit.getHitEntity(), hit.getHitBlock(),
                        hit.getHitBlockFace(), cloud.handle);
                call(event);
                if (event.isCancelled() || !potion.isValid()) return false;
                if (!cloud.handle.isDead() && (event.allowsEmptyCreation() ||
                        cloud.handle.getBasePotionType() != null &&
                        !cloud.handle.getBasePotionType().getPotionEffects().isEmpty())) {
                    var spawn = new EntitySpawnEvent(cloud.handle);
                    call(spawn);
                    if (!spawn.isCancelled() && potion.isValid()) cloud.publish(event.allowsEmptyCreation());
                }
                return true;
            }
        }
        var targets = new LinkedHashMap<LivingEntity, Double>();
        var effects = potion.getEffects();
        var at = potion.getLocation();
        var box = potion.getBoundingBox();
        for (var target : potion.getWorld().getNearbyLivingEntities(at.add(0, .125, 0), 4.125, 2.125, 4.125)) {
            if (!eligible(target, potion.getWorld())) continue;
            double weight = target == hit.getHitEntity() ? 1 : intensity(box, target.getBoundingBox(), .3);
            if (weight > 0) targets.put(target, weight);
        }
        var event = new PotionSplashEvent(potion, hit.getHitEntity(), hit.getHitBlock(), hit.getHitBlockFace(), targets);
        call(event);
        if (event.isCancelled() || !potion.isValid()) return false;
        for (var target : event.getAffectedEntities()) {
            double weight = event.getIntensity(target);
            if (weight > 0) for (var effect : effects) {
                apply(potion, potion.getShooter() instanceof McPlayer player ? player : null,
                        target, effect, weight, weight, Cause.POTION_SPLASH);
            }
        }
        return true;
    }

    private static boolean water(ThrownPotion potion, ProjectileHitEvent hit) {
        var damage = new LinkedHashMap<LivingEntity, Double>();
        var extinguish = new LinkedHashSet<LivingEntity>();
        var rehydrate = new LinkedHashSet<LivingEntity>();
        var at = potion.getLocation();
        for (var target : potion.getWorld().getNearbyLivingEntities(at, 4.125, 2.125, 4.125)) {
            if (!eligible(target, potion.getWorld()) || target.getLocation().distanceSquared(at) >= 16) continue;
            switch (target.getType()) {
                case BLAZE, ENDERMAN, STRIDER, SNOW_GOLEM -> damage.put(target, 1d);
                case AXOLOTL -> rehydrate.add(target);
                default -> {}
            }
            if (target.getFireTicks() > 0) extinguish.add(target);
        }
        var event = new WaterBottleSplashEvent(potion, hit.getHitEntity(), hit.getHitBlock(), hit.getHitBlockFace(),
                damage, rehydrate, extinguish);
        call(event);
        if (event.isCancelled() || !potion.isValid()) return false;
        for (var target : event.getToDamage()) {
            if (eligible(target, potion.getWorld()) && potion.isValid())
                damage(potion, potion.getShooter() instanceof McPlayer player ? player : null, target, 1);
        }
        for (var target : event.getToExtinguish()) {
            if (eligible(target, potion.getWorld()) && potion.isValid()) target.setFireTicks(0);
        }
        if (hit.getHitBlock() != null && hit.getHitBlockFace() != null && !hit.isCancelled()) {
            var center = hit.getHitBlock().getRelative(hit.getHitBlockFace());
            putOut(potion, center);
            putOut(potion, hit.getHitBlock());
            for (var direction : new BlockFace[]{BlockFace.NORTH, BlockFace.EAST, BlockFace.SOUTH, BlockFace.WEST})
                putOut(potion, center.getRelative(direction));
        }
        return true;
    }

    private static void putOut(ThrownPotion potion, Block block) {
        if (!potion.isValid()) return;
        var type = block.getType();
        var previous = block.getBlockData();
        var next = previous.clone();
        if (type == Material.FIRE || type == Material.SOUL_FIRE) next = Material.AIR.createBlockData();
        else if ((type.name().endsWith("CANDLE") || type.name().endsWith("CANDLE_CAKE")
                || type == Material.CAMPFIRE || type == Material.SOUL_CAMPFIRE)
                && next instanceof Lightable light && light.isLit()) light.setLit(false);
        else return;
        var event = new EntityChangeBlockEvent(potion, block, next);
        call(event);
        if (!event.isCancelled() && potion.isValid() && block.getBlockData().matches(previous)) block.setBlockData(next);
    }

    static void drink(McPlayer player, PotionEffect effect) {
        apply(player, player, player, effect, 1, 1, Cause.POTION_DRINK);
    }

    private static boolean allowed(Entity direct, McPlayer owner, LivingEntity target, PotionEffectType type) {
        if (!(target instanceof McPlayer victim) || target == owner ||
                type.getCategory() != org.bukkit.potion.PotionEffectTypeCategory.HARMFUL) return true;
        if (owner == null) {
            var origin = direct instanceof ThrownPotion bottle ? bottle.getOwnerUniqueId() :
                    direct instanceof org.bukkit.entity.AreaEffectCloud cloud ? cloud.getOwnerUniqueId() : null;
            return origin == null || origin.equals(victim.getUniqueId()) || NativeBridge.worldPvpEnabled();
        }
        return NativeBridge.worldPvpEnabled() && PlayerMelee.permitsFriendlyFire(owner, victim);
    }

    static void apply(Entity direct, McPlayer owner, LivingEntity target, PotionEffect effect,
                      double scale, double power, Cause cause) {
        if (!direct.isValid() || !eligible(target, direct.getWorld())) return;
        var type = effect.getType();
        int amp = Math.clamp(effect.getAmplifier(), 0, 20);
        if (!allowed(direct, owner, target, type)) return;
        if (type == PotionEffectType.INSTANT_HEALTH || type == PotionEffectType.INSTANT_DAMAGE) {
            boolean heal = (type == PotionEffectType.INSTANT_HEALTH)
                    != Tag.ENTITY_TYPES_INVERTED_HEALING_AND_HARM.isTagged(target.getType());
            int amount = (int) (.5 + power * ((heal ? 4 : 6) << amp));
            if (amount > 0) {
                if (heal) heal(direct, target, amount);
                else damage(direct, owner, target, amount);
            }
            return;
        }
        int duration = (int) (.5 + effect.getDuration() * scale);
        if (duration <= 0 || (cause == Cause.POTION_SPLASH && duration <= 20)) return;
        if ((type == PotionEffectType.POISON || type == PotionEffectType.REGENERATION)
                && Tag.ENTITY_TYPES_IGNORES_POISON_AND_REGEN.isTagged(target.getType())) return;
        var next = new PotionEffect(type, duration, amp, effect.isAmbient(), effect.hasParticles(), effect.hasIcon());
        var current = target.getPotionEffect(type);
        boolean upgrade = current == null || amp > current.getAmplifier() ||
                (amp == current.getAmplifier() && !current.isInfinite() && duration > current.getDuration());
        var event = new EntityPotionEffectEvent(target, current, next, cause, current == null ?
                EntityPotionEffectEvent.Action.ADDED : EntityPotionEffectEvent.Action.CHANGED, upgrade);
        call(event);
        if (event.isCancelled() || (current != null && !event.isOverride()) ||
                !direct.isValid() || !eligible(target, direct.getWorld()) || !allowed(direct, owner, target, type)
                || !java.util.Objects.equals(current, target.getPotionEffect(type))) return;
        if (target instanceof McPlayer player) player.addPotionEffect(next, true);
        else {
            int kind = EFFECTS.indexOf(type);
            if (kind >= 0) NativeBridge.potionOnMob(direct.getEntityId(), target.getEntityId(), kind, duration, amp, 0);
        }
    }

    private static void damage(Entity direct, McPlayer owner, LivingEntity target, double amount) {
        if (target instanceof McPlayer player) {
            if (player.getGameMode() == GameMode.CREATIVE) return;
            var source = DamageSource.builder(direct == target ? DamageType.MAGIC : DamageType.INDIRECT_MAGIC);
            if (direct != target) {
                source.withDirectEntity(direct);
                if (owner != null) source.withCausingEntity(owner);
            }
            // Drinking already synchronizes the complete item-use transaction;
            // thrown potion damage bypasses the native melee health packet.
            double before = player.getHealth();
            if (player.damageFromSource(amount, source.build(), false) && direct != player) {
                double after = player.getHealth();
                if (after > 0 && after < before) player.sendHealthUpdate();
            }
        } else NativeBridge.potionOnMob(direct.getEntityId(), target.getEntityId(), -2, 0, 0, amount);
    }

    public static double regeneration(int dimension, int target) {
        McWorld.requireEntityThread();
        if (dimension < 0 || dimension > 2 || target <= 0) return 0;
        var world = BukkitBridge.world(dimension);
        var mob = MobViews.byUuid(world, WireEntityUuid.MOB.encode(target));
        if (mob == null || !eligible(mob, world) || mob.getHealth() >= mob.getMaxHealth()) return 0;
        var event = new EntityRegainHealthEvent(mob, 1, RegainReason.MAGIC_REGEN);
        call(event);
        return event.isCancelled() || !eligible(mob, world) ? 0 : event.getAmount();
    }

    private static void heal(Entity direct, LivingEntity target, double amount) {
        if (target instanceof McPlayer player) player.heal(amount, RegainReason.MAGIC);
        else if (target.getHealth() < target.getMaxHealth()) {
            var event = new EntityRegainHealthEvent(target, amount, RegainReason.MAGIC);
            call(event);
            if (!event.isCancelled() && direct.isValid() && eligible(target, direct.getWorld())
                    && event.getAmount() > 0 && Double.isFinite(event.getAmount()))
                NativeBridge.potionOnMob(direct.getEntityId(), target.getEntityId(), -1, 0, 0, event.getAmount());
        }
    }
}
