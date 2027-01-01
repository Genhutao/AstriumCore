package com.mcchajian.rt.bukkit;

import com.mcchajian.rt.NativeBridge;
import com.mcchajian.rt.entity.CombatMob;
import com.mcchajian.rt.entity.MobViews;
import com.mcchajian.rt.entity.WireEntityUuid;
import com.mcchajian.rt.inventory.MobHeadSlot;
import org.bukkit.event.entity.EntityCombustEvent;

/** Native daylight, weather, openness and chance checks have already succeeded. */
public final class MobSunlight {
    private MobSunlight() {}

    private static boolean bare(byte[] slot) {
        return slot != null && slot.length == 1 && slot[0] == 0;
    }

    public static int apply(int dimension, int wire, int wear) {
        if (dimension != 0 || wire <= 0 || wear < 0 || wear > 1) return 0;
        byte[] helmet = NativeBridge.mobHead(dimension, wire, 0, null);
        if (!bare(helmet)) {
            if (helmet != null && wear != 0) {
                byte[] replacement = MobHeadSlot.damage(helmet);
                if (replacement != null) NativeBridge.mobHead(dimension, wire, 1, replacement);
            }
            return 0;
        }
        var plugins = BukkitBridge.pluginManager();
        if (plugins == null || EntityCombustEvent.getHandlerList().getRegisteredListeners().length == 0) {
            return 160;
        }
        var world = BukkitBridge.world(dimension);
        var mob = MobViews.byUuid(world, WireEntityUuid.MOB.encode(wire));
        if (mob == null || CombatMob.fireImmune(mob.getType()) || mob.isDead()) return 0;
        var event = new EntityCombustEvent(mob, 8f);
        plugins.call(event);
        if (event.isCancelled() || !mob.isValid() || mob.isDead() || mob.getWorld() != world) return 0;
        byte[] flag = NativeBridge.mobHead(dimension, wire, 2, null);
        if (flag == null || flag.length != 1 || flag[0] == 0 ||
                !bare(NativeBridge.mobHead(dimension, wire, 0, null))) return 0;
        return FireballEvents.fireTicks(event.getDuration());
    }
}
