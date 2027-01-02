package org.bukkit.event.inventory;

import org.bukkit.event.HandlerList;
import org.bukkit.inventory.Merchant;
import org.bukkit.inventory.MerchantInventory;
import org.bukkit.inventory.view.MerchantView;

public class TradeSelectEvent extends InventoryInteractEvent {
    private static final HandlerList HANDLERS = new HandlerList();
    private final int index;

    public TradeSelectEvent(MerchantView view, int index) {
        super(view);
        this.index = index;
    }
    @Override public MerchantView getView() { return (MerchantView) super.getView(); }
    @Override public MerchantInventory getInventory() { return getView().getTopInventory(); }
    public Merchant getMerchant() { return getView().getMerchant(); }
    public int getIndex() { return index; }
    public static HandlerList getHandlerList() { return HANDLERS; }
    @Override public HandlerList getHandlers() { return HANDLERS; }
}
