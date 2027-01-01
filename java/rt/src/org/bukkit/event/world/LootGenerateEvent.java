package org.bukkit.event.world;

import java.util.Collection;
import java.util.List;
import org.bukkit.World;
import org.bukkit.entity.Entity;
import org.bukkit.event.Cancellable;
import org.bukkit.event.HandlerList;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.loot.LootContext;
import org.bukkit.loot.LootTable;

/** Inventory population exposes a mutable result before any slots are selected. */
public class LootGenerateEvent extends WorldEvent implements Cancellable {
    private static final HandlerList HANDLERS = new HandlerList();
    private final Entity entity;
    private final InventoryHolder holder;
    private final LootTable table;
    private final LootContext context;
    private final List<ItemStack> loot;
    private final boolean plugin;
    private boolean cancelled;

    public LootGenerateEvent(World world, Entity entity, InventoryHolder holder, LootTable table,
                             LootContext context, List<ItemStack> loot, boolean plugin) {
        super(world);
        this.entity = entity;
        this.holder = holder;
        this.table = table;
        this.context = context;
        this.loot = loot;
        this.plugin = plugin;
    }

    public Entity getEntity() { return entity; }
    public InventoryHolder getInventoryHolder() { return holder; }
    public LootTable getLootTable() { return table; }
    public LootContext getLootContext() { return context; }
    public List<ItemStack> getLoot() { return loot; }
    public void setLoot(Collection<ItemStack> items) {
        loot.clear();
        if (items != null) loot.addAll(items);
    }
    public boolean isPlugin() { return plugin; }
    @Override public boolean isCancelled() { return cancelled; }
    @Override public void setCancelled(boolean cancel) { cancelled = cancel; }
    @Override public HandlerList getHandlers() { return HANDLERS; }
    public static HandlerList getHandlerList() { return HANDLERS; }
}
