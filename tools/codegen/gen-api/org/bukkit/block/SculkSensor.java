package org.bukkit.block;

public interface SculkSensor extends org.bukkit.block.TileState {
    int getLastVibrationFrequency();
    void setLastVibrationFrequency(int p0);
    int getListenerRange();
    void setListenerRange(int p0);
}
