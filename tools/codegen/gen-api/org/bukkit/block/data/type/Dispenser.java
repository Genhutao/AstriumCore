package org.bukkit.block.data.type;

public interface Dispenser extends org.bukkit.block.data.Directional {
    boolean isTriggered();
    void setTriggered(boolean p0);
}
