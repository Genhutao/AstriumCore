package com.mcchajian.rt.inventory;

import com.mcchajian.rt.player.PlayerRegistry;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.block.BrewingStand;
import org.bukkit.block.DoubleChest;
import org.bukkit.block.Furnace;
import org.bukkit.entity.HumanEntity;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.inventory.*;

/** Placed inventories track the source incarnation. Snapshots are private mutable copies. */
class TileInventory extends StorageInventory {
    private static final IdentityHashMap<TileInventory, Boolean> PENDING = new IdentityHashMap<>();
    final ContainerState holder;
    final boolean live;
    TileImage image;

    static TileInventory create(ContainerState owner, TileImage image, boolean live) {
        if (image.second != null) return new Pair(owner, image);
        return switch (owner.type) {
            case BREWING -> new Brewing(owner, image, live);
            case FURNACE, BLAST_FURNACE, SMOKER -> new Cooking(owner, image, live);
            default -> new TileInventory(owner, image, live);
        };
    }

    private TileInventory(ContainerState holder, TileImage image, boolean live) {
        super(image.size());
        this.holder = holder;
        this.live = live;
        accept(image);
    }

    private void accept(TileImage next) {
        ItemStack[] items = next.copy();
        System.arraycopy(items, 0, slots, 0, slots.length);
        image = next;
    }

    @Override void readable() {
        if (!live) return;
        primary();
        flushBorrowed();
        TileImage now = image.fresh();
        if (now != image) accept(now);
    }

    @Override void replace(ItemStack[] next) {
        if (!live) {
            System.arraycopy(next, 0, slots, 0, slots.length);
            return;
        }
        primary();
        PENDING.remove(this);
        TileImage after = image.apply(next, 0, null, null);
        if (after == null) throw new IllegalStateException("Stale or invalid block inventory write");
        accept(after);
    }

    private static void primary() {
        if (!Bukkit.isPrimaryThread()) throw new IllegalStateException("Live inventory access off primary thread");
    }

    @Override void changed() {}
    @Override void borrowed(int slot) { if (live) PENDING.put(this, Boolean.TRUE); }

    @Override public synchronized ItemStack[] getContents() {
        readable();
        borrowed(0);
        return slots.clone();
    }

    static void flushBorrowed() {
        if (PENDING.isEmpty()) return;
        var iterator = PENDING.keySet().iterator();
        while (iterator.hasNext()) {
            var inventory = iterator.next();
            iterator.remove();
            if (!inventory.image.differs(inventory.slots)) continue;
            // Never retry an alias against a newer image. An intervening player
            // transaction takes precedence over this borrowed stack.
            inventory.replace(inventory.slots);
        }
    }

    @Override public InventoryType getType() { return holder.type; }
    @Override public InventoryHolder getHolder() { return getHolder(true); }
    @Override public InventoryHolder getHolder(boolean snapshot) {
        if (!live) return holder;
        readable();
        return ContainerState.from(image, snapshot);
    }

    @Override public Location getLocation() {
        if (!live) return holder.isPlaced() ? holder.getLocation() : null;
        var a = image.first;
        var b = image.second == null ? a : image.second;
        return new Location(image.world, (a.x() + b.x()) * 0.5, (a.y() + b.y()) * 0.5,
                            (a.z() + b.z()) * 0.5);
    }

    static List<HumanEntity> viewers(TileImage tile) {
        var result = new ArrayList<HumanEntity>();
        for (var player : PlayerRegistry.online()) {
            if (player.getWorld() != tile.world) continue;
            try {
                if (!(player.getOpenInventory() instanceof PlayerMenu view) || view.closed ||
                        view.image.window <= 0 || view.top instanceof VirtualInventory) continue;
                if (tile.at(view.image.x, view.image.y, view.image.z)) result.add(player);
            } catch (IllegalStateException leaving) {
                // Registry removal can trail native connection teardown.
            }
        }
        return result;
    }

    @Override public List<HumanEntity> getViewers() {
        if (!live) return List.of();
        readable();
        if (holder.type == InventoryType.CHEST && !image.joined) {
            var p = image.first;
            var joined = TileImage.read(image.world, p.x(), p.y(), p.z(), true);
            if (joined != null) return viewers(joined);
        }
        return viewers(image);
    }

    @Override public int close() {
        var viewers = getViewers();
        for (var player : viewers) player.closeInventory();
        return viewers.size();
    }

    private static final class Pair extends TileInventory implements DoubleChestInventory {
        private final DoubleChest combined = new DoubleChest(this);
        Pair(ContainerState owner, TileImage image) { super(owner, image, true); }
        private Inventory side(boolean right) {
            readable();
            TileImage half = image.side(right);
            return create(ContainerState.from(half, true), half, true);
        }
        @Override public Inventory getLeftSide() { return side(false); }
        @Override public Inventory getRightSide() { return side(true); }
        @Override public DoubleChest getHolder() { return combined; }
        @Override public InventoryHolder getHolder(boolean snapshot) { return combined; }
    }

    private static final class Cooking extends TileInventory implements CookingSlots {
        Cooking(ContainerState owner, TileImage image, boolean live) { super(owner, image, live); }
        @Override public Furnace getHolder() { return (Furnace) super.getHolder(); }
    }

    private static final class Brewing extends TileInventory implements BrewingSlots {
        Brewing(ContainerState owner, TileImage image, boolean live) { super(owner, image, live); }
        @Override public BrewingStand getHolder() { return (BrewingStand) super.getHolder(); }
    }
}
