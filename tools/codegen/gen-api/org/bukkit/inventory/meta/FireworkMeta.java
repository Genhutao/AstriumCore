package org.bukkit.inventory.meta;

public interface FireworkMeta extends org.bukkit.inventory.meta.ItemMeta {
    void addEffect(org.bukkit.FireworkEffect p0) throws java.lang.IllegalArgumentException;
    void addEffects(org.bukkit.FireworkEffect[] p0) throws java.lang.IllegalArgumentException;
    void addEffects(java.lang.Iterable<org.bukkit.FireworkEffect> p0) throws java.lang.IllegalArgumentException;
    java.util.List<org.bukkit.FireworkEffect> getEffects();
    int getEffectsSize();
    void removeEffect(int p0) throws java.lang.IndexOutOfBoundsException;
    void clearEffects();
    boolean hasEffects();
    boolean hasPower();
    int getPower();
    void setPower(int p0) throws java.lang.IllegalArgumentException;
    org.bukkit.inventory.meta.FireworkMeta clone();
}
