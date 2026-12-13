package org.bukkit.entity;

public interface Raider extends org.bukkit.entity.Monster {
    void setRaid(org.bukkit.Raid p0);
    org.bukkit.Raid getRaid();
    int getWave();
    void setWave(int p0);
    org.bukkit.block.Block getPatrolTarget();
    void setPatrolTarget(org.bukkit.block.Block p0);
    boolean isPatrolLeader();
    void setPatrolLeader(boolean p0);
    boolean isCanJoinRaid();
    void setCanJoinRaid(boolean p0);
    int getTicksOutsideRaid();
    void setTicksOutsideRaid(int p0);
    boolean isCelebrating();
    void setCelebrating(boolean p0);
    org.bukkit.Sound getCelebrationSound();
}
