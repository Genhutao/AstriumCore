package org.bukkit.entity;

public interface ItemDisplay extends org.bukkit.entity.Display {
    org.bukkit.inventory.ItemStack getItemStack();
    void setItemStack(org.bukkit.inventory.ItemStack p0);
    org.bukkit.entity.ItemDisplay.ItemDisplayTransform getItemDisplayTransform();
    void setItemDisplayTransform(org.bukkit.entity.ItemDisplay.ItemDisplayTransform p0);
    enum ItemDisplayTransform {
        NONE, THIRDPERSON_LEFTHAND, THIRDPERSON_RIGHTHAND, FIRSTPERSON_LEFTHAND, FIRSTPERSON_RIGHTHAND, HEAD, GUI, GROUND, FIXED;
    }
}
