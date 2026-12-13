package org.bukkit.inventory.meta;

public interface LeatherArmorMeta extends org.bukkit.inventory.meta.ItemMeta {
    org.bukkit.Color getColor();
    void setColor(org.bukkit.Color p0);
    org.bukkit.inventory.meta.LeatherArmorMeta clone();
    boolean isDyed();
}
