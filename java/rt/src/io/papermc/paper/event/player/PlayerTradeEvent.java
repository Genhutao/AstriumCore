package io.papermc.paper.event.player;

import org.bukkit.entity.AbstractVillager;
import org.bukkit.entity.Player;
import org.bukkit.inventory.MerchantRecipe;

public class PlayerTradeEvent extends PlayerPurchaseEvent {
    public PlayerTradeEvent(Player player, AbstractVillager merchant, MerchantRecipe trade,
                            boolean rewardExp, boolean increaseTradeUses) {
        super(player, merchant, trade, rewardExp, increaseTradeUses);
    }
    @Override public AbstractVillager getMerchant() { return (AbstractVillager) super.getMerchant(); }
    public static org.bukkit.event.HandlerList getHandlerList() { return PlayerPurchaseEvent.getHandlerList(); }
    public AbstractVillager getVillager() { return getMerchant(); }
}
