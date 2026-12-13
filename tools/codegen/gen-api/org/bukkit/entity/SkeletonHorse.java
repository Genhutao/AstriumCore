package org.bukkit.entity;

public interface SkeletonHorse extends org.bukkit.entity.AbstractHorse {
    boolean isTrapped();
    void setTrapped(boolean p0);
    int getTrapTime();
    void setTrapTime(int p0);
    default boolean isTrap() { throw new UnsupportedOperationException("stub"); }
    default void setTrap(boolean p0) { throw new UnsupportedOperationException("stub"); }
}
