package com.mcchajian.rt.inventory;

import com.destroystokyo.paper.entity.villager.Reputation;
import com.mcchajian.rt.bukkit.BukkitBridge;
import com.mcchajian.rt.entity.VillagerState;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.kyori.adventure.text.Component;
import org.bukkit.entity.Villager;
import org.bukkit.event.entity.VillagerAcquireTradeEvent;
import org.bukkit.event.entity.VillagerReplenishTradeEvent;
import org.bukkit.inventory.MerchantRecipe;

/** Main-thread resident state. Networking sees only the synchronized McMerchant projection. */
final class VillagerBook {
    final McMerchant menu;
    final Villager actor;
    VillagerState state;
    private Map<UUID, Reputation> customers = Map.of();
    private boolean rolling, initialized;
    private volatile boolean release;
    long touched;
    long promoteAt;

    VillagerBook(Villager actor, VillagerState state) {
        this.actor = actor;
        this.state = state;
        this.menu = new McMerchant(Component.translatable(state.profession().translationKey()), this);
        load(state);
    }

    boolean employed() {
        return state.profession() != Villager.Profession.NONE && state.profession() != Villager.Profession.NITWIT;
    }

    void load(VillagerState current) {
        byte[] bytes = current.book();
        if (bytes == null) throw new IllegalStateException("Stale villager");
        String job = current.profession().name();
        var data = bytes.length == 0 ? new TradeLedger(job, List.of(), Map.of()) : TradeLedger.decode(bytes);
        synchronized (menu) {
            state = current;
            customers = data.customers();
            // A job can change while a villager is unloaded or a callback is
            // interrupted. Prices belong to one profession, reputation does not.
            initialized = bytes.length > 0 && data.profession().equals(job);
            menu.load(initialized ? data.offers() : List.of());
        }
    }

    void initialize() {
        if (initialized || rolling || !employed()) return;
        roll(2, true, state.level());
    }

    boolean begin(TradeMenu view) {
        var current = VillagerState.read(actor);
        if (current == null || current.revision() != state.revision() ||
                (view.reachable && !reachable(view))) return false;
        release = false;
        return VillagerState.trading(actor, view.entity);
    }

    boolean reachable(TradeMenu view) {
        return actor.isValid() && view.player.getWorld() == actor.getWorld() &&
                actor.getLocation().distanceSquared(view.player.getLocation()) <= 64;
    }

    // Closing can be a socket callback. The entity mutation belongs on the next world tick.
    void end() { release = true; }
    boolean shouldRelease() { return release; }
    void stop() {
        synchronized (menu) {
            if (!menu.isTrading() && release) {
                release = false;
                VillagerState.trading(actor, 0);
            }
        }
    }

    private void write(List<MerchantRecipe> next, Map<UUID, Reputation> records, int level, int restocks) {
        byte[] bytes = new TradeLedger(state.profession().name(), next, records).encode();
        var current = state.commit(level, state.experience(), restocks, bytes);
        if (current == null) throw new IllegalStateException("Villager changed before publication");
        state = current;
        customers = records;
        initialized = true;
    }

    // Called after validation from plugin setters with the McMerchant monitor held.
    void save(List<MerchantRecipe> next) { write(next, customers, state.level(), state.restocks()); }

    int reputation(UUID id) { return TradeLedger.score(customers.get(id)); }
    Reputation customer(UUID id) { return TradeLedger.copy(customers.get(id)); }
    Map<UUID, Reputation> customers() {
        var copy = new LinkedHashMap<UUID, Reputation>();
        customers.forEach((id, value) -> copy.put(id, TradeLedger.copy(value)));
        return copy;
    }
    void customers(Map<UUID, Reputation> records) {
        var next = new LinkedHashMap<UUID, Reputation>();
        records.forEach((id, value) -> {
            if (id == null || value == null) throw new IllegalArgumentException("Missing customer or reputation");
            next.put(id, TradeLedger.copy(value));
        });
        synchronized (menu) {
            write(menu.getRecipes(), next, state.level(), state.restocks());
            menu.changed();
        }
    }

