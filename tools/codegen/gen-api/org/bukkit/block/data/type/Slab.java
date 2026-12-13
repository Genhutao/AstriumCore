package org.bukkit.block.data.type;

public interface Slab extends org.bukkit.block.data.Waterlogged {
    org.bukkit.block.data.type.Slab.Type getType();
    void setType(org.bukkit.block.data.type.Slab.Type p0);
    enum Type {
        TOP, BOTTOM, DOUBLE;
    }
}
