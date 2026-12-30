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

        var previous = new Vector(vx, vy, vz);
        var change = new Vector(x, y, z);
        var saved = CombatMob.duringKnockback(living, previous);
        try {
            var bukkit = new EntityKnockbackByEntityEvent(living, source,
                    shield ? KnockbackCause.SHIELD_BLOCK : KnockbackCause.ENTITY_ATTACK,
                    strength, change, previous.clone().add(change));
            manager.call(bukkit);
            var paper = new com.destroystokyo.paper.event.entity.EntityKnockbackByEntityEvent(living, source,
                    shield ? EntityKnockbackEvent.Cause.SHIELD_BLOCK : EntityKnockbackEvent.Cause.ENTITY_ATTACK,
                    (float) strength, bukkit.getFinalKnockback().subtract(previous));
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
