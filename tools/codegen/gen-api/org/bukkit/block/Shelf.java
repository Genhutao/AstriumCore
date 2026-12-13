package org.bukkit.block;

public interface Shelf extends io.papermc.paper.block.TileStateInventoryHolder {
    org.bukkit.inventory.ShelfInventory getInventory();
    org.bukkit.inventory.ShelfInventory getSnapshotInventory();
}
