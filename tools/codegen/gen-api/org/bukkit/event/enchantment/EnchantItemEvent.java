package org.bukkit.event.enchantment;

public class EnchantItemEvent extends org.bukkit.event.inventory.InventoryEvent implements org.bukkit.event.Cancellable {
    private static final org.bukkit.event.HandlerList HANDLER_LIST = null;
    private final org.bukkit.entity.Player enchanter = null;
    private final org.bukkit.block.Block table = null;
    private org.bukkit.inventory.ItemStack item = null;
    private int level = 0;
    private final java.util.Map<org.bukkit.enchantments.Enchantment, java.lang.Integer> enchants = null;
    private final org.bukkit.enchantments.Enchantment enchantmentHint = null;
    private final int levelHint = 0;
    private final int button = 0;
    private boolean cancelled = false;
    public EnchantItemEvent() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.entity.Player getEnchanter() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.block.Block getEnchantBlock() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.inventory.ItemStack getItem() { throw new UnsupportedOperationException("stub"); }
    public void setItem(org.bukkit.inventory.ItemStack p0) { throw new UnsupportedOperationException("stub"); }
    public int getExpLevelCost() { throw new UnsupportedOperationException("stub"); }
    public void setExpLevelCost(int p0) { throw new UnsupportedOperationException("stub"); }
    public java.util.Map<org.bukkit.enchantments.Enchantment, java.lang.Integer> getEnchantsToAdd() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.enchantments.Enchantment getEnchantmentHint() { throw new UnsupportedOperationException("stub"); }
    public int getLevelHint() { throw new UnsupportedOperationException("stub"); }
    public int whichButton() { throw new UnsupportedOperationException("stub"); }
    public boolean isCancelled() { throw new UnsupportedOperationException("stub"); }
    public void setCancelled(boolean p0) { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.HandlerList getHandlers() { throw new UnsupportedOperationException("stub"); }
    public static org.bukkit.event.HandlerList getHandlerList() { throw new UnsupportedOperationException("stub"); }
}
