package com.mcchajian.rt.inventory;

import com.mcchajian.rt.Bootstrap;
import com.mcchajian.rt.bukkit.BukkitBridge;
import com.mcchajian.rt.bukkit.McPlayer;
import com.mcchajian.rt.player.PlayerRegistry;
import java.nio.ByteBuffer;
import org.bukkit.GameMode;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.CraftItemEvent;
import org.bukkit.event.inventory.InventoryAction;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.inventory.Inventory;
import java.util.concurrent.ConcurrentHashMap;
import org.bukkit.inventory.CraftingInventory;
import org.bukkit.inventory.InventoryView;
import org.bukkit.inventory.Recipe;

/** Primary-thread view cache. Connection-thread callbacks transfer scalars only. */
public final class PlayerMenus {
    private static final ConcurrentHashMap<Integer, PlayerMenu> CUSTOM = new ConcurrentHashMap<>();
    private final McPlayer player;
    private PlayerMenu view;
    private PlayerMenu pending;

    public PlayerMenus(McPlayer player) { this.player = player; }

    private static PlayerMenu fromImage(McPlayer player, MenuImage image) {
        return image.type == InventoryType.BEACON ? new BeaconMenu(player, image) : new PlayerMenu(player, image);
    }

    public InventoryView current() {
        if (view != null && view.callbacks > 0 && !view.closed) return view;
        if (view != null) view.flush();
        MenuImage image = MenuImage.read(player.getEntityId());
        if (view != null && !view.closed && view.image.generation == image.generation) {
            view.update(image);
        } else {
            if (view != null) view.closed = true;
            view = fromImage(player, image);
        }
        return view;
    }

    public void close(InventoryCloseEvent.Reason reason) {
        ((PlayerMenu) current()).close(reason, true);
    }

    static boolean observesOpen() {
        return InventoryOpenEvent.getHandlerList().getRegisteredListeners().length != 0;
    }

    static byte[] beforeOpen(int entity, byte[] proposal) {
        byte[][] response = new byte[1][];
        String result = Bootstrap.runMenuAction(entity, () -> {
            McPlayer player = PlayerRegistry.get(entity);
            if (player == null || player.isDead() || !player.isOnline()) return "DENY";
            var menus = player.menuController();
            var image = new MenuImage(proposal);
            if (image.access != null && !image.access.permits(player)) {
                player.sendMessage("The container is locked.");
                return "DENY";
            }
            var next = fromImage(player, image);
            var original = next.title();
            var event = new InventoryOpenEvent(next);
            BukkitBridge.pluginManager().call(event);
            if (event.isCancelled() || PlayerRegistry.get(entity) != player ||
                    player.isDead() || !player.isOnline()) {
                next.closed = true;
                return "DENY";
            }
            if (event.titleOverride() != null) next.rename(event.titleOverride());
            if (image.access != null && !image.access.permits(player)) return "DENY";
            response[0] = next.title().equals(original) && (image.access == null || image.access.title == null)
                    ? new byte[0] : MenuImage.title(next.title());
            menus.pending = next;
            return "OK";
        });
        return "OK".equals(result) ? response[0] : null;
    }

    static void finishOpen(int entity, long generation, boolean opened) {
        Bootstrap.runMenuAction(entity, () -> {
            var player = PlayerRegistry.get(entity);
            if (player == null) return "GONE";
            var menus = player.menuController();
            var next = menus.pending;
            if (next == null || next.image.generation != generation) return "STALE";
            menus.pending = null;
            if (!opened) {
                next.closed = true;
                return "DENY";
            }
            var after = MenuImage.read(entity);
            if (after.generation != generation || after.type != next.type ||
                    after.top.length != next.image.top.length || after.x != next.image.x ||
                    after.y != next.image.y || after.z != next.image.z) {
                next.closed = true;
                return "STALE";
            }
            if (menus.view != null) menus.view.closed = true;
            menus.view = next;
            next.activated(after);
            return "OK";
        });
    }

    static VirtualInventory attached(int entity) {
        PlayerMenu opened = CUSTOM.get(entity);
        return opened == null ? null : (VirtualInventory) opened.top;
    }

    // Called under the native menu lock, including disconnect and dimension
    // changes. Unlink only. Plugin events must be dispatched before locking.
    static void detach(int entity) {
        PlayerMenu previous = CUSTOM.remove(entity);
        if (previous != null) ((VirtualInventory) previous.top).detach(previous.player);
    }

    public InventoryView open(Inventory inventory) {
        if (!(inventory instanceof VirtualInventory virtual))
            throw new IllegalArgumentException("Expected an inventory from Bukkit.createInventory");
        return open(new PlayerMenu(player, virtual));
    }

    public InventoryView openMerchant(org.bukkit.inventory.Merchant merchant, boolean force) {
        return open(new TradeMenu(player, merchant, null, force));
    }

