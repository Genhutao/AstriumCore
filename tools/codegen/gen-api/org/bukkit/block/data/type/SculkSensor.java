package org.bukkit.block.data.type;

public interface SculkSensor extends org.bukkit.block.data.AnaloguePowerable, org.bukkit.block.data.Waterlogged {
    default org.bukkit.block.data.type.SculkSensor.Phase getPhase() { throw new UnsupportedOperationException("stub"); }
    default void setPhase(org.bukkit.block.data.type.SculkSensor.Phase p0) { throw new UnsupportedOperationException("stub"); }
    org.bukkit.block.data.type.SculkSensor.Phase getSculkSensorPhase();
    void setSculkSensorPhase(org.bukkit.block.data.type.SculkSensor.Phase p0);
    enum Phase {
        INACTIVE, ACTIVE, COOLDOWN;
    }
}
