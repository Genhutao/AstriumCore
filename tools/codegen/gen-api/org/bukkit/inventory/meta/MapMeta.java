package org.bukkit.inventory.meta;

public interface MapMeta extends org.bukkit.inventory.meta.ItemMeta {
    boolean hasMapId();
    int getMapId();
    void setMapId(int p0);
    boolean hasMapView();
    org.bukkit.map.MapView getMapView();
    void setMapView(org.bukkit.map.MapView p0);
    boolean isScaling();
    void setScaling(boolean p0);
    boolean hasLocationName();
    java.lang.String getLocationName();
    void setLocationName(java.lang.String p0);
    boolean hasColor();
    org.bukkit.Color getColor();
    void setColor(org.bukkit.Color p0);
    org.bukkit.inventory.meta.MapMeta clone();
}
