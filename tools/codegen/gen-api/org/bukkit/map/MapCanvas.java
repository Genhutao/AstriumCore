package org.bukkit.map;

public interface MapCanvas {
    org.bukkit.map.MapView getMapView();
    org.bukkit.map.MapCursorCollection getCursors();
    void setCursors(org.bukkit.map.MapCursorCollection p0);
    void setPixelColor(int p0, int p1, java.awt.Color p2);
    java.awt.Color getPixelColor(int p0, int p1);
    java.awt.Color getBasePixelColor(int p0, int p1);
    void setPixel(int p0, int p1, byte p2);
    byte getPixel(int p0, int p1);
    byte getBasePixel(int p0, int p1);
    void drawImage(int p0, int p1, java.awt.Image p2);
    void drawText(int p0, int p1, org.bukkit.map.MapFont p2, java.lang.String p3);
}
