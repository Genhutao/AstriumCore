package org.bukkit.entity;

public interface TropicalFish extends io.papermc.paper.entity.SchoolableFish {
    org.bukkit.DyeColor getPatternColor();
    void setPatternColor(org.bukkit.DyeColor p0);
    org.bukkit.DyeColor getBodyColor();
    void setBodyColor(org.bukkit.DyeColor p0);
    org.bukkit.entity.TropicalFish.Pattern getPattern();
    void setPattern(org.bukkit.entity.TropicalFish.Pattern p0);
    enum Pattern {
        KOB, SUNSTREAK, SNOOPER, DASHER, BRINELY, SPOTTY, FLOPPER, STRIPEY, GLITTER, BLOCKFISH, BETTY, CLAYFISH;
    }
}
