package org.bukkit.block;

import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.inventory.DoubleChestInventory;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;

public class DoubleChest implements InventoryHolder {
    private final DoubleChestInventory inventory;

    public DoubleChest(DoubleChestInventory inventory) {
        this.inventory = java.util.Objects.requireNonNull(inventory);
    }

    @Override public Inventory getInventory() { return inventory; }
    public InventoryHolder getLeftSide() { return inventory.getLeftSide().getHolder(); }
    public InventoryHolder getRightSide() { return inventory.getRightSide().getHolder(); }
    public InventoryHolder getLeftSide(boolean snapshot) { return inventory.getLeftSide().getHolder(snapshot); }
    public InventoryHolder getRightSide(boolean snapshot) { return inventory.getRightSide().getHolder(snapshot); }
    public Location getLocation() { return inventory.getLocation(); }
    public World getWorld() { return getLocation().getWorld(); }
    public double getX() { return getLocation().getX(); }
    public double getY() { return getLocation().getY(); }
    public double getZ() { return getLocation().getZ(); }
}
