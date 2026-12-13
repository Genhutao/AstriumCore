package org.bukkit.inventory.meta;

public interface BannerMeta extends org.bukkit.inventory.meta.ItemMeta {
    java.util.List<org.bukkit.block.banner.Pattern> getPatterns();
    void setPatterns(java.util.List<org.bukkit.block.banner.Pattern> p0);
    void addPattern(org.bukkit.block.banner.Pattern p0);
    org.bukkit.block.banner.Pattern getPattern(int p0);
    org.bukkit.block.banner.Pattern removePattern(int p0);
    void setPattern(int p0, org.bukkit.block.banner.Pattern p1);
    int numberOfPatterns();
}
