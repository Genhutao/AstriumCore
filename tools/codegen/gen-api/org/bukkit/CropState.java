package org.bukkit;

public enum CropState {
    SEEDED, GERMINATED, VERY_SMALL, SMALL, MEDIUM, TALL, VERY_TALL, RIPE;
    private final byte data = 0;
    private static final java.util.Map<java.lang.Byte, org.bukkit.CropState> BY_DATA = null;
    public byte getData() { throw new UnsupportedOperationException("stub"); }
    public static org.bukkit.CropState getByData(byte p0) { throw new UnsupportedOperationException("stub"); }
}
