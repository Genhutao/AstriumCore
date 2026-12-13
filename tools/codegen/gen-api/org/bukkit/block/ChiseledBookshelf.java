package org.bukkit.block;

public interface ChiseledBookshelf extends io.papermc.paper.block.TileStateInventoryHolder {
    int getLastInteractedSlot();
    void setLastInteractedSlot(int p0);
    org.bukkit.inventory.ChiseledBookshelfInventory getInventory();
    org.bukkit.inventory.ChiseledBookshelfInventory getSnapshotInventory();
    int getSlot(org.bukkit.util.Vector p0);
}
