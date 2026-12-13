package org.bukkit.event.player;

public class PlayerItemMendEvent extends org.bukkit.event.player.PlayerEvent implements org.bukkit.event.Cancellable {
    private static final org.bukkit.event.HandlerList HANDLER_LIST = null;
    private final org.bukkit.inventory.ItemStack item = null;
    private final org.bukkit.inventory.EquipmentSlot slot = null;
    private final org.bukkit.entity.ExperienceOrb experienceOrb = null;
    private final int consumedExperience = 0;
    private int repairAmount = 0;
    private boolean cancelled = false;
    public PlayerItemMendEvent() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.inventory.ItemStack getItem() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.inventory.EquipmentSlot getSlot() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.entity.ExperienceOrb getExperienceOrb() { throw new UnsupportedOperationException("stub"); }
    public int getRepairAmount() { throw new UnsupportedOperationException("stub"); }
    public void setRepairAmount(int p0) { throw new UnsupportedOperationException("stub"); }
    public int getConsumedExperience() { throw new UnsupportedOperationException("stub"); }
    public java.util.function.IntUnaryOperator getDurabilityToXpOperation() { throw new UnsupportedOperationException("stub"); }
    public void setDurabilityToXpOperation(java.util.function.IntUnaryOperator p0) { throw new UnsupportedOperationException("stub"); }
    public boolean isCancelled() { throw new UnsupportedOperationException("stub"); }
    public void setCancelled(boolean p0) { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.HandlerList getHandlers() { throw new UnsupportedOperationException("stub"); }
    public static org.bukkit.event.HandlerList getHandlerList() { throw new UnsupportedOperationException("stub"); }
}
