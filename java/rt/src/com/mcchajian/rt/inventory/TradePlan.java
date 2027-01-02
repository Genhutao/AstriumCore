package com.mcchajian.rt.inventory;

import com.mcchajian.rt.bukkit.BukkitBridge;
import io.papermc.paper.event.player.PlayerPurchaseEvent;
import io.papermc.paper.event.player.PlayerTradeEvent;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.List;
import org.bukkit.GameMode;
import org.bukkit.entity.AbstractVillager;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.MerchantRecipe;

/**
 * A private proposal. Only the final, callback-free publication runs under
 * the menu and inventory locks. The wire never supplies prices or items.
 */
final class TradePlan {
    private final TradeMenu view;
    private final PlayerInventoryImpl inventory;
    private final MenuImage before;
    private final long inventoryRevision, bookRevision;
    private final int limit;
    private final ItemStack[] inputs = new ItemStack[2];
    private final ItemStack[] original = new ItemStack[InventoryLayout.SIZE];
    private ItemStack[] items;
    private long blocked;
    private ItemStack cursor;
    private int selected, increase, experience, villagerXP, completed;
    private VillagerBook.Purchase purchase;
    private MerchantRecipe source;
    private boolean committed;

    private TradePlan(TradeMenu view, PlayerInventoryImpl inventory, long revision) {
        this.view = view;
        this.inventory = inventory;
        before = view.image;
        inventoryRevision = revision;
        bookRevision = view.book.revision();
        selected = view.selected;
        limit = inventory.getMaxStackSize();
        inputs[0] = MenuImage.copy(before.top[0]);
        inputs[1] = MenuImage.copy(before.top[1]);
        cursor = MenuImage.copy(before.cursor);
        for (int i = 0; i < original.length; ++i) {
            try { original[i] = inventory.copyForCommand(i); }
            catch (IllegalArgumentException opaque) { blocked |= 1L << i; }
        }
        items = original.clone();
    }

    static TradePlan begin(TradeMenu view, long revision) {
        var inventory = InventoryBridge.inventoryOf(view.entity);
        if (inventory == null || !view.active()) return null;
        synchronized (inventory) {
            if (revision <= 0 || !MenuActions.unchanged(view.entity, revision)) return null;
            synchronized (view.book) { return new TradePlan(view, inventory, revision); }
        }
    }

    // Inventory rows in protocol order, excluding equipment and offhand.
    private static int local(int slot) { return slot < 27 ? slot + 9 : slot - 27; }

    private boolean store(ItemStack value) {
        if (value == null) return true;
        int remaining = value.getAmount();
        var next = items.clone();
        for (int pass = 0; pass < 2; ++pass) {
            for (int raw = 35; raw >= 0; --raw) {
                int slot = local(raw);
                if ((blocked & (1L << slot)) != 0) continue;
                var old = items[slot];
                if (pass == 0 ? old == null || !old.isSimilar(value) : old != null) continue;
                int count = old == null ? 0 : old.getAmount();
                int moved = Math.min(remaining, Math.min(limit, value.getMaxStackSize()) - count);
                if (moved <= 0) continue;
                next[slot] = value.asQuantity(count + moved);
                remaining -= moved;
                if (remaining == 0) {
                    items = next;
                    return true;
                }
            }
        }
        return false;
    }

    private static ItemStack debit(ItemStack stack, int count) {
        return stack.getAmount() == count ? null : stack.asQuantity(stack.getAmount() - count);
    }

    private ItemStack fill(ItemStack cost) {
        int count = 0;
        int limit = cost.getMaxStackSize();
        for (int raw = 0; raw < 36 && count < limit; ++raw) {
            int slot = local(raw);
            var item = items[slot];
            if (item == null || !item.isSimilar(cost)) continue;
            int take = Math.min(item.getAmount(), limit - count);
            items[slot] = debit(item, take);
            count += take;
        }
        return count == 0 ? null : cost.asQuantity(count);
    }

    boolean select(int index) {
        synchronized (view.book) {
            if (view.book.revision() != bookRevision || index < 0 || index >= view.book.getRecipeCount())
                return false;
            var costs = view.book.getRecipe(index).getIngredients();
            if (costs.isEmpty() || !store(inputs[0]) || !store(inputs[1])) return false;
            selected = index;
            inputs[0] = fill(costs.get(0));
            inputs[1] = costs.size() == 1 ? null : fill(costs.get(1));
        }
        return apply();
    }

    private boolean receive(int button, int mode, ItemStack result) {
        switch (mode) {
            case 0 -> {
                int count = result.getAmount();
                if (cursor != null) {
                    if (!cursor.isSimilar(result)) return false;
                    count += cursor.getAmount();
                }
                if (count > result.getMaxStackSize()) return false;
                cursor = result.asQuantity(count);
            }
            case 1 -> { return store(result); }
            case 2 -> {
                if ((button < 0 || button > 8) && button != 40 || items[button] != null ||
                        (blocked & (1L << button)) != 0 || result.getAmount() > limit) return false;
                items[button] = result;
            }
            case 4 -> { return cursor == null; }
            default -> { return false; }
        }
        return true;
    }

    private boolean fits(int button, int mode, ItemStack result) {
        var oldItems = items;
        var oldCursor = cursor;
        // Only the hotbar branch mutates the array in place.
        if (mode == 2) items = items.clone();
        try { return receive(button, mode, result); }
        finally {
            items = oldItems;
            cursor = oldCursor;
        }
    }

