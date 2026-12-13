package org.bukkit.block;

public interface Crafter extends org.bukkit.block.Container, com.destroystokyo.paper.loottable.LootableBlockInventory {
    int getCraftingTicks();
    void setCraftingTicks(int p0);
    boolean isSlotDisabled(int p0);
    void setSlotDisabled(int p0, boolean p1);
    boolean isTriggered();
    void setTriggered(boolean p0);
}
