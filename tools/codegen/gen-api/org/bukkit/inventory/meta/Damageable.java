package org.bukkit.inventory.meta;

public interface Damageable extends org.bukkit.inventory.meta.ItemMeta {
    boolean hasDamage();
    int getDamage();
    void setDamage(int p0);
    boolean hasDamageValue();
    void resetDamage();
    boolean hasMaxDamage();
    int getMaxDamage();
    void setMaxDamage(java.lang.Integer p0);
    org.bukkit.inventory.meta.Damageable clone();
}
