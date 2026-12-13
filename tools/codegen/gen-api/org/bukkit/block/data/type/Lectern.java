package org.bukkit.block.data.type;

public interface Lectern extends org.bukkit.block.data.Directional, org.bukkit.block.data.Powerable {
    boolean hasBook();
    void setHasBook(boolean p0);
}
