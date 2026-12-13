package org.bukkit.inventory.meta.tags;

public interface CustomItemTagContainer {
    <T extends java.lang.Object, Z extends java.lang.Object> void setCustomTag(org.bukkit.NamespacedKey p0, org.bukkit.inventory.meta.tags.ItemTagType<T, Z> p1, Z p2);
    <T extends java.lang.Object, Z extends java.lang.Object> boolean hasCustomTag(org.bukkit.NamespacedKey p0, org.bukkit.inventory.meta.tags.ItemTagType<T, Z> p1);
    <T extends java.lang.Object, Z extends java.lang.Object> Z getCustomTag(org.bukkit.NamespacedKey p0, org.bukkit.inventory.meta.tags.ItemTagType<T, Z> p1);
    void removeCustomTag(org.bukkit.NamespacedKey p0);
    boolean isEmpty();
    org.bukkit.inventory.meta.tags.ItemTagAdapterContext getAdapterContext();
}
