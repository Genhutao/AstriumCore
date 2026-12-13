package org.bukkit.block.data.type;

public interface TestBlock extends org.bukkit.block.data.BlockData {
    org.bukkit.block.data.type.TestBlock.Mode getMode();
    void setMode(org.bukkit.block.data.type.TestBlock.Mode p0);
    enum Mode {
        START, LOG, FAIL, ACCEPT;
    }
}
