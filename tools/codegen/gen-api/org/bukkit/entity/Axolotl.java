package org.bukkit.entity;

public interface Axolotl extends org.bukkit.entity.Animals, io.papermc.paper.entity.Bucketable {
    boolean isPlayingDead();
    void setPlayingDead(boolean p0);
    org.bukkit.entity.Axolotl.Variant getVariant();
    void setVariant(org.bukkit.entity.Axolotl.Variant p0);
    enum Variant {
        LUCY, WILD, GOLD, CYAN, BLUE;
    }
}
