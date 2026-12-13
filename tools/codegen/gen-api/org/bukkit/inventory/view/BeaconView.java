package org.bukkit.inventory.view;

public interface BeaconView extends org.bukkit.inventory.InventoryView {
    org.bukkit.inventory.BeaconInventory getTopInventory();
    int getTier();
    org.bukkit.potion.PotionEffectType getPrimaryEffect();
    org.bukkit.potion.PotionEffectType getSecondaryEffect();
    void setPrimaryEffect(org.bukkit.potion.PotionEffectType p0);
    void setSecondaryEffect(org.bukkit.potion.PotionEffectType p0);
}
