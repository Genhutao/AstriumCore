package com.mcchajian.rt.inventory;

import com.mcchajian.rt.bukkit.BukkitBridge;
import com.mcchajian.rt.bukkit.McPlayer;
import com.mcchajian.rt.player.PlayerRegistry;
import com.mcchajian.rt.recipe.RecipeRegistry;
import java.util.List;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.bukkit.Location;
import org.bukkit.entity.HumanEntity;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.event.inventory.InventoryType.SlotType;
import org.bukkit.inventory.CraftingInventory;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.InventoryView;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.MenuType;
import org.bukkit.inventory.Recipe;

/** A view belongs to one connection and one open/close generation, even after a window id wraps. */
class PlayerMenu implements InventoryView {
    final McPlayer player;
    final int entity;
    final Inventory top;
    final InventoryType type;
    private final String originalTitle;
    private Component currentTitle;
    private ItemStack cursor;
    MenuImage image;
    int callbacks;
    boolean closed;
    boolean closing;

    PlayerMenu(McPlayer player, MenuImage image) {
        this.player = player;
        entity = player.getEntityId();
        type = image.type;
        if (image.access != null && image.access.title != null) {
            currentTitle = image.access.title;
            originalTitle = getTitle();
        } else {
            originalTitle = type == InventoryType.CHEST && image.top.length == 54
                    ? "Large Chest" : type.getDefaultTitle();
            currentTitle = Component.text(originalTitle);
        }
        top = switch (type) {
            case CRAFTING, WORKBENCH -> new Grid(image.top.length);
            case ENDER_CHEST -> player.getEnderChest();
            case FURNACE, SMOKER, BLAST_FURNACE -> new OvenTop();
            case BREWING -> new BrewingTop();
            case BEACON -> new BeaconTop();
            case CHEST -> image.top.length == 54 ? new DoubleTop() : new Top(image.top.length);
            default -> new Top(image.top.length);
        };
        accept(image);
    }

    PlayerMenu(McPlayer player, Component title) {
        this.player = player;
        entity = player.getEntityId();
        type = InventoryType.MERCHANT;
        top = new TradeMenu.Inputs(this);
        image = new MenuImage(type, 3);
        currentTitle = title;
        originalTitle = getTitle();
    }

    PlayerMenu(McPlayer player, VirtualInventory inventory) {
        this.player = player;
        entity = player.getEntityId();
        type = inventory.getType();
        top = inventory;
        image = new MenuImage(inventory);
        currentTitle = inventory.title;
        originalTitle = getTitle();
    }

    void accept(MenuImage next) {
        image = next;
        cursor = MenuImage.copy(next.cursor);
        if (top instanceof Top storage) {
            for (int i = 0; i < next.top.length; ++i)
                storage.slots[i] = MenuImage.copy(next.top[i]);
            storage.exposed = false;
        }
    }

    private void check() {
        if (closed || PlayerRegistry.get(entity) != player)
            throw new IllegalStateException("Expired inventory view");
    }

    void update(MenuImage next) {
        if (next.generation != image.generation || next.type != type || next.window != image.window) {
            closed = true;
            throw new IllegalStateException("Inventory view changed");
        }
        if (!image.matches(next)) accept(next);
    }

    void refresh() {
        check();
        if (callbacks != 0 || image.window == -1) return;
        flush();
        update(MenuImage.read(entity));
    }

    void flush() {
        if (closed || image.window == -1) return;
        if ((top instanceof Top storage && storage.exposed) || !MenuImage.same(cursor, image.cursor))
            write(top instanceof Top storage ? storage.slots : null, cursor);
    }

    private void write(ItemStack[] proposed, ItemStack carried) {
        check();
        if (image.window == -1) {
            if (top instanceof VirtualInventory) throw new IllegalStateException("Inventory is not open");
            if (proposed != null && top instanceof Top storage)
                System.arraycopy(proposed, 0, storage.slots, 0, storage.getSize());
            cursor = MenuImage.copy(carried);
            return;
        }
        if (image.write(entity, proposed, carried)) update(MenuImage.read(entity));
    }

    void activated(MenuImage after) {
        var old = image;
        var edits = top instanceof Top storage ? storage.slots.clone() : null;
        var hand = cursor;
        accept(after);
        if (edits != null) {
            // Preserve intervening changes, including another viewer moving
            // a stack while an open listener was running on the tick thread.
            boolean modified = false;
            for (int i = 0; i < edits.length; ++i) {
                if (MenuImage.same(old.top[i], edits[i]) || !MenuImage.same(old.top[i], after.top[i]))
                    edits[i] = after.top[i];
                else modified = true;
            }
            if (!modified) edits = null;
        }
        if (edits != null || hand != null) write(edits, hand);
    }

