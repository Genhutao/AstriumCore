package org.bukkit.block.data.type;

public interface TrialSpawner extends org.bukkit.block.data.BlockData {
    org.bukkit.block.data.type.TrialSpawner.State getTrialSpawnerState();
    void setTrialSpawnerState(org.bukkit.block.data.type.TrialSpawner.State p0);
    boolean isOminous();
    void setOminous(boolean p0);
    enum State {
        INACTIVE, WAITING_FOR_PLAYERS, ACTIVE, WAITING_FOR_REWARD_EJECTION, EJECTING_REWARD, COOLDOWN;
    }
}
