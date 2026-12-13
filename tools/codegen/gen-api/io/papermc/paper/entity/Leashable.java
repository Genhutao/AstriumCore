package io.papermc.paper.entity;

public interface Leashable extends org.bukkit.entity.Entity {
    boolean isLeashed();
    org.bukkit.entity.Entity getLeashHolder() throws java.lang.IllegalStateException;
    boolean setLeashHolder(org.bukkit.entity.Entity p0);
}
