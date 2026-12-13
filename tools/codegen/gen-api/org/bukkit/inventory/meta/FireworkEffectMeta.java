package org.bukkit.inventory.meta;

public interface FireworkEffectMeta extends org.bukkit.inventory.meta.ItemMeta {
    void setEffect(org.bukkit.FireworkEffect p0);
    boolean hasEffect();
    org.bukkit.FireworkEffect getEffect();
    org.bukkit.inventory.meta.FireworkEffectMeta clone();
}
