package org.bukkit.block;

public interface TrialSpawner extends org.bukkit.block.TileState {
    long getCooldownEnd();
    void setCooldownEnd(long p0);
    long getNextSpawnAttempt();
    void setNextSpawnAttempt(long p0);
    int getCooldownLength();
    void setCooldownLength(int p0);
    int getRequiredPlayerRange();
    void setRequiredPlayerRange(int p0);
    java.util.Collection<org.bukkit.entity.Player> getTrackedPlayers();
    boolean isTrackingPlayer(org.bukkit.entity.Player p0);
    void startTrackingPlayer(org.bukkit.entity.Player p0);
    void stopTrackingPlayer(org.bukkit.entity.Player p0);
    java.util.Collection<org.bukkit.entity.Entity> getTrackedEntities();
    boolean isTrackingEntity(org.bukkit.entity.Entity p0);
    void startTrackingEntity(org.bukkit.entity.Entity p0);
    void stopTrackingEntity(org.bukkit.entity.Entity p0);
    boolean isOminous();
    void setOminous(boolean p0);
    org.bukkit.spawner.TrialSpawnerConfiguration getNormalConfiguration();
    org.bukkit.spawner.TrialSpawnerConfiguration getOminousConfiguration();
}
