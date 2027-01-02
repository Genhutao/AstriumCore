package io.papermc.paper.event.player;

import java.util.Objects;
import org.bukkit.entity.Player;
import org.bukkit.event.Cancellable;
import org.bukkit.event.HandlerList;
import org.bukkit.event.player.PlayerEvent;
import org.bukkit.inventory.Merchant;
import org.bukkit.inventory.MerchantRecipe;

public class PlayerPurchaseEvent extends PlayerEvent implements Cancellable {
    private static final HandlerList HANDLERS = new HandlerList();
    private final Merchant merchant;
    private MerchantRecipe trade;
    private boolean reward, increase, cancelled;

    public PlayerPurchaseEvent(Player player, Merchant merchant, MerchantRecipe trade,
                               boolean rewardExp, boolean increaseTradeUses) {
        super(player);
        this.merchant = Objects.requireNonNull(merchant);
        this.trade = Objects.requireNonNull(trade);
        reward = rewardExp;
        increase = increaseTradeUses;
    }

    public Merchant getMerchant() { return merchant; }
    public MerchantRecipe getTrade() { return trade; }
    public void setTrade(MerchantRecipe value) { trade = Objects.requireNonNull(value); }
    public boolean isRewardingExp() { return reward; }
    public void setRewardExp(boolean value) { reward = value; }
    public boolean willIncreaseTradeUses() { return increase; }
    public void setIncreaseTradeUses(boolean value) { increase = value; }
    @Override public boolean isCancelled() { return cancelled; }
    @Override public void setCancelled(boolean value) { cancelled = value; }
    public static HandlerList getHandlerList() { return HANDLERS; }
    @Override public HandlerList getHandlers() { return HANDLERS; }
}
