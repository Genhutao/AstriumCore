package org.bukkit.block.data.type;

public interface Comparator extends org.bukkit.block.data.Directional, org.bukkit.block.data.Powerable {
    org.bukkit.block.data.type.Comparator.Mode getMode();
    void setMode(org.bukkit.block.data.type.Comparator.Mode p0);
    enum Mode {
        COMPARE, SUBTRACT;
    }
}
