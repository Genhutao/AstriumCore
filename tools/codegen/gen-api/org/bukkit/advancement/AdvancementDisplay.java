package org.bukkit.advancement;

public interface AdvancementDisplay {
    java.lang.String getTitle();
    java.lang.String getDescription();
    org.bukkit.inventory.ItemStack getIcon();
    boolean shouldShowToast();
    boolean shouldAnnounceChat();
    boolean isHidden();
    float getX();
    float getY();
    org.bukkit.advancement.AdvancementDisplayType getType();
}
