package org.bukkit.event.enchantment;

public class PrepareItemEnchantEvent extends org.bukkit.event.inventory.InventoryEvent implements org.bukkit.event.Cancellable {
    private static final org.bukkit.event.HandlerList HANDLER_LIST = null;
    private final org.bukkit.entity.Player enchanter = null;
    private final org.bukkit.block.Block table = null;
    private final org.bukkit.inventory.ItemStack item = null;
    private final org.bukkit.enchantments.EnchantmentOffer[] offers = null;
    private final int bonus = 0;
    private boolean cancelled = false;
    public PrepareItemEnchantEvent() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.inventory.view.EnchantmentView getView() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.entity.Player getEnchanter() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.block.Block getEnchantBlock() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.inventory.ItemStack getItem() { throw new UnsupportedOperationException("stub"); }
    public int[] getExpLevelCostsOffered() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.enchantments.EnchantmentOffer[] getOffers() { throw new UnsupportedOperationException("stub"); }
    public int getEnchantmentBonus() { throw new UnsupportedOperationException("stub"); }
    public boolean isCancelled() { throw new UnsupportedOperationException("stub"); }
    public void setCancelled(boolean p0) { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.HandlerList getHandlers() { throw new UnsupportedOperationException("stub"); }
    public static org.bukkit.event.HandlerList getHandlerList() { throw new UnsupportedOperationException("stub"); }
}
