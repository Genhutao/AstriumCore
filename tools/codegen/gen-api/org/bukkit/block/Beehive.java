package org.bukkit.block;

public interface Beehive extends org.bukkit.block.EntityBlockStorage<org.bukkit.entity.Bee> {
    org.bukkit.Location getFlower();
    void setFlower(org.bukkit.Location p0);
    boolean isSedated();
}
