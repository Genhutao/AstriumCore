package io.papermc.paper.block;

public interface TileStateInventoryHolder extends org.bukkit.block.TileState, org.bukkit.inventory.BlockInventoryHolder {
    org.bukkit.inventory.Inventory getInventory();
    org.bukkit.inventory.Inventory getSnapshotInventory();
}
