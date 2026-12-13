package org.bukkit.map;

public final class MapPalette {
    static final java.awt.Color[] colors = null;
    public static final byte TRANSPARENT = 0;
    public static final byte LIGHT_GREEN = 4;
    public static final byte LIGHT_BROWN = 8;
    public static final byte GRAY_1 = 12;
    public static final byte RED = 16;
    public static final byte PALE_BLUE = 20;
    public static final byte GRAY_2 = 24;
    public static final byte DARK_GREEN = 28;
    public static final byte WHITE = 32;
    public static final byte LIGHT_GRAY = 36;
    public static final byte BROWN = 40;
    public static final byte DARK_GRAY = 44;
    public static final byte BLUE = 48;
    public static final byte DARK_BROWN = 52;
    private static org.bukkit.map.MapPalette.MapColorCache mapColorCache = null;
    public MapPalette() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
    private static double getDistance(java.awt.Color p0, java.awt.Color p1) { throw new UnsupportedOperationException("stub"); }
    public static java.awt.image.BufferedImage resizeImage(java.awt.Image p0) { throw new UnsupportedOperationException("stub"); }
    public static byte[] imageToBytes(java.awt.Image p0) { throw new UnsupportedOperationException("stub"); }
    public static byte matchColor(int p0, int p1, int p2) { throw new UnsupportedOperationException("stub"); }
    public static byte matchColor(java.awt.Color p0) { throw new UnsupportedOperationException("stub"); }
    public static java.awt.Color getColor(byte p0) { throw new UnsupportedOperationException("stub"); }
    public static java.awt.Color getNearestColor(java.awt.Color p0) { throw new UnsupportedOperationException("stub"); }
    public static void setMapColorCache(org.bukkit.map.MapPalette.MapColorCache p0) { throw new UnsupportedOperationException("stub"); }
    public interface MapColorCache {
        boolean isCached();
        byte matchColor(java.awt.Color p0);
    }
}
