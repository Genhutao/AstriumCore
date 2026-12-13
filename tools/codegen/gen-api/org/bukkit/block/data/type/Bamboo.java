package org.bukkit.block.data.type;

public interface Bamboo extends org.bukkit.block.data.Ageable, org.bukkit.block.data.type.Sapling {
    org.bukkit.block.data.type.Bamboo.Leaves getLeaves();
    void setLeaves(org.bukkit.block.data.type.Bamboo.Leaves p0);
    enum Leaves {
        NONE, SMALL, LARGE;
    }
}