    boolean purchase(int button, int mode) {
        if (before.top[2] == null || mode == 6) return false;
        if (mode == 3) {
            if (cursor != null || view.player.getGameMode() != GameMode.CREATIVE) return false;
            cursor = before.top[2].asQuantity(before.top[2].getMaxStackSize());
            return apply();
        }
        int primary;
        MerchantRecipe offer;
        synchronized (view.book) {
            var match = view.match(inputs);
            if (match == null || view.book.revision() != bookRevision ||
                    !MenuImage.same(before.top[2], match.recipe().getResult())) return false;
            primary = match.primary();
            source = match.recipe();
            offer = new MerchantRecipe(source);
            // The permanent recipe omits the current player's discount.
            offer.setSpecialPrice(source.getSpecialPrice());
        }
        do {
            if (offer.getUses() >= offer.getMaxUses() || !TradeMenu.matches(offer, inputs, primary)) break;
            if (!fits(button, mode, offer.getResult())) break;
            var copy = new MerchantRecipe(offer);
            PlayerPurchaseEvent event = view.merchant instanceof AbstractVillager mob
                    ? new PlayerTradeEvent(view.player, mob, copy, offer.hasExperienceReward(), true)
                    : new PlayerPurchaseEvent(view.player, view.merchant, copy, offer.hasExperienceReward(), true);
            BukkitBridge.pluginManager().call(event);
            view.flush();
            if (!view.active() || !MenuActions.unchanged(view.entity, inventoryRevision)) return false;
            if (event.isCancelled()) break;
            var accepted = new MerchantRecipe(event.getTrade());
            if (!TradeMenu.matches(accepted, inputs, primary)) break;
            // A listener may replace the stack or the price. Refuse edits
            // that would lose components before consuming either ingredient.
            TradeWire.offers(List.of(accepted), 0, 0, false);
            var result = accepted.getResult();
            if (!receive(button, mode, result)) break;
            var costs = accepted.getIngredients();
            inputs[primary] = debit(inputs[primary], accepted.getAdjustedIngredient1().getAmount());
            if (costs.size() > 1) inputs[1-primary] = debit(inputs[1-primary], costs.get(1).getAmount());
            if (event.willIncreaseTradeUses()) {
                ++increase;
                offer.setUses(offer.getUses() + 1);
            }
            int priceXP = Math.max(0, accepted.getVillagerExperience());
            if (priceXP > Integer.MAX_VALUE - villagerXP) return false;
            villagerXP += priceXP;
            if (event.isRewardingExp()) {
                int xp = view.book.resident == null ? priceXP
                        : java.util.concurrent.ThreadLocalRandom.current().nextInt(3, 7);
                if (xp > Integer.MAX_VALUE - experience) return false;
                experience += xp;
            }
            ++completed;
            if (mode == 4)
                return view.player.dropMenuStack(-1, result, result.getAmount(), this::apply);
        } while (mode == 1 && completed < 99);
        return completed > 0 && apply();
    }

    private boolean apply() {
        view.flush();
        if (!view.active() || !before.matches(view.image)) return false;
        try {
            var bytes = new ByteArrayOutputStream();
            var out = new DataOutputStream(bytes);
            MenuImage.writeStack(out, 0, inputs[0]);
            MenuImage.writeStack(out, 1, inputs[1]);
            MenuImage.writeStack(out, MenuImage.CURSOR, cursor);
            var resident = view.book.resident;
            int reward = experience;
            if (resident != null && completed > 0) {
                purchase = resident.prepare(view, source, increase, villagerXP, completed);
                if (purchase == null) return false;
                int threshold = VillagerCatalog.threshold(resident.state.level());
                if (experience > 0 && resident.state.level() < 5 && resident.state.experience() < threshold &&
                        purchase.xp() >= threshold) reward += 5;
            }
            boolean paid = InventoryBridge.exchange(view.entity, before.bytes, bytes.toByteArray(), this, reward);
            if (paid && resident != null && completed > 0)
                view.player.playSound(resident.actor.getLocation(), "minecraft:entity.villager.trade", 1f, 1f);
            return paid;
        } catch (IOException problem) {
            throw new UncheckedIOException(problem);
        }
    }

    // The native caller compared the full menu image and reserved drop and XP
    // capacity. No plugin code or blocking dispatch is allowed from this point.
    boolean commit() {
        synchronized (inventory) {
            if (committed || InventoryBridge.inventoryOf(view.entity) != inventory ||
                    !MenuActions.unchanged(view.entity, inventoryRevision) || inventory.getMaxStackSize() != limit)
                return false;
            synchronized (view.book) {
                if (view.book.revision() != bookRevision || view.book.getTrader() != view.player) return false;
                var borrowed = inventory.snapshotContainerAliases();
                long changed = 0;
                try {
                    for (int i = 0; i < items.length; ++i) {
                        if (items[i] == original[i]) continue;
                        if (!inventory.isContainerItemReliable(i) ||
                                !MenuImage.same(original[i], inventory.internalItem(i))) return false;
                        changed |= 1L << i;
                    }
                    if (!inventory.unchangedContainerAliases(borrowed, changed)) return false;
                    if (purchase != null && !purchase.commit()) return false;
                    inventory.publishContainerItems(items, changed);
                    view.selected = selected;
                    if (completed > 0) view.book.charge(source, increase);
                    committed = true;
                    return true;
                } finally { inventory.restoreContainerAliases(borrowed, committed ? changed : 0); }
            }
        }
    }
}
