package org.bukkit.event.inventory;

import org.bukkit.event.HandlerList;
import org.bukkit.event.inventory.InventoryType.SlotType;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryView;
import org.bukkit.inventory.ItemStack;

public class InventoryClickEvent extends InventoryInteractEvent {
    private final SlotType type;
    private final ClickType click;
    private final InventoryAction action;
    private final int rawSlot;
    private final int slot;
    private final int key;
    private ItemStack outside;

    public InventoryClickEvent(InventoryView view, SlotType type, int rawSlot,
                               ClickType click, InventoryAction action) {
        this(view, type, rawSlot, click, action, -1);
    }

    public InventoryClickEvent(InventoryView view, SlotType type, int rawSlot,
                               ClickType click, InventoryAction action, int key) {
        super(view);
        this.type = type;
        this.rawSlot = rawSlot;
        this.slot = view.convertSlot(rawSlot);
        this.click = click;
        this.action = action;
        this.key = key;
    }

    public SlotType getSlotType() { return type; }
    public int getRawSlot() { return rawSlot; }
    public int getSlot() { return slot; }
    public Inventory getClickedInventory() { return getView().getInventory(rawSlot); }
    public int getHotbarButton() { return key; }
    public InventoryAction getAction() { return action; }
    public ClickType getClick() { return click; }
    public boolean isLeftClick() { return click.isLeftClick(); }
    public boolean isRightClick() { return click.isRightClick(); }
    public boolean isShiftClick() { return click.isShiftClick(); }
    public ItemStack getCursor() { return getView().getCursor(); }
    @Deprecated public void setCursor(ItemStack item) { getView().setCursor(item); }
    public ItemStack getCurrentItem() {
        return type == SlotType.OUTSIDE ? outside : getView().getItem(rawSlot);
    }
    public void setCurrentItem(ItemStack item) {
        if (type == SlotType.OUTSIDE) outside = item;
        else getView().setItem(rawSlot, item);
    }

    private static final HandlerList HANDLERS = new HandlerList();
    public static HandlerList getHandlerList() { return HANDLERS; }
    @Override public HandlerList getHandlers() { return HANDLERS; }
}