    @Override public Inventory getTopInventory() { return top; }
    @Override public Inventory getBottomInventory() { return player.getInventory(); }
    @Override public HumanEntity getPlayer() { return player; }
    @Override public InventoryType getType() { return type; }
    @Override public int countSlots() { return top.getSize() + getBottomInventory().getSize(); }
    @Override public ItemStack getCursor() {
        refresh();
        return cursor == null ? ItemStack.empty() : cursor;
    }
    @Override public void setCursor(ItemStack item) {
        refresh();
        write(top instanceof Top storage ? storage.slots : null, item);
    }

    @Override public Inventory getInventory(int raw) {
        if (raw == OUTSIDE || raw == -1) return null;
        if (raw < 0 || raw >= countSlots()) throw new IllegalArgumentException("Invalid raw slot " + raw);
        return raw < top.getSize() ? top : getBottomInventory();
    }

    @Override public int convertSlot(int raw) {
        if (raw < top.getSize()) return raw;
        if (type == InventoryType.CRAFTING) return InventoryLayout.localSlotOf(raw);
        int bottom = raw - top.getSize();
        return bottom < 27 ? bottom + 9 : bottom - 27;
    }

    @Override public ItemStack getItem(int raw) {
        Inventory inventory = getInventory(raw);
        return inventory == null ? null : inventory.getItem(convertSlot(raw));
    }

    @Override public void setItem(int raw, ItemStack stack) {
        refresh();
        Inventory inventory = getInventory(raw);
        if (inventory != null) inventory.setItem(convertSlot(raw), stack);
        else if (!StorageInventory.empty(stack)) player.getWorld().dropItem(player.getLocation(), stack);
    }

    @Override public SlotType getSlotType(int raw) {
        if (raw < 0) return SlotType.OUTSIDE;
        if (raw >= top.getSize()) {
            if (type == InventoryType.CRAFTING) {
                if (raw < 9) return SlotType.ARMOR;
                return raw >= 36 ? SlotType.QUICKBAR : SlotType.CONTAINER;
            }
            return raw >= top.getSize() + 27 ? SlotType.QUICKBAR : SlotType.CONTAINER;
        }
        return switch (type) {
            case CRAFTING, WORKBENCH -> raw == 0 ? SlotType.RESULT : SlotType.CRAFTING;
            case FURNACE, BLAST_FURNACE, SMOKER -> raw == 2 ? SlotType.RESULT
                    : raw == 1 ? SlotType.FUEL : SlotType.CRAFTING;
            case BREWING -> raw == 3 ? SlotType.FUEL : SlotType.CRAFTING;
            case ENCHANTING -> SlotType.CRAFTING;
            case ANVIL, GRINDSTONE, CARTOGRAPHY, MERCHANT, STONECUTTER, SMITHING, LOOM ->
                    raw == top.getSize() - 1 ? SlotType.RESULT : SlotType.CRAFTING;
            default -> SlotType.CONTAINER;
        };
    }

    @Override public void open() {
        if (image.window == -1) player.openInventory(this);
        else refresh();
    }

    @Override public void close() { close(InventoryCloseEvent.Reason.PLUGIN, true); }

    void close(InventoryCloseEvent.Reason reason, boolean send) {
        if (closed || closing || image.window == -1) return;
        closing = true;
        try {
            if (InventoryCloseEvent.getHandlerList().getRegisteredListeners().length != 0) {
                callbacks++;
                try {
                    BukkitBridge.pluginManager().call(new InventoryCloseEvent(this, reason));
                } finally { callbacks--; }
            }
            flush();
            if (!send || InventoryBridge.closeMenu(entity, image.generation)) closed = true;
        } finally {
            closing = false;
        }
    }

    @Override public boolean setProperty(Property property, int value) {
        if (closed || image.window <= 0 || property.getType() != type) return false;
        return InventoryBridge.propertyMenu(entity, image.generation, property.getId(), value);
    }

    @Override public String getOriginalTitle() { return originalTitle; }
    @Override public Component title() { return currentTitle; }
    @Override public String getTitle() {
        return LegacyComponentSerializer.legacySection().serialize(currentTitle);
    }
    @Override public void setTitle(String title) { rename(VirtualInventory.legacy(title)); }

    void rename(Component title) {
        check();
        if (currentTitle.equals(title)) return;
        if (image.window != -1) {
            if (!InventoryBridge.titleMenu(entity, image.generation, MenuImage.title(title)))
                throw new IllegalStateException("Cannot rename this inventory");
            update(MenuImage.read(entity));
        }
        currentTitle = title;
    }
    @Override public MenuType getMenuType() {
        return type == InventoryType.CHEST ? switch (top.getSize()) {
            case 9 -> MenuType.GENERIC_9X1;
            case 18 -> MenuType.GENERIC_9X2;
            case 36 -> MenuType.GENERIC_9X4;
            case 45 -> MenuType.GENERIC_9X5;
            case 54 -> MenuType.GENERIC_9X6;
            default -> MenuType.GENERIC_9X3;
        } : type.getMenuType();
    }

