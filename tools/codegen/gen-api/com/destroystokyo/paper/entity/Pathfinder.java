package com.destroystokyo.paper.entity;

public interface Pathfinder {
    org.bukkit.entity.Mob getEntity();
    void stopPathfinding();
    boolean hasPath();
    com.destroystokyo.paper.entity.Pathfinder.PathResult getCurrentPath();
    com.destroystokyo.paper.entity.Pathfinder.PathResult findPath(org.bukkit.Location p0);
    default com.destroystokyo.paper.entity.Pathfinder.PathResult findPath(org.bukkit.entity.LivingEntity p0) { throw new UnsupportedOperationException("stub"); }
    com.destroystokyo.paper.entity.Pathfinder.PathResult findPath(org.bukkit.entity.Entity p0);
    default boolean moveTo(org.bukkit.Location p0) { throw new UnsupportedOperationException("stub"); }
    default boolean moveTo(org.bukkit.Location p0, double p1) { throw new UnsupportedOperationException("stub"); }
    default boolean moveTo(org.bukkit.entity.LivingEntity p0) { throw new UnsupportedOperationException("stub"); }
    default boolean moveTo(org.bukkit.entity.LivingEntity p0, double p1) { throw new UnsupportedOperationException("stub"); }
    default boolean moveTo(org.bukkit.entity.Entity p0) { throw new UnsupportedOperationException("stub"); }
    default boolean moveTo(org.bukkit.entity.Entity p0, double p1) { throw new UnsupportedOperationException("stub"); }
    default boolean moveTo(com.destroystokyo.paper.entity.Pathfinder.PathResult p0) { throw new UnsupportedOperationException("stub"); }
    boolean moveTo(com.destroystokyo.paper.entity.Pathfinder.PathResult p0, double p1);
    boolean canOpenDoors();
    void setCanOpenDoors(boolean p0);
    boolean canPassDoors();
    void setCanPassDoors(boolean p0);
    boolean canFloat();
    void setCanFloat(boolean p0);
    public interface PathResult {
        java.util.List<org.bukkit.Location> getPoints();
        int getNextPointIndex();
        org.bukkit.Location getNextPoint();
        org.bukkit.Location getFinalPoint();
        boolean canReachFinalPoint();
    }
}
