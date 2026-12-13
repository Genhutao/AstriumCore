package org.bukkit.entity;

public interface Interaction extends org.bukkit.entity.Entity {
    float getInteractionWidth();
    void setInteractionWidth(float p0);
    float getInteractionHeight();
    void setInteractionHeight(float p0);
    boolean isResponsive();
    void setResponsive(boolean p0);
    org.bukkit.entity.Interaction.PreviousInteraction getLastAttack();
    org.bukkit.entity.Interaction.PreviousInteraction getLastInteraction();
    public interface PreviousInteraction {
        org.bukkit.OfflinePlayer getPlayer();
        long getTimestamp();
    }
}
