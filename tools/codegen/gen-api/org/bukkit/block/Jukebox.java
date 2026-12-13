package org.bukkit.block;

public interface Jukebox extends io.papermc.paper.block.TileStateInventoryHolder {
    org.bukkit.Material getPlaying();
    void setPlaying(org.bukkit.Material p0);
    boolean hasRecord();
    org.bukkit.inventory.ItemStack getRecord();
    void setRecord(org.bukkit.inventory.ItemStack p0);
    boolean isPlaying();
    boolean startPlaying();
    void stopPlaying();
    boolean eject();
    org.bukkit.inventory.JukeboxInventory getInventory();
    org.bukkit.inventory.JukeboxInventory getSnapshotInventory();
}