    public InventoryView open(InventoryView candidate) {
        if (!(candidate instanceof PlayerMenu next) || next.player != player ||
                (!(next.top instanceof VirtualInventory) && !(next instanceof TradeMenu)) ||
                next.image.window != -1 || next.closed)
            throw new IllegalArgumentException("Expected an unopened view for this player");
        int entity = player.getEntityId();
        TradeMenu trade = next instanceof TradeMenu t ? t : null;
        VirtualInventory inventory = trade == null ? (VirtualInventory) next.top : null;
        int menuId = inventory == null ? 19 : inventory.menuId();
        if (trade != null && trade.book.isTrading() && !trade.force) return null;
        PlayerMenu previous = (PlayerMenu) current();
        var event = new InventoryOpenEvent(next);
        BukkitBridge.pluginManager().call(event);
        if (event.isCancelled() || previous != view || previous.closed || PlayerRegistry.get(entity) != player)
            return null;
        if (event.titleOverride() != null) next.rename(event.titleOverride());
        byte[] title = MenuImage.title(next.title());
        // Check serializability before closing any existing window.
        if (inventory != null) inventory.snapshot(0);
        else {
            synchronized (trade.book) { trade.book.offers(); }
            var owner = trade.book.getTrader();
            if (owner != null && !trade.force) return null;
            if (owner != null && owner != player) {
                owner.closeInventory(InventoryCloseEvent.Reason.OPEN_NEW);
                if (trade.book.isTrading() || previous != view || previous.closed) return null;
            }
        }
        if (previous.image.window > 0) {
            previous.close(InventoryCloseEvent.Reason.OPEN_NEW, true);
            if (!previous.closed || previous != view) return null;
            previous = (PlayerMenu) current();
        }
        if (trade != null) {
            if (!trade.acquire()) return null;
            try {
                if (!InventoryBridge.openCustom(entity, previous.image.generation, menuId, title)) return null;
                previous.closed = true;
                view = next;
                next.activated(MenuImage.read(entity));
                return next;
            } finally {
                if (view != next) TradeMenu.detach(entity);
            }
        }
        if (CUSTOM.putIfAbsent(entity, next) != null) return null;
        try {
            inventory.attach(player);
            if (!InventoryBridge.openCustom(entity, previous.image.generation, menuId, title)) return null;
            previous.closed = true;
            next.accept(MenuImage.read(entity));
            return view = next;
        } finally {
            if (view != next && CUSTOM.remove(entity, next)) inventory.detach(player);
        }
    }

    static void beforeClose(int entity, int window) {
        if (InventoryCloseEvent.getHandlerList().getRegisteredListeners().length == 0) return;
        Bootstrap.runMenuAction(entity, () -> {
            var player = PlayerRegistry.get(entity);
            if (player != null) {
                var view = (PlayerMenu) player.getOpenInventory();
                if (view.image.window == window) view.close(InventoryCloseEvent.Reason.PLAYER, false);
            }
            return "OK";
        });
    }

    // Negative replies never enter the native transaction planner. A completed
    // write-through drop may have already sent the authoritative window state.
    private static final long ALREADY_SYNCED = -2;
    // The player-inventory debit succeeded without changing the window state.
    // Ask native code to publish it once and confirm the legacy transaction.
    private static final long COMMITTED_NEEDS_SYNC = -3;

    static long beforeClick(int entity, int window, int state, int slot, int button, int mode) {
        if (!TradeMenu.observes(entity, slot) && !MenuActions.needsDrop(slot, mode) &&
                InventoryClickEvent.getHandlerList().getRegisteredListeners().length == 0) return 0;
        String result = Bootstrap.runMenuAction(entity,
                () -> Long.toString(click(entity, window, state, slot, button, mode)));
        try { return Long.parseLong(result); }
        catch (NumberFormatException aborted) { return -1; }
    }

    private static long click(int entity, int window, int state, int raw, int button, int mode) {
        McPlayer player = PlayerRegistry.get(entity);
        if (player == null || raw < 0 && raw != InventoryView.OUTSIDE && raw != -1) return -1;
        var view = (PlayerMenu) player.getOpenInventory();
        var image = view.image;
        if (image.window != window || image.state != state ||
                raw >= (window == 0 ? InventoryLayout.MENU_SIZE : image.top.length + 36)) return -1;
        var click = clickType(button, mode);
        if (click == ClickType.UNKNOWN) return -1;
        byte[] before = InventoryBridge.inventorySnapshot(entity, InventoryFrame.ALL, 0);
        if (before == null || before.length < Long.BYTES) return -1;
        long revision = ByteBuffer.wrap(before).getLong();
        if (revision <= 0) return -1;
        view.callbacks++;
        try {
            var slot = view.getSlotType(raw);
            InventoryAction action = action(view, raw, button, mode);
            int key = click == ClickType.NUMBER_KEY ? button : -1;
            Recipe recipe = raw == 0 && view.top instanceof CraftingInventory grid ? grid.getRecipe() : null;
            InventoryClickEvent event = recipe == null
                    ? new InventoryClickEvent(view, slot, raw, click, action, key)
                    : new CraftItemEvent(recipe, view, slot, raw, click, action, key);
            if (player.getGameMode() == GameMode.SPECTATOR) event.setCancelled(true);
            BukkitBridge.pluginManager().call(event);
            view.flush();
            if (event.isCancelled() || view.closed || PlayerRegistry.get(entity) != player
                    || !image.matches(MenuImage.read(entity))) return -1;
            if (raw == 2 && view instanceof TradeMenu trade) {
                var plan = TradePlan.begin(trade, revision);
                return plan != null && plan.purchase(button, mode) ? ALREADY_SYNCED : -1;
            }
            if (MenuActions.needsDrop(raw, mode)) {
                if (mode == 4 && raw < 0) return -1;
                boolean dropped = MenuActions.drop(view, raw, button, revision);
                if (!dropped) return -1;
                return view.image.state != state ? ALREADY_SYNCED : COMMITTED_NEEDS_SYNC;
            }
            return revision;
        } finally { view.callbacks--; }
    }

