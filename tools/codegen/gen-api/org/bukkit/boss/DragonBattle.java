package org.bukkit.boss;

public interface DragonBattle {
    org.bukkit.entity.EnderDragon getEnderDragon();
    org.bukkit.boss.BossBar getBossBar();
    org.bukkit.Location getEndPortalLocation();
    boolean generateEndPortal(boolean p0);
    boolean hasBeenPreviouslyKilled();
    void setPreviouslyKilled(boolean p0);
    void initiateRespawn();
    boolean initiateRespawn(java.util.Collection<org.bukkit.entity.EnderCrystal> p0);
    org.bukkit.boss.DragonBattle.RespawnPhase getRespawnPhase();
    boolean setRespawnPhase(org.bukkit.boss.DragonBattle.RespawnPhase p0);
    void resetCrystals();
    int getGatewayCount();
    boolean spawnNewGateway();
    void spawnNewGateway(io.papermc.paper.math.Position p0);
    java.util.List<org.bukkit.entity.EnderCrystal> getRespawnCrystals();
    java.util.List<org.bukkit.entity.EnderCrystal> getHealingCrystals();
    enum RespawnPhase {
        START, PREPARING_TO_SUMMON_PILLARS, SUMMONING_PILLARS, SUMMONING_DRAGON, END, NONE;
    }
}
