package com.mcchajian.rt.player;

import com.destroystokyo.paper.event.player.PlayerPickupExperienceEvent;
import com.mcchajian.rt.bukkit.BukkitBridge;
import com.mcchajian.rt.bukkit.McPlayer;
import com.mcchajian.rt.inventory.PlayerInventoryImpl;
import org.bukkit.GameMode;
import org.bukkit.event.player.PlayerExpChangeEvent;
import org.bukkit.event.player.PlayerExpCooldownChangeEvent;
import org.bukkit.event.player.PlayerItemMendEvent;

/** Host-tick XP pickup. No entity-pool slot or Java object is allocated per idle orb. */
public final class PlayerExperience {
    private PlayerExperience() {}

    public static long collect(McPlayer player, int id, int amount, int count,
                               double x, double y, double z, long most, long least,
                               long triggerMost, long triggerLeast) {
        return collect(player, id, amount, count, x, y, z, most, least, triggerMost, triggerLeast, 0);
    }

    public static long collect(McPlayer player, int id, int amount, int count,
                               double x, double y, double z, long most, long least,
                               long triggerMost, long triggerLeast, int source) {
        if (player == null || player.getHealth() <= 0 || player.getGameMode() == GameMode.SPECTATOR ||
                player.getExpCooldown() > 0 || amount <= 0 || count <= 0) return -1;
        final var plugins = BukkitBridge.pluginManager();
        final var orb = ExperienceOrbView.begin(player, id, amount, count, x, y, z, most, least,
                triggerMost, triggerLeast, source);
        try {
            if (plugins != null && PlayerPickupExperienceEvent.getHandlerList().getRegisteredListeners().length > 0) {
                final var event = new PlayerPickupExperienceEvent(player, orb.handle());
                plugins.call(event);
                if (event.isCancelled() || orb.count == 0 || orb.value <= 0) return orb.result(false);
            }
            player.changeExpCooldown(2, PlayerExpCooldownChangeEvent.ChangeReason.PICKUP_ORB);
            int award = mend(player, orb.value, orb);
            if (award > 0 && plugins != null && PlayerExpChangeEvent.getHandlerList().getRegisteredListeners().length > 0) {
                final var event = new PlayerExpChangeEvent(player, orb.handle(), award);
                plugins.call(event);
                award = event.getAmount();
            }
            if (award != 0) player.giveExp(award);
            orb.count = Math.max(0, orb.count - 1);
            return orb.result(true);
        } finally {
            orb.end();
        }
    }

    public static int applyMending(McPlayer player, int points) {
        if (points <= 0) return points;
        final var orb = ExperienceOrbView.synthetic(player, points);
        try {
            return mend(player, points, orb);
        } finally {
            orb.end();
        }
    }

    private static int mend(McPlayer player, int points, ExperienceOrbView orb) {
        final var inventory = (PlayerInventoryImpl) player.getInventory();
        final var plugins = BukkitBridge.pluginManager();
        // One API call to applyMending chooses one item. A real pickup can repair
        // multiple pieces, limited to the six equipment slots even if a listener
        // changes the repair amount to zero or keeps replacing damaged gear.
        for (int n = 0; points > 0 && n < (orb.id == 0 ? 1 : 6); ++n) {
            final var target = inventory.randomMendingTarget();
            if (target == null) break;
            final var stack = target.before().clone();
            int repair = (int) Math.min((long) points * 2, stack.getDurability());
            final int cost = repair / 2;
            if (plugins != null && PlayerItemMendEvent.getHandlerList().getRegisteredListeners().length > 0) {
                final var event = new PlayerItemMendEvent(player, stack, target.equipment(),
                        orb.handle(), repair, cost);
                plugins.call(event);
                if (event.isCancelled()) break;
                repair = event.getRepairAmount();
            }
            if (repair <= 0) break;
            stack.setDurability((short) Math.max(0, stack.getDurability() - repair));
            if (!inventory.publishMend(target, stack)) break;
            orb.mended = true;
            points -= cost;
        }
        return points;
    }
}
