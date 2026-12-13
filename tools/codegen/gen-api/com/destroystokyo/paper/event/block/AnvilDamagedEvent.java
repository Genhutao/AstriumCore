package com.destroystokyo.paper.event.block;

public class AnvilDamagedEvent extends org.bukkit.event.inventory.InventoryEvent implements org.bukkit.event.Cancellable {
    private static final org.bukkit.event.HandlerList HANDLER_LIST = null;
    private com.destroystokyo.paper.event.block.AnvilDamagedEvent.DamageState damageState = null;
    private boolean cancelled = false;
    public AnvilDamagedEvent() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.inventory.AnvilInventory getInventory() { throw new UnsupportedOperationException("stub"); }
    public com.destroystokyo.paper.event.block.AnvilDamagedEvent.DamageState getDamageState() { throw new UnsupportedOperationException("stub"); }
    public void setDamageState(com.destroystokyo.paper.event.block.AnvilDamagedEvent.DamageState p0) { throw new UnsupportedOperationException("stub"); }
    public boolean isBreaking() { throw new UnsupportedOperationException("stub"); }
    public void setBreaking(boolean p0) { throw new UnsupportedOperationException("stub"); }
    public boolean isCancelled() { throw new UnsupportedOperationException("stub"); }
    public void setCancelled(boolean p0) { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.HandlerList getHandlers() { throw new UnsupportedOperationException("stub"); }
    public static org.bukkit.event.HandlerList getHandlerList() { throw new UnsupportedOperationException("stub"); }
    public static enum DamageState {
        FULL, CHIPPED, DAMAGED, BROKEN;
        private final org.bukkit.Material material = null;
        public org.bukkit.Material getMaterial() { throw new UnsupportedOperationException("stub"); }
        public static com.destroystokyo.paper.event.block.AnvilDamagedEvent.DamageState getState(org.bukkit.block.data.BlockData p0) { throw new UnsupportedOperationException("stub"); }
        public static com.destroystokyo.paper.event.block.AnvilDamagedEvent.DamageState getState(org.bukkit.Material p0) { throw new UnsupportedOperationException("stub"); }
    }
}
