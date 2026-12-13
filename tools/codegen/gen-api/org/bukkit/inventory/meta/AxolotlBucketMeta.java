package org.bukkit.inventory.meta;

public interface AxolotlBucketMeta extends org.bukkit.inventory.meta.ItemMeta {
    org.bukkit.entity.Axolotl.Variant getVariant();
    void setVariant(org.bukkit.entity.Axolotl.Variant p0);
    boolean hasVariant();
    org.bukkit.inventory.meta.AxolotlBucketMeta clone();
}
