package org.bukkit.block.data.type;

public interface Vault extends org.bukkit.block.data.Directional {
    org.bukkit.block.data.type.Vault.State getVaultState();
    default org.bukkit.block.data.type.Vault.State getTrialSpawnerState() { throw new UnsupportedOperationException("stub"); }
    void setVaultState(org.bukkit.block.data.type.Vault.State p0);
    default void setTrialSpawnerState(org.bukkit.block.data.type.Vault.State p0) { throw new UnsupportedOperationException("stub"); }
    boolean isOminous();
    void setOminous(boolean p0);
    enum State {
        INACTIVE, ACTIVE, UNLOCKING, EJECTING;
    }
}
