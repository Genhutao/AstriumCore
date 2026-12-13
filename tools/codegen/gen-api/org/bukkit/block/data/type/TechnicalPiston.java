package org.bukkit.block.data.type;

public interface TechnicalPiston extends org.bukkit.block.data.Directional {
    org.bukkit.block.data.type.TechnicalPiston.Type getType();
    void setType(org.bukkit.block.data.type.TechnicalPiston.Type p0);
    enum Type {
        NORMAL, STICKY;
    }
}
