package org.bukkit.block;

public interface EndGateway extends org.bukkit.block.TileState {
    org.bukkit.Location getExitLocation();
    void setExitLocation(org.bukkit.Location p0);
    boolean isExactTeleport();
    void setExactTeleport(boolean p0);
    long getAge();
    void setAge(long p0);
}
