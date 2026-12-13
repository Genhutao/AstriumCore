package org.bukkit.block;

public interface Campfire extends org.bukkit.block.TileState {
    int getSize();
    org.bukkit.inventory.ItemStack getItem(int p0);
    void setItem(int p0, org.bukkit.inventory.ItemStack p1);
    int getCookTime(int p0);
    void setCookTime(int p0, int p1);
    int getCookTimeTotal(int p0);
    void setCookTimeTotal(int p0, int p1);
    void stopCooking();
    void startCooking();
    boolean stopCooking(int p0);
    boolean startCooking(int p0);
    boolean isCookingDisabled(int p0);
}
