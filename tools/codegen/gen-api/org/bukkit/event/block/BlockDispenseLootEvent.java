package org.bukkit.event.block;

public class BlockDispenseLootEvent extends org.bukkit.event.block.BlockEvent implements org.bukkit.event.Cancellable {
    private static final org.bukkit.event.HandlerList HANDLER_LIST = null;
    private final org.bukkit.entity.Player player = null;
    private java.util.List<org.bukkit.inventory.ItemStack> dispensedLoot = null;
    private final org.bukkit.loot.LootTable lootTable = null;
    private boolean cancelled = false;
    public BlockDispenseLootEvent() throws java.lang.Throwable { super((org.bukkit.block.Block) null); throw new UnsupportedOperationException("stub"); }
    public java.util.List<org.bukkit.inventory.ItemStack> getDispensedLoot() { throw new UnsupportedOperationException("stub"); }
    public void setDispensedLoot(java.util.List<org.bukkit.inventory.ItemStack> p0) { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.loot.LootTable getLootTable() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.entity.Player getPlayer() { throw new UnsupportedOperationException("stub"); }
    public boolean isCancelled() { throw new UnsupportedOperationException("stub"); }
    public void setCancelled(boolean p0) { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.HandlerList getHandlers() { throw new UnsupportedOperationException("stub"); }
    public static org.bukkit.event.HandlerList getHandlerList() { throw new UnsupportedOperationException("stub"); }
}
