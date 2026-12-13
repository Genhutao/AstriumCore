package org.bukkit.entity;

public interface Turtle extends org.bukkit.entity.Animals {
    boolean hasEgg();
    boolean isLayingEgg();
    org.bukkit.Location getHome();
    void setHome(org.bukkit.Location p0);
    boolean isGoingHome();
    default boolean isDigging() { throw new UnsupportedOperationException("stub"); }
    void setHasEgg(boolean p0);
}
