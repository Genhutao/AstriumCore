package org.bukkit.event.inventory;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import org.bukkit.event.HandlerList;
import org.bukkit.inventory.InventoryView;
import org.bukkit.inventory.ItemStack;

public class InventoryDragEvent extends InventoryInteractEvent {
    private final DragType type;
    private final Map<Integer, ItemStack> items;
    private final Set<Integer> slots;
    private final ItemStack original;
    private ItemStack cursor;

    public InventoryDragEvent(InventoryView view, ItemStack newCursor, ItemStack oldCursor,
                              boolean right, Map<Integer, ItemStack> slots) {
        super(view);
        type = right ? DragType.SINGLE : DragType.EVEN;
        original = oldCursor.clone();
        cursor = newCursor;
        items = Collections.unmodifiableMap(new LinkedHashMap<>(slots));
        Set<Integer> converted = new LinkedHashSet<>();
        for (int raw : items.keySet()) converted.add(view.convertSlot(raw));
        this.slots = Collections.unmodifiableSet(converted);
    }

    public DragType getType() { return type; }
    public ItemStack getCursor() { return cursor; }
    public void setCursor(ItemStack stack) { cursor = stack; }
    public ItemStack getOldCursor() { return original.clone(); }
    public Map<Integer, ItemStack> getNewItems() { return items; }
    public Set<Integer> getRawSlots() { return items.keySet(); }
    public Set<Integer> getInventorySlots() { return slots; }

    private static final HandlerList HANDLERS = new HandlerList();
    @Override public HandlerList getHandlers() { return HANDLERS; }
    public static HandlerList getHandlerList() { return HANDLERS; }
}
