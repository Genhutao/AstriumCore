package org.bukkit.block.data.type;

public interface Campfire extends org.bukkit.block.data.Directional, org.bukkit.block.data.Lightable, org.bukkit.block.data.Waterlogged {
    boolean isSignalFire();
    void setSignalFire(boolean p0);
}
