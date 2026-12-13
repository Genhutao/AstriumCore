package org.bukkit.block;

public interface Banner extends org.bukkit.block.TileState, org.bukkit.Nameable {
    org.bukkit.DyeColor getBaseColor();
    void setBaseColor(org.bukkit.DyeColor p0);
    java.util.List<org.bukkit.block.banner.Pattern> getPatterns();
    void setPatterns(java.util.List<org.bukkit.block.banner.Pattern> p0);
    void addPattern(org.bukkit.block.banner.Pattern p0);
    org.bukkit.block.banner.Pattern getPattern(int p0);
    org.bukkit.block.banner.Pattern removePattern(int p0);
    void setPattern(int p0, org.bukkit.block.banner.Pattern p1);
    int numberOfPatterns();
}
