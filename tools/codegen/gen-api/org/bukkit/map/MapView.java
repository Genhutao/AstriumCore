package org.bukkit.map;

public interface MapView {
    int getId();
    boolean isVirtual();
    org.bukkit.map.MapView.Scale getScale();
    void setScale(org.bukkit.map.MapView.Scale p0);
    int getCenterX();
    int getCenterZ();
    void setCenterX(int p0);
    void setCenterZ(int p0);
    org.bukkit.World getWorld();
    void setWorld(org.bukkit.World p0);
    java.util.List<org.bukkit.map.MapRenderer> getRenderers();
    void addRenderer(org.bukkit.map.MapRenderer p0);
    boolean removeRenderer(org.bukkit.map.MapRenderer p0);
    boolean isTrackingPosition();
    void setTrackingPosition(boolean p0);
    boolean isUnlimitedTracking();
    void setUnlimitedTracking(boolean p0);
    boolean isLocked();
    void setLocked(boolean p0);
    enum Scale {
        CLOSEST, CLOSE, NORMAL, FAR, FARTHEST;
    }
}
