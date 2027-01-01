package com.mcchajian.rt.bukkit;

import com.destroystokyo.paper.event.entity.EndermanAttackPlayerEvent;
import com.destroystokyo.paper.event.entity.EndermanEscapeEvent;
import com.destroystokyo.paper.event.entity.EndermanEscapeEvent.Reason;
import java.lang.reflect.Proxy;
import org.bukkit.Location;
import org.bukkit.entity.Enderman;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.entity.EntityTargetEvent;
import org.bukkit.event.entity.EntityTargetEvent.TargetReason;
import org.bukkit.event.entity.EntityTargetLivingEntityEvent;
import org.bukkit.event.entity.EntityTeleportEvent;

public final class EndermanTest {
    private static void check(boolean condition, String name) {
        if (!condition) throw new AssertionError(name);
    }

    private static <T> T stub(Class<T> type) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (p, m, a) -> null));
    }

    public static void main(String[] args) {
        var reasons = new Reason[]{Reason.INDIRECT, Reason.STARE, null, Reason.DROWN, Reason.RUNAWAY, Reason.CRITICAL_HIT};
        var actor = stub(Enderman.class);
        var viewer = stub(Player.class);
        for (int code = 0; code < reasons.length; ++code) {
            check(reasons[code] == EndermanActions.reason(code), "escape code " + code);
            if (reasons[code] == null) continue;
            var escape = new EndermanEscapeEvent(actor, reasons[code]);
            check(escape.getReason() == reasons[code] && !escape.isCancelled() && escape.getEntity() == actor &&
                    escape.getHandlers() == EndermanEscapeEvent.getHandlerList(), "escape " + code);
            escape.setCancelled(true);
            check(escape.isCancelled(), "escape veto");
        }
        var stare = new EndermanAttackPlayerEvent(actor, viewer);
        check(stare.getPlayer() == viewer && stare.getEntity() == actor &&
                stare.getHandlers() == EndermanAttackPlayerEvent.getHandlerList(), "stare");
        stare.setCancelled(true);
        check(stare.isCancelled(), "disguised");
        stare.setCancelled(false);
        check(!stare.isCancelled(), "force stare");
        var target = new EntityTargetLivingEntityEvent(actor, viewer, TargetReason.CLOSEST_PLAYER);
        EntityTargetEvent raw = target;
        check(target.getEntity() == actor && raw.getTarget() == viewer &&
                raw.getHandlers() == EntityTargetEvent.getHandlerList(), "target");
        raw.setTarget(stub(Entity.class));
        check(target.getTarget() == viewer, "nonliving replacement ignored");
        raw.setTarget(null);
        check(target.getTarget() == null, "target cleared");
        var destination = new Location(null, 10, 20, 30);
        var move = new EntityTeleportEvent(actor, destination, destination);
        check(move.getEntity() == actor && move.getHandlers() == EntityTeleportEvent.getHandlerList(), "teleport");
        move.setFrom(destination);
        move.setTo(destination);
        destination.setZ(-30);
        check(move.getFrom().getZ() == 30 && move.getTo().getZ() == 30, "location copy");
        move.setTo(null);
        check(move.getTo() == null, "null target");
        check(EndermanActions.validCoordinates(30_000_000, 0, -30_000_000) &&
                !EndermanActions.validCoordinates(Double.NaN, 0, 0) &&
                !EndermanActions.validCoordinates(1, Double.NEGATIVE_INFINITY, 0) &&
                !EndermanActions.validCoordinates(1, 1, 30_000_001), "bounds");
        System.out.println("PASS Enderman gaze, escape, living target events and teleport copies");
    }
}
