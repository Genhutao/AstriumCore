package com.mcchajian.rt.bukkit;

import com.mcchajian.rt.entity.CombatMob;
import io.papermc.paper.event.entity.EntityKnockbackEvent;
import org.bukkit.entity.LivingEntity;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityKnockbackByEntityEvent;
import org.bukkit.event.entity.EntityKnockbackEvent.KnockbackCause;
import org.bukkit.util.Vector;

/** Host-thread bridge between Bukkit final velocity and Paper velocity change. */
public final class CombatKnockback {
    private static final double[] CANCELLED = new double[0];

    private CombatKnockback() {}

    public static double[] dispatch(Object strike, boolean shield, double strength,
                                    double vx, double vy, double vz, double x, double y, double z) {
        var manager = BukkitBridge.pluginManager();
        if (manager == null || (EntityKnockbackEvent.getHandlerList().getRegisteredListeners().length == 0 &&
                EntityKnockbackByEntityEvent.getHandlerList().getRegisteredListeners().length == 0)) return null;
        var event = strike instanceof PlayerMelee melee ? melee.event() : ((PlayerProtection) strike).event();
        if (!(event instanceof EntityDamageByEntityEvent hit)) return null;
        var target = shield ? hit.getDamager() : hit.getEntity();
        var source = shield ? hit.getEntity() : hit.getDamager();
        if (!(target instanceof LivingEntity living)) return null;

        return dispatch(living, source, strength, new Vector(vx, vy, vz), new Vector(x, y, z),
                shield ? KnockbackCause.SHIELD_BLOCK : KnockbackCause.ENTITY_ATTACK,
                shield ? EntityKnockbackEvent.Cause.SHIELD_BLOCK : EntityKnockbackEvent.Cause.ENTITY_ATTACK);
    }

    static double[] explosion(LivingEntity living, LivingEntity source, Vector previous, Vector change) {
        if (BukkitBridge.pluginManager() == null) return null;
        return dispatch(living, source, change.length(), previous, change, KnockbackCause.EXPLOSION,
                EntityKnockbackEvent.Cause.EXPLOSION);
    }

    private static double[] dispatch(LivingEntity living, org.bukkit.entity.Entity source, double strength,
                                     Vector previous, Vector change, KnockbackCause bukkitCause,
                                     EntityKnockbackEvent.Cause paperCause) {
        var manager = BukkitBridge.pluginManager();
        if (manager == null) return null;
        var saved = CombatMob.duringKnockback(living, previous);
        try {
            var bukkit = new EntityKnockbackByEntityEvent(living, source,
                    bukkitCause, strength, change, previous.clone().add(change));
            manager.call(bukkit);
            var paper = new com.destroystokyo.paper.event.entity.EntityKnockbackByEntityEvent(living, source,
                    paperCause, (float) strength, bukkit.getFinalKnockback().subtract(previous));
            paper.setCancelled(bukkit.isCancelled());
            manager.call(paper);
            if (paper.isCancelled()) return CANCELLED;
            var result = paper.getKnockback();
            if (!Double.isFinite(result.getX()) || !Double.isFinite(result.getY()) ||
                    !Double.isFinite(result.getZ())) return CANCELLED;
            return new double[]{result.getX(), result.getY(), result.getZ()};
        } finally {
            CombatMob.duringKnockback(living, saved);
        }
    }
}
