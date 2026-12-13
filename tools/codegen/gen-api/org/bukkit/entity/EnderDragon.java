package org.bukkit.entity;

public interface EnderDragon extends org.bukkit.entity.ComplexLivingEntity, org.bukkit.entity.Boss, org.bukkit.entity.Mob, org.bukkit.entity.Enemy {
    org.bukkit.entity.EnderDragon.Phase getPhase();
    void setPhase(org.bukkit.entity.EnderDragon.Phase p0);
    org.bukkit.boss.DragonBattle getDragonBattle();
    int getDeathAnimationTicks();
    org.bukkit.Location getPodium();
    void setPodium(org.bukkit.Location p0);
    enum Phase {
        CIRCLING, STRAFING, FLY_TO_PORTAL, LAND_ON_PORTAL, LEAVE_PORTAL, BREATH_ATTACK, SEARCH_FOR_BREATH_ATTACK_TARGET, ROAR_BEFORE_ATTACK, CHARGE_PLAYER, DYING, HOVER;
    }
}
