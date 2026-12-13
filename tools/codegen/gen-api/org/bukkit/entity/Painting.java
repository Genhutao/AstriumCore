package org.bukkit.entity;

public interface Painting extends org.bukkit.entity.Hanging {
    org.bukkit.Art getArt();
    boolean setArt(org.bukkit.Art p0);
    boolean setArt(org.bukkit.Art p0, boolean p1);
}
