package org.bukkit.entity;

public interface AbstractVillager extends org.bukkit.entity.Breedable, org.bukkit.entity.NPC, org.bukkit.inventory.InventoryHolder, org.bukkit.inventory.Merchant {
    org.bukkit.inventory.Inventory getInventory();
    void resetOffers();
}
