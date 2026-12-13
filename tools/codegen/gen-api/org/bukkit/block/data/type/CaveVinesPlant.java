package org.bukkit.block.data.type;

public interface CaveVinesPlant extends org.bukkit.block.data.BlockData {
    default boolean isBerries() { throw new UnsupportedOperationException("stub"); }
    boolean hasBerries();
    void setBerries(boolean p0);
}