    private boolean publish(VillagerState expected, List<MerchantRecipe> offers, int level, int restocks) {
        TradeWire.offers(offers, level, expected.experience(), true);
        synchronized (menu) {
            if (expected != state) return false;
            var live = VillagerState.read(actor);
            if (live == null || expected.revision() != live.revision()) return false;
            write(offers, customers, level, restocks);
            menu.load(offers);
            return true;
        }
    }

    /** Listeners may modify a recipe, cancel it, or replace the resident's book entirely. */
    boolean roll(int count, boolean reset, int level) {
        if (rolling || !employed() || count < 1) return false;
        rolling = true;
        try {
            var expected = state;
            var next = reset ? new ArrayList<MerchantRecipe>() : new ArrayList<>(menu.getRecipes());
            int start = next.size();
            var manager = BukkitBridge.pluginManager();
            for (var recipe : VillagerCatalog.pool(state.profession(), level, state.uuid())) {
                if (next.size() >= McMerchant.MAX_OFFERS || next.size() - start >= count) break;
                if (next.stream().anyMatch(old -> old.getIngredients().equals(recipe.getIngredients()) &&
                        old.getResult().equals(recipe.getResult()))) continue;
                var event = new VillagerAcquireTradeEvent(actor, recipe);
                if (manager != null) manager.call(event);
                if (state != expected) return false;
                if (!event.isCancelled()) next.add(new MerchantRecipe(event.getRecipe()));
            }
            if (!reset && level == state.level() && next.size() == start) return false;
            return publish(expected, next, level, state.restocks());
        } finally { rolling = false; }
    }

    void replenish(boolean resetUses) {
        if (rolling || menu.getRecipes().isEmpty()) return;
        var expected = state;
        var next = new ArrayList<MerchantRecipe>();
        boolean changed = false;
        rolling = true;
        try {
            var manager = BukkitBridge.pluginManager();
            for (var live : menu.getRecipes()) {
                var recipe = new MerchantRecipe(live);
                int uses = recipe.getUses();
                long demand = (long) recipe.getDemand() + 2L * uses - recipe.getMaxUses();
                recipe.setDemand(Math.clamp(demand, 0, Integer.MAX_VALUE));
                if (resetUses && uses > 0) {
                    var event = new VillagerReplenishTradeEvent(actor, recipe);
                    if (manager != null) manager.call(event);
                    if (state != expected) return;
                    if (event.isCancelled()) {
                        next.add(new MerchantRecipe(live));
                        continue;
                    }
                    recipe = new MerchantRecipe(event.getRecipe());
                    recipe.setUses(0);
                    changed = true;
                }
                next.add(recipe);
            }
            if (resetUses && !changed) return;
            int restocks = resetUses && expected.restocks() < Integer.MAX_VALUE
                    ? expected.restocks() + 1 : expected.restocks();
            publish(expected, next, state.level(), restocks);
        } finally { rolling = false; }
    }

    record Purchase(VillagerBook owner, VillagerState before, int xp,
                    Map<UUID, Reputation> customers, byte[] bytes) {
        // No event dispatch here. The menu lock, inventory monitor and offer
        // revision have already been checked by the caller.
        boolean commit() {
            if (owner.state != before) return false;
            var after = before.commit(before.level(), xp, before.restocks(), bytes);
            if (after == null) return false;
            owner.state = after;
            owner.customers = customers;
            if (after.level() < 5 && xp >= VillagerCatalog.threshold(after.level()) && owner.promoteAt == 0)
                owner.promoteAt = VillagerTrades.now() + 40;
            return true;
        }
    }

    Purchase prepare(TradeMenu view, MerchantRecipe source, int increase, int xp, int completed) {
        if (completed < 1 || view.reachable && !reachable(view)) return null;
        var offers = new ArrayList<>(menu.getRecipes());
        int index = offers.indexOf(source);
        if (index < 0) return null;
        var updated = new MerchantRecipe(source);
        updated.setUses(source.getUses() + increase);
        offers.set(index, updated);
        var next = TradeLedger.traded(customers, view.player.getUniqueId(), completed);
        int afterXP = Math.clamp((long) state.experience() + xp, 0, Integer.MAX_VALUE);
        return new Purchase(this, state, afterXP, next, new TradeLedger(state.profession().name(), offers, next).encode());
    }
}
