package io.papermc.paper.entity;

public interface Shearable extends org.bukkit.entity.Entity {
    default void shear() { throw new UnsupportedOperationException("stub"); }
    void shear(net.kyori.adventure.sound.Sound.Source p0);
    boolean readyToBeSheared();
}
