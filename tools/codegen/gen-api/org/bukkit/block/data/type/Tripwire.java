package org.bukkit.block.data.type;

public interface Tripwire extends org.bukkit.block.data.Attachable, org.bukkit.block.data.MultipleFacing, org.bukkit.block.data.Powerable {
    boolean isDisarmed();
    void setDisarmed(boolean p0);
}
