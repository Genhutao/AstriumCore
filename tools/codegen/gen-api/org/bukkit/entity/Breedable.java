package org.bukkit.entity;

public interface Breedable extends org.bukkit.entity.Ageable {
    void setAgeLock(boolean p0);
    boolean getAgeLock();
    boolean canBreed();
    void setBreed(boolean p0);
}
