package com.mcchajian.rt.inventory;

import com.destroystokyo.paper.entity.villager.Reputation;
import com.mcchajian.rt.bukkit.BukkitBridge;
import com.mcchajian.rt.entity.MobViews;
import com.mcchajian.rt.entity.VillagerState;
import com.mcchajian.rt.player.PlayerRegistry;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import org.bukkit.GameMode;
import org.bukkit.entity.Villager;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.Merchant;

/** Primary-thread owner of live villagers' offers. Persistent state resides in the world. */
public final class VillagerTrades {
    private VillagerTrades() {}

    private static final Map<UUID, VillagerBook> BOOKS = new HashMap<>();
    private static VillagerBook[] snapshot;
    private static long now;
    static long now() { return now; }

    private static VillagerBook find(Villager actor, boolean create) {
        var state = VillagerState.read(actor);
        if (state == null) throw new IllegalStateException("Villager is no longer in the world");
        var entry = BOOKS.get(state.uuid());
        if (entry != null && (entry.actor.getEntityId() != actor.getEntityId() ||
                entry.state.profession() != state.profession())) {
            discard(entry);
            // A close listener may already have opened the new profession.
            entry = BOOKS.get(state.uuid());
            state = VillagerState.read(actor);
            if (state == null) throw new IllegalStateException("Villager disappeared during close");
        }
        if (entry == null) {
            entry = new VillagerBook(actor, state);
            BOOKS.put(state.uuid(), entry);
            snapshot = null;
        } else if (entry.state.revision() != state.revision()) {
            entry.load(state);
        }
        entry.touched = now;
        if (create) entry.initialize();
        return entry;
    }

    static McMerchant resolve(Villager actor) { return find(actor, true).menu; }
    public static Merchant book(Villager actor) { return resolve(actor); }
    public static boolean addTrades(Villager actor, int count) {
        var entry = find(actor, false);
        return entry.roll(count, false, entry.state.level());
    }
    public static void reset(Villager actor) {
        var before = BOOKS.get(actor.getUniqueId());
        if (before != null && before.state.profession() != actor.getProfession()) discard(before);
        // A career change already invalidated the old book. The first query
        // or player interaction supplies the new offers, including callbacks.
        var state = VillagerState.read(actor);
        if (state == null) return;
        var bytes = state.book();
        if (bytes == null || bytes.length == 0) return;
        var entry = find(actor, false);
        if (entry.employed()) entry.roll(2, true, entry.state.level());
        else entry.menu.setRecipes(java.util.List.of());
    }
    public static void restock(Villager actor) { find(actor, true).replenish(true); }
    public static void updateDemand(Villager actor) { find(actor, true).replenish(false); }

    @SuppressWarnings("unchecked")
    public static Object reputation(Villager actor, String operation, Object[] args) {
        var entry = find(actor, true);
        switch (operation) {
            case "getReputation" -> { return entry.customer((UUID) args[0]); }
            case "getReputations" -> { return entry.customers(); }
            case "setReputation" -> {
                var next = entry.customers();
                next.put((UUID) args[0], (Reputation) args[1]);
                entry.customers(next);
            }
            case "setReputations" -> entry.customers((Map<UUID, Reputation>) args[0]);
            case "clearReputations" -> entry.customers(Map.of());
            default -> throw new IllegalArgumentException("Unknown reputation operation");
        }
        return null;
    }

    public static int interact(int dimension, int wire, int actorId, int hand) {
        var player = PlayerRegistry.get(actorId);
        var actor = MobViews.villager(dimension, wire);
        if (player == null || actor == null || player.isDead() || player.getGameMode() == GameMode.SPECTATOR ||
                player.getWorld() != actor.getWorld() || hand < 0 || hand > 1) return 0;
        var equipment = hand == 0 ? EquipmentSlot.HAND : EquipmentSlot.OFF_HAND;
        var event = new PlayerInteractEntityEvent(player, actor, equipment);
        var manager = BukkitBridge.pluginManager();
        if (manager != null) manager.call(event);
        if (event.isCancelled() || player.isSneaking() || player.isDead() ||
                !player.isOnline() || !actor.isValid() || !actor.isAdult() ||
                player.getWorld() != actor.getWorld() || player.getGameMode() == GameMode.SPECTATOR)
            return 0;
        var book = resolve(actor);
        if (book.isTrading()) return 0;
        if (book.getRecipeCount() == 0) {
            actor.shakeHead();
            return -1;
        }
        return player.openMerchant(actor, false) == null ? 0 : 1;
    }

    private static void discard(VillagerBook entry) {
        if (!BOOKS.remove(entry.state.uuid(), entry)) return;
        snapshot = null;
        var view = entry.menu.view();
        try {
            if (view != null && !view.closed)
                view.close(InventoryCloseEvent.Reason.UNLOADED, true);
        } finally {
            var replacement = BOOKS.get(entry.state.uuid());
            if (entry.shouldRelease() && (replacement == null || !replacement.menu.isTrading())) entry.stop();
        }
    }

    public static void tick(long tick) {
        now = tick;
        if (BOOKS.isEmpty()) return;
        // Callbacks can open or remove another villager. Rebuild the view
        // only when membership changes, never once per world tick.
        if (snapshot == null) snapshot = BOOKS.values().toArray(VillagerBook[]::new);
        for (var entry : snapshot) {
            if (BOOKS.get(entry.state.uuid()) != entry) continue;
            try {
                tick(entry, tick);
            } catch (RuntimeException badState) {
                // Isolate malformed persistent records without overwriting them.
                try { discard(entry); }
                catch (RuntimeException closeFailure) { badState.addSuppressed(closeFailure); }
                System.getLogger(VillagerTrades.class.getName()).log(System.Logger.Level.WARNING,
                        "Could not update villager " + entry.state.uuid(), badState);
            }
        }
    }

    private static void tick(VillagerBook entry, long tick) {
        if (entry.shouldRelease()) entry.stop();
        if (tick % 5 != 0) return;
        var view = entry.menu.view();
        boolean promotion = entry.state.level() < 5 && entry.employed() &&
                entry.state.experience() >= VillagerCatalog.threshold(entry.state.level());
        if (view == null && !promotion) {
            if (tick - entry.touched > 600 || tick < entry.touched) discard(entry);
            return;
        }
        var live = VillagerState.read(entry.actor);
        if (live == null || live.profession() != entry.state.profession()) {
            discard(entry);
            return;
        }
        if (live.revision() != entry.state.revision()) entry.load(live);
        if (view != null) {
            entry.touched = tick;
            if (!view.active())
                view.close(InventoryCloseEvent.Reason.CANT_USE, true);
            return;
        }
        if (live.level() == 5 || live.experience() < VillagerCatalog.threshold(live.level())) return;
        if (entry.promoteAt == 0) entry.promoteAt = tick + 40;
        if (tick >= entry.promoteAt) {
            entry.promoteAt = 0;
            entry.roll(2, false, live.level() + 1);
        }
    }
}
