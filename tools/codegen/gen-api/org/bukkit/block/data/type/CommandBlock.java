package org.bukkit.block.data.type;

public interface CommandBlock extends org.bukkit.block.data.Directional {
    boolean isConditional();
    void setConditional(boolean p0);
}
