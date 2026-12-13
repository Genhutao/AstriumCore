package org.bukkit.block.data.type;

public interface TurtleEgg extends org.bukkit.block.data.Hatchable {
    int getEggs();
    void setEggs(int p0);
    int getMinimumEggs();
    int getMaximumEggs();
}
