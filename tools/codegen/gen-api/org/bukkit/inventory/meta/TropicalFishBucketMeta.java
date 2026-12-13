package org.bukkit.inventory.meta;

public interface TropicalFishBucketMeta extends org.bukkit.inventory.meta.ItemMeta {
    org.bukkit.DyeColor getPatternColor();
    void setPatternColor(org.bukkit.DyeColor p0);
    org.bukkit.DyeColor getBodyColor();
    void setBodyColor(org.bukkit.DyeColor p0);
    org.bukkit.entity.TropicalFish.Pattern getPattern();
    void setPattern(org.bukkit.entity.TropicalFish.Pattern p0);
    boolean hasVariant();
    org.bukkit.inventory.meta.TropicalFishBucketMeta clone();
}
