package org.bukkit.block.data.type;

public interface Repeater extends org.bukkit.block.data.Directional, org.bukkit.block.data.Powerable {
    int getDelay();
    void setDelay(int p0);
    int getMinimumDelay();
    int getMaximumDelay();
    boolean isLocked();
    void setLocked(boolean p0);
}
