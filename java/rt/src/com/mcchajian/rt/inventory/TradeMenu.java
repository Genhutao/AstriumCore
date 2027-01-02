package com.mcchajian.rt.inventory;

import com.mcchajian.rt.Bootstrap;
import com.mcchajian.rt.bukkit.BukkitBridge;
import com.mcchajian.rt.bukkit.McPlayer;
import com.mcchajian.rt.player.PlayerRegistry;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import net.kyori.adventure.text.Component;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.entity.HumanEntity;
import org.bukkit.event.inventory.TradeSelectEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.Merchant;
import org.bukkit.inventory.MerchantInventory;
import org.bukkit.inventory.MerchantRecipe;
import org.bukkit.inventory.view.MerchantView;
import org.bukkit.inventory.view.builder.MerchantInventoryViewBuilder;

final class TradeMenu extends PlayerMenu implements MerchantView {
    private static final ConcurrentHashMap<Integer, TradeMenu> ACTIVE = new ConcurrentHashMap<>();
    private static final byte[] UNCHANGED = new byte[0];
    private static final byte[] CHANGED = {1};
    final McMerchant book;
    final Merchant merchant;
    final boolean force;
    boolean reachable = true;
    int selected;

    TradeMenu(McPlayer player, Merchant merchant, Component title, boolean force) {
        super(player, title == null ? McMerchant.resolve(merchant).title : title);
        this.merchant = merchant;
        this.book = McMerchant.resolve(merchant);
        this.force = force;
    }

    @Override public Merchant getMerchant() { return merchant; }
    @Override public MerchantInventory getTopInventory() { return (MerchantInventory) top; }

    boolean acquire() {
        if (!book.acquire(this)) return false;
        if (ACTIVE.putIfAbsent(entity, this) == null) return true;
        book.release(this);
        return false;
    }
    static void detach(int id) {
        var gone = ACTIVE.remove(id);
        if (gone != null) gone.book.release(gone);
    }
    boolean active() {
        return ACTIVE.get(entity) == this && !closed && PlayerRegistry.get(entity) == player
                && player.isOnline() && !player.isDead() && player.getGameMode() != GameMode.SPECTATOR
                && (book.resident == null || !reachable || book.resident.reachable(this));
    }
    static boolean observes(int id, int slot) { return slot == 2 && ACTIVE.containsKey(id); }

    record Match(int index, MerchantRecipe recipe, int primary) {}

    // A manually filled pair may be reversed. A valid explicit hint (except
    // zero) restricts the lookup, as in the stock merchant menu.
    Match match(ItemStack[] inputs) {
        var offers = book.getRecipes();
        boolean hinted = selected > 0 && selected < offers.size();
        int start = hinted ? selected : 0, end = hinted ? selected + 1 : offers.size();
        for (int primary = 0; primary < 2; ++primary) {
            if (StorageInventory.empty(inputs[primary])) continue;
            for (int i = start; i < end; ++i) {
                var offer = offers.get(i);
                if (offer.getUses() < offer.getMaxUses() && matches(offer, inputs, primary))
                    return new Match(i, offer, primary);
            }
        }
        return null;
    }

    static boolean matches(MerchantRecipe recipe, ItemStack[] inputs, int primary) {
        var costs = recipe.getIngredients();
        return !costs.isEmpty() && satisfies(inputs[primary], recipe.getAdjustedIngredient1())
                && (costs.size() == 1 ? StorageInventory.empty(inputs[1-primary])
                                     : satisfies(inputs[1-primary], costs.get(1)));
    }

    private static boolean satisfies(ItemStack actual, ItemStack cost) {
        return !StorageInventory.empty(actual) && !StorageInventory.empty(cost)
                && actual.getAmount() >= cost.getAmount() && actual.getType() == cost.getType()
                && ((!cost.isModItem() && !actual.isModItem() && !cost.hasItemMeta()) || actual.isSimilar(cost));
    }

    // Called from the connection thread under native locks. No plugin callbacks.
    static byte[] read(int id, long previous, byte[] inputs) throws IOException {
        var view = ACTIVE.get(id);
        if (view == null) return null;
        synchronized (view.book) {
            long revision = view.book.revision();
            if (previous == revision) return UNCHANGED;
            if (inputs == null) return CHANGED;
            var in = new DataInputStream(new ByteArrayInputStream(inputs));
            var pair = new ItemStack[2];
            while (in.available() > 0) {
                int slot = in.readUnsignedByte();
                if (slot >= 2 || pair[slot] != null) return null;
                pair[slot] = MenuImage.readStack(in, in.readUnsignedByte());
            }
            var match = view.match(pair);
            var bytes = new ByteArrayOutputStream();
            var out = new DataOutputStream(bytes);
            byte[] offers = view.book.offers();
            out.writeLong(revision);
            out.writeInt(offers.length);
            out.write(offers);
            if (match != null) MenuImage.writeStack(out, 2, match.recipe().getResult());
            return bytes.toByteArray();
        }
    }

    static boolean select(int entity, int index) {
        if (!ACTIVE.containsKey(entity)) return false;
        return "OK".equals(Bootstrap.runMenuAction(entity, () -> {
            var view = ACTIVE.get(entity);
            if (view == null || !view.active() || index < 0 || index >= view.book.getRecipeCount() ||
                    view.player.getOpenInventory() != view) return "DENY";
            var image = view.image;
            var inventory = InventoryBridge.inventorySnapshot(entity, InventoryFrame.ALL, 0);
            if (inventory == null || inventory.length < Long.BYTES) return "DENY";
            var event = new TradeSelectEvent(view, index);
            ++view.callbacks;
            try {
                BukkitBridge.pluginManager().call(event);
                view.flush();
                if (event.isCancelled() || !view.active() || !image.matches(MenuImage.read(entity))) return "DENY";
                var plan = TradePlan.begin(view, ByteBuffer.wrap(inventory).getLong());
                return plan != null && plan.select(index) ? "OK" : "DENY";
            } finally { --view.callbacks; }
        }));
    }

    static final class Inputs extends PlayerMenu.Top implements MerchantInventory {
        private final PlayerMenu owner;
        Inputs(PlayerMenu owner) { owner.super(3); this.owner = owner; }
        private TradeMenu view() { return (TradeMenu) owner; }
        @Override public Merchant getMerchant() { return view().merchant; }
        @Override public int getSelectedRecipeIndex() { return view().selected; }
        @Override public MerchantRecipe getSelectedRecipe() {
            readable();
            synchronized (view().book) {
                var match = view().match(slots);
                return match == null ? null : match.recipe();
            }
        }
        @Override public Location getLocation() {
            return getMerchant() instanceof org.bukkit.entity.Entity mob ? mob.getLocation() : null;
        }
    }

    static final class Builder implements MerchantInventoryViewBuilder<MerchantView> {
        private Merchant merchant;
        private Component title;
        private boolean reachable = true;
        @Override public Builder copy() {
            var other = new Builder();
            other.merchant = merchant;
            other.title = title;
            other.reachable = reachable;
            return other;
        }
        @Override public Builder merchant(Merchant value) { merchant = Objects.requireNonNull(value); return this; }
        @Override public Builder title(Component value) { title = value; return this; }
        @Override public Builder checkReachable(boolean value) { reachable = value; return this; }
        @Override public MerchantView build(HumanEntity human) {
            if (!(human instanceof McPlayer player)) throw new IllegalArgumentException("Expected a server player");
            if (merchant == null) merchant = new McMerchant(title);
            var view = new TradeMenu(player, merchant, title, false);
            view.reachable = reachable;
            return view;
        }
    }
}
