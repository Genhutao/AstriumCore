package org.bukkit.block.data;

public interface Ageable extends org.bukkit.block.data.BlockData {
    int getAge();
    void setAge(int p0);
    int getMaximumAge();
}
