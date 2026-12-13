package org.bukkit.block.data.type;

public interface ChiseledBookshelf extends org.bukkit.block.data.Directional {
    boolean isSlotOccupied(int p0);
    void setSlotOccupied(int p0, boolean p1);
    java.util.Set<java.lang.Integer> getOccupiedSlots();
    int getMaximumOccupiedSlots();
}
