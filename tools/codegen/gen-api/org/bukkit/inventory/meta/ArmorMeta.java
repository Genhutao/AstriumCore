package org.bukkit.inventory.meta;

public interface ArmorMeta extends org.bukkit.inventory.meta.ItemMeta {
    boolean hasTrim();
    void setTrim(org.bukkit.inventory.meta.trim.ArmorTrim p0);
    org.bukkit.inventory.meta.trim.ArmorTrim getTrim();
    org.bukkit.inventory.meta.ArmorMeta clone();
}
