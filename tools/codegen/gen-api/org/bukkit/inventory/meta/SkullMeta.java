package org.bukkit.inventory.meta;

public interface SkullMeta extends org.bukkit.inventory.meta.ItemMeta {
    java.lang.String getOwner();
    boolean hasOwner();
    boolean setOwner(java.lang.String p0);
    void setPlayerProfile(com.destroystokyo.paper.profile.PlayerProfile p0);
    com.destroystokyo.paper.profile.PlayerProfile getPlayerProfile();
    org.bukkit.OfflinePlayer getOwningPlayer();
    boolean setOwningPlayer(org.bukkit.OfflinePlayer p0);
    org.bukkit.profile.PlayerProfile getOwnerProfile();
    void setOwnerProfile(org.bukkit.profile.PlayerProfile p0);
    void setNoteBlockSound(org.bukkit.NamespacedKey p0);
    org.bukkit.NamespacedKey getNoteBlockSound();
    org.bukkit.inventory.meta.SkullMeta clone();
}
