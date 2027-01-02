package com.mcchajian.rt.bukkit;

import com.mcchajian.rt.NativeBridge;
import com.mcchajian.rt.entity.McItem;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.attribute.Attribute;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.LivingEntity;
import org.bukkit.util.Vector;

/** A trigger-only explosion. No attack, health change, block loot or XP. */
final class TrialWind {
    private TrialWind() {}

    static void burst(TrialEffects.Result source) {
        float radius = 3f + 2f * ThreadLocalRandom.current().nextFloat();
        Location center = source.at().clone().add(0, source.height() * .5, 0);
        McWorld world = source.world();
        int cx = center.getBlockX() >> 4, cz = center.getBlockZ() >> 4;
        if (!world.isChunkLoaded(cx,cz)) return;
        int[] cells = NativeBridge.trialWindBlocks(world.dimensionId(), center.getX(), center.getY(), center.getZ(),
                radius, ThreadLocalRandom.current().nextLong());
        var pushed = new HashMap<McPlayer,Vector>();
        double reach = radius * 2.;
        for (Entity target : world.getNearbyEntities(center,reach,reach,reach)) {
            if (target.getEntityId() == source.source().getEntityId() || !target.isValid() || target.isDead() ||
                    target.getType() == EntityType.ENDER_DRAGON || target.getWorld() != world) continue;
            if (!(target instanceof LivingEntity || target instanceof McItem)) continue;
            if (target instanceof McPlayer player && (player.isFlying() || player.getGameMode() == GameMode.SPECTATOR)) continue;
            impulse(source,target,center,reach,pushed);
        }
        int triggered = TrialWindBlocks.apply(source,center,cells);
        byte[] quiet = null;
        for (var viewer : world.getPlayers()) {
            if (!(viewer instanceof McPlayer player) || !player.isOnline() || player.getWorld() != world ||
                    player.getLocation().distanceSquared(center) >= 4096.) continue;
            var change = pushed.get(player);
            if (change == null && quiet == null) quiet = EffectWire.breeze(center,radius,triggered,null);
            byte[] packet = change == null ? quiet : EffectWire.breeze(center,radius,triggered,change);
            NativeBridge.sendPlayPacketInChunk(player.getNetworkEntityId(),world.dimensionId(),cx,cz,0x24,packet);
        }
    }

    private static void impulse(TrialEffects.Result source, Entity target, Location center, double reach,
                                Map<McPlayer,Vector> pushed) {
        var world = source.world();
        Location feet = target.getLocation();
        double distance = feet.distance(center);
        if (distance >= reach) return;
        double width = target instanceof McItem ? .25 : target.getWidth();
        double height = target instanceof McItem ? .25 : target.getHeight();
        double seen = NativeBridge.trialExposure(world.dimensionId(),center.getX(),center.getY(),center.getZ(),
                feet.getX(),feet.getY(),feet.getZ(),width,height);
        if (!(seen > 0)) return;
        double power = (1. - distance / reach) * seen;
        if (target instanceof McPlayer player)
            power *= 1. - Math.clamp(PlayerProtection.attribute(player,Attribute.EXPLOSION_KNOCKBACK_RESISTANCE),0.,1.);
        if (!(power > 0)) return;
        double eye = target instanceof LivingEntity living ? living.getEyeHeight() : height * .85;
        var direction = feet.toVector().subtract(center.toVector());
        direction.setY(direction.getY() + eye);
        if (direction.lengthSquared() < 1.e-12) return;
        Vector before = target.getVelocity();
        Vector delta = direction.normalize().multiply(power);
        if (target instanceof LivingEntity living) {
            var edited = CombatKnockback.explosion(living, source.source(), before, delta);
            if (edited != null) {
                if (edited.length != 3) return;
                delta = new Vector(edited[0],edited[1],edited[2]);
            }
        }
        // A listener may have moved the target or replaced its motion.
        if (!target.isValid() || target.isDead() || target.getWorld() != world ||
                target.getLocation().distanceSquared(feet) > 1.e-10 || !target.getVelocity().equals(before)) return;
        Vector next = new Vector(clamp(before.getX()+delta.getX()),clamp(before.getY()+delta.getY()),
                                 clamp(before.getZ()+delta.getZ()));
        if (target instanceof McPlayer player) {
            if (player.isFlying() || player.getGameMode() == GameMode.SPECTATOR) return;
            player.setVelocity(next);
            pushed.put(player,next.clone().subtract(before));
        } else if (target instanceof McItem item) {
            item.setVelocity(next);
        } else {
            NativeBridge.trialMobMotion(world.dimensionId(),target.getEntityId(),
                    before.getX(),before.getY(),before.getZ(),next.getX(),next.getY(),next.getZ());
        }
    }

    private static double clamp(double value) { return Math.clamp(value,-3.2,3.2); }
}
