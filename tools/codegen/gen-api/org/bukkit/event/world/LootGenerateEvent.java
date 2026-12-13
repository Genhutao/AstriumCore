package org.bukkit.event.world;

public class LootGenerateEvent extends org.bukkit.event.world.WorldEvent implements org.bukkit.event.Cancellable {
    private static final org.bukkit.event.HandlerList HANDLER_LIST = null;
    private final org.bukkit.entity.Entity entity = null;
    private final org.bukkit.inventory.InventoryHolder inventoryHolder = null;
    private final org.bukkit.loot.LootTable lootTable = null;
    private final org.bukkit.loot.LootContext lootContext = null;
    private final java.util.List<org.bukkit.inventory.ItemStack> loot = null;
    private final boolean plugin = false;
    private boolean cancelled = false;
    public LootGenerateEvent() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.entity.Entity getEntity() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.inventory.InventoryHolder getInventoryHolder() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.loot.LootTable getLootTable() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.loot.LootContext getLootContext() { throw new UnsupportedOperationException("stub"); }
    public void setLoot(java.util.Collection<org.bukkit.inventory.ItemStack> p0) { throw new UnsupportedOperationException("stub"); }
    public java.util.List<org.bukkit.inventory.ItemStack> getLoot() { throw new UnsupportedOperationException("stub"); }
    public boolean isPlugin() { throw new UnsupportedOperationException("stub"); }
    public void setCancelled(boolean p0) { throw new UnsupportedOperationException("stub"); }
    public boolean isCancelled() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.HandlerList getHandlers() { throw new UnsupportedOperationException("stub"); }
    public static org.bukkit.event.HandlerList getHandlerList() { throw new UnsupportedOperationException("stub"); }
}
