package com.mcchajian.rt.bukkit;

import com.mcchajian.rt.player.PlayerRegistry;
import java.util.ArrayList;
import java.util.List;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Sound;
import org.bukkit.SoundCategory;
import org.bukkit.damage.DamageSource;
import org.bukkit.damage.DamageType;
import org.bukkit.entity.EnderPearl;

/** Ender pearls share the native projectile lifecycle. Teleport cost follows a successful arrival. */
final class PlayerPearls {
    private PlayerPearls() {}

    private static boolean online(McPlayer owner) {
        return owner.isOnline() && !owner.isDead() && owner.getHealth() > 0 &&
                owner.getGameMode() != GameMode.SPECTATOR && !owner.isSleeping() &&
                !PlayerTeleports.transferring(owner) && PlayerRegistry.get(owner.getNetworkEntityId()) == owner;
    }

    static List<EnderPearl> owned(McPlayer owner) {
        McWorld.requireEntityThread();
        var result = new ArrayList<EnderPearl>();
        for (int dimension = 0; dimension < 3; ++dimension) {
            var world = BukkitBridge.world(dimension);
            if (world == null) continue;
            for (var entry : ProjectileView.snapshot(world,null,false)) {
                if (entry instanceof EnderPearl pearl && owner.getUniqueId().equals(pearl.getOwnerUniqueId()))
                    result.add(pearl);
            }
        }
        return List.copyOf(result);
    }

    static void impact(EnderPearl pearl) {
        if (!(pearl.getShooter() instanceof McPlayer owner) || !online(owner) ||
                owner.getWorld() != pearl.getWorld()) return;
        // The server's thrown-pearl collision uses the last free position.
        // Preserve the player's current view direction, not the projectile's.
        Location to = pearl.getLocation();
        to.setYaw(owner.getYaw());
        to.setPitch(owner.getPitch());
        PlayerTeleports.pearl(owner,to,() -> arrived(owner));
    }

    private static void arrived(McPlayer owner) {
        if (!online(owner)) return;
        owner.setFallDistance(0);
        var at = owner.getLocation();
        at.getWorld().playSound(at,Sound.ENTITY_PLAYER_TELEPORT,SoundCategory.PLAYERS,1f,1f);
        if (owner.getGameMode() == GameMode.CREATIVE || owner.isInvulnerable() || owner.getNoDamageTicks() > 0)
            return;
        var source = DamageSource.builder(DamageType.ENDER_PEARL).build();
        if (owner.damageFromSource(5,source,false)) {
            owner.setNoDamageTicks(10);
            owner.sendHealthUpdate();
        }
    }
}
