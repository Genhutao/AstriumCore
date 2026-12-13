package org.bukkit;

public interface ServerTickManager {
    boolean isRunningNormally();
    boolean isStepping();
    boolean isSprinting();
    boolean isFrozen();
    float getTickRate();
    void setTickRate(float p0);
    void setFrozen(boolean p0);
    boolean stepGameIfFrozen(int p0);
    boolean stopStepping();
    boolean requestGameToSprint(int p0);
    boolean stopSprinting();
    boolean isFrozen(org.bukkit.entity.Entity p0);
    int getFrozenTicksToRun();
}
