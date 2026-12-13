package org.bukkit.block;

public interface DecoratedPot extends io.papermc.paper.block.TileStateInventoryHolder, org.bukkit.loot.Lootable {
    void setSherd(org.bukkit.block.DecoratedPot.Side p0, org.bukkit.Material p1);
    org.bukkit.Material getSherd(org.bukkit.block.DecoratedPot.Side p0);
    java.util.Map<org.bukkit.block.DecoratedPot.Side, org.bukkit.Material> getSherds();
    java.util.List<org.bukkit.Material> getShards();
    org.bukkit.inventory.DecoratedPotInventory getInventory();
    org.bukkit.inventory.DecoratedPotInventory getSnapshotInventory();
    void startWobble(org.bukkit.block.DecoratedPot.WobbleStyle p0);
    enum WobbleStyle {
        POSITIVE, NEGATIVE;
    }
    enum Side {
        BACK, LEFT, RIGHT, FRONT;
    }
}
