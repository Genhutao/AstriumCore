package io.papermc.paper.event.player;

public class PlayerPurchaseEvent extends org.bukkit.event.player.PlayerEvent implements org.bukkit.event.Cancellable {
    private static final org.bukkit.event.HandlerList HANDLER_LIST = null;
    private final org.bukkit.inventory.Merchant merchant = null;
    private boolean rewardExp = false;
    private boolean increaseTradeUses = false;
    private org.bukkit.inventory.MerchantRecipe trade = null;
    private boolean cancelled = false;
    public PlayerPurchaseEvent() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.inventory.Merchant getMerchant() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.inventory.MerchantRecipe getTrade() { throw new UnsupportedOperationException("stub"); }
    public void setTrade(org.bukkit.inventory.MerchantRecipe p0) { throw new UnsupportedOperationException("stub"); }
    public boolean isRewardingExp() { throw new UnsupportedOperationException("stub"); }
    public void setRewardExp(boolean p0) { throw new UnsupportedOperationException("stub"); }
    public boolean willIncreaseTradeUses() { throw new UnsupportedOperationException("stub"); }
    public void setIncreaseTradeUses(boolean p0) { throw new UnsupportedOperationException("stub"); }
    public boolean isCancelled() { throw new UnsupportedOperationException("stub"); }
    public void setCancelled(boolean p0) { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.HandlerList getHandlers() { throw new UnsupportedOperationException("stub"); }
    public static org.bukkit.event.HandlerList getHandlerList() { throw new UnsupportedOperationException("stub"); }
}
