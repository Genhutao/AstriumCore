package org.bukkit.block.data.type;

public interface DaylightDetector extends org.bukkit.block.data.AnaloguePowerable {
    boolean isInverted();
    void setInverted(boolean p0);
}
