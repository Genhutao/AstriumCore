package com.destroystokyo.paper.entity.ai;

public interface Goal<T extends org.bukkit.entity.Mob> {
    boolean shouldActivate();
    default boolean shouldStayActive() { throw new UnsupportedOperationException("stub"); }
    default void start() { throw new UnsupportedOperationException("stub"); }
    default void stop() { throw new UnsupportedOperationException("stub"); }
    default void tick() { throw new UnsupportedOperationException("stub"); }
    com.destroystokyo.paper.entity.ai.GoalKey<T> getKey();
    java.util.EnumSet<com.destroystokyo.paper.entity.ai.GoalType> getTypes();
}