    private static ClickType clickType(int button, int mode) {
        return switch (mode) {
            case 0 -> button == 0 ? ClickType.LEFT : button == 1 ? ClickType.RIGHT : ClickType.UNKNOWN;
            case 1 -> button == 0 ? ClickType.SHIFT_LEFT : button == 1 ? ClickType.SHIFT_RIGHT : ClickType.UNKNOWN;
            case 2 -> button == 40 ? ClickType.SWAP_OFFHAND :
                    button >= 0 && button <= 8 ? ClickType.NUMBER_KEY : ClickType.UNKNOWN;
            case 3 -> button == 2 ? ClickType.MIDDLE : ClickType.UNKNOWN;
            case 4 -> button == 0 ? ClickType.DROP : button == 1 ? ClickType.CONTROL_DROP : ClickType.UNKNOWN;
            case 6 -> button == 0 || button == 1 ? ClickType.DOUBLE_CLICK : ClickType.UNKNOWN;
            default -> ClickType.UNKNOWN;
        };
    }

    private static InventoryAction action(PlayerMenu view, int raw, int button, int mode) {
        var slot = view.getItem(raw);
        var hand = view.getCursor();
        boolean empty = StorageInventory.empty(slot);
        boolean carried = !StorageInventory.empty(hand);
        if (mode == 0 && raw == InventoryView.OUTSIDE && carried)
            return button == 0 ? InventoryAction.DROP_ALL_CURSOR : InventoryAction.DROP_ONE_CURSOR;
        if (raw < 0) return InventoryAction.NOTHING;
        if (raw == 2 && view instanceof TradeMenu && !empty) {
            if (mode == 0 && !carried) return InventoryAction.PICKUP_ALL;
            if (mode == 4 && !carried) return InventoryAction.DROP_ALL_SLOT;
        }
        return switch (mode) {
            case 0 -> {
                if (!carried) yield empty ? InventoryAction.NOTHING : button == 0
                        ? InventoryAction.PICKUP_ALL : InventoryAction.PICKUP_HALF;
                boolean output = view.getSlotType(raw) == InventoryType.SlotType.RESULT;
                if (output) yield !empty && slot.isSimilar(hand)
                        && slot.getAmount() + hand.getAmount() <= hand.getMaxStackSize()
                            ? InventoryAction.PICKUP_ALL : InventoryAction.NOTHING;
                if (empty) yield button == 0 ? InventoryAction.PLACE_ALL : InventoryAction.PLACE_ONE;
                if (!slot.isSimilar(hand)) yield InventoryAction.SWAP_WITH_CURSOR;
                int room = Math.min(slot.getMaxStackSize(), view.getInventory(raw).getMaxStackSize())
                        - slot.getAmount();
                if (room <= 0) yield InventoryAction.NOTHING;
                yield button == 1 || room == 1 ? InventoryAction.PLACE_ONE :
                        room < hand.getAmount() ? InventoryAction.PLACE_SOME : InventoryAction.PLACE_ALL;
            }
            case 1 -> empty ? InventoryAction.NOTHING : InventoryAction.MOVE_TO_OTHER_INVENTORY;
            case 2 -> empty && StorageInventory.empty(view.player.getInventory().getItem(button))
                    ? InventoryAction.NOTHING : InventoryAction.HOTBAR_SWAP;
            case 3 -> !empty && !carried && view.player.getGameMode() == GameMode.CREATIVE
                    ? InventoryAction.CLONE_STACK : InventoryAction.NOTHING;
            case 4 -> empty || carried ? InventoryAction.NOTHING : button == 0
                    ? InventoryAction.DROP_ONE_SLOT : InventoryAction.DROP_ALL_SLOT;
            case 6 -> carried && (view.top.contains(hand.getType()) ||
                    view.getBottomInventory().contains(hand.getType()))
                    ? InventoryAction.COLLECT_TO_CURSOR : InventoryAction.NOTHING;
            default -> InventoryAction.UNKNOWN;
        };
    }
}