    class Top extends StorageInventory {
        boolean exposed;
        Top(int size) { super(size); }
        @Override void readable() { refresh(); }
        @Override void borrowed(int slot) { exposed = true; }
        @Override void changed() {}
        @Override void replace(ItemStack[] next) { write(next, cursor); }
        boolean blockBacked() {
            return switch (type) {
                case CHEST, BARREL, HOPPER, DISPENSER, DROPPER, BREWING, FURNACE, SMOKER,
                        BLAST_FURNACE, SHULKER_BOX -> true;
                default -> false;
            };
        }
        @Override public InventoryHolder getHolder() { return getHolder(true); }
        @Override public InventoryHolder getHolder(boolean snapshot) {
            if (!blockBacked()) return type == InventoryType.CRAFTING ? player : null;
            refresh();
            var state = player.getWorld().getBlockAt(image.x, image.y, image.z).getState(snapshot);
            return state instanceof ContainerState tile && tile.type == type ? tile : null;
        }
        @Override public InventoryType getType() { return type; }
        @Override public List<HumanEntity> getViewers() {
            if (closed) return List.of();
            if (!blockBacked() || PlayerRegistry.onlineCount() <= 1) return List.of(player);
            TileImage tile = TileImage.read((com.mcchajian.rt.bukkit.McWorld) player.getWorld(),
                    image.x, image.y, image.z, type == InventoryType.CHEST);
            return tile == null ? List.of(player) : TileInventory.viewers(tile);
        }
        @Override public int close() {
            if (closed) return 0;
            PlayerMenu.this.close();
            return closed ? 1 : 0;
        }
        @Override public Location getLocation() {
            return type == InventoryType.CRAFTING ? player.getLocation()
                    : new Location(player.getWorld(), image.x, image.y, image.z);
        }

        @Override public synchronized ItemStack[] getContents() {
            readable();
            exposed = true;
            return slots.clone();
        }
    }

    private final class OvenTop extends Top implements CookingSlots {
        OvenTop() { super(3); }
        @Override public org.bukkit.block.Furnace getHolder() {
            return (org.bukkit.block.Furnace) super.getHolder();
        }
    }

    private final class BeaconTop extends Top implements org.bukkit.inventory.BeaconInventory {
        BeaconTop() { super(1); super.setMaxStackSize(1); }
        @Override public ItemStack getItem() { return getItem(0); }
        @Override public void setItem(ItemStack item) { setItem(0, item); }
        @Override void replace(ItemStack[] next) {
            if (!empty(next[0]) && !BeaconMenu.payment(next[0]))
                throw new IllegalArgumentException("Expected a single beacon payment");
            super.replace(next);
        }
    }

    private final class BrewingTop extends Top implements BrewingSlots {
        BrewingTop() { super(5); }
        @Override public org.bukkit.block.BrewingStand getHolder() {
            return (org.bukkit.block.BrewingStand) super.getHolder();
        }
    }

    private final class DoubleTop extends Top implements org.bukkit.inventory.DoubleChestInventory {
        private final org.bukkit.block.DoubleChest pair = new org.bukkit.block.DoubleChest(this);
        DoubleTop() { super(54); }
        private org.bukkit.inventory.DoubleChestInventory live() {
            var holder = super.getHolder(true);
            if (holder == null || !(holder.getInventory() instanceof org.bukkit.inventory.DoubleChestInventory both))
                throw new IllegalStateException("Chest is no longer paired");
            return both;
        }
        @Override public Inventory getLeftSide() { return live().getLeftSide(); }
        @Override public Inventory getRightSide() { return live().getRightSide(); }
        @Override public org.bukkit.block.DoubleChest getHolder() { return pair; }
        @Override public InventoryHolder getHolder(boolean snapshot) { return pair; }
        @Override public Location getLocation() { return live().getLocation(); }
    }

    private final class Grid extends Top implements CraftingInventory {
        Grid(int size) { super(size); }
        @Override public ItemStack getResult() { return getItem(0); }
        @Override public void setResult(ItemStack result) { setItem(0, result); }
        @Override public Recipe getRecipe() {
            readable();
            return image.recipe.isEmpty() ? null : RecipeRegistry.getRecipeById(image.recipe);
        }
        @Override public ItemStack[] getMatrix() {
            return java.util.Arrays.copyOfRange(getContents(), 1, getSize());
        }
        @Override public void setMatrix(ItemStack[] matrix) {
            if (matrix.length >= getSize()) throw new IllegalArgumentException("Too many ingredients");
            ItemStack[] next = new ItemStack[getSize()];
            next[0] = getResult();
            System.arraycopy(matrix, 0, next, 1, matrix.length);
            setContents(next);
        }
        @Override public ItemStack[] getStorageContents() { return getMatrix(); }
        @Override public void setStorageContents(ItemStack[] items) { setMatrix(items); }
    }
}
