package org.bukkit.block.data.type;

public interface StructureBlock extends org.bukkit.block.data.BlockData {
    org.bukkit.block.data.type.StructureBlock.Mode getMode();
    void setMode(org.bukkit.block.data.type.StructureBlock.Mode p0);
    enum Mode {
        SAVE, LOAD, CORNER, DATA;
    }
}
