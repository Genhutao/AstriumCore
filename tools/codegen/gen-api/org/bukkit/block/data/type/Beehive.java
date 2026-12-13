package org.bukkit.block.data.type;

public interface Beehive extends org.bukkit.block.data.Directional {
    int getHoneyLevel();
    void setHoneyLevel(int p0);
    int getMaximumHoneyLevel();
}
