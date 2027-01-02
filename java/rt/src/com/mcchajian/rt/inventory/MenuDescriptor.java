package com.mcchajian.rt.inventory;

import java.util.Objects;
import java.util.Set;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.bukkit.FeatureFlag;
import org.bukkit.Location;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.HumanEntity;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.inventory.InventoryView;
import org.bukkit.inventory.MenuType;
import org.bukkit.inventory.view.builder.InventoryViewBuilder;
import org.bukkit.inventory.view.builder.LocationInventoryViewBuilder;

public final class MenuDescriptor<V extends InventoryView, B extends InventoryViewBuilder<V>>
        implements MenuType.Typed<V, B> {
    private final NamespacedKey key;
    private final Class<V> type;

    public MenuDescriptor(String name, Class<V> type) {
        this.key = NamespacedKey.minecraft(name);
        this.type = type;
    }

    @Override public NamespacedKey getKey() { return key; }
    @Override public Class<V> getInventoryViewClass() { return type; }
    @Override public String toString() { return key.toString(); }
    @Override public Set<FeatureFlag> requiredFeatures() { return Set.of(); }

    @Override public MenuType.Typed<InventoryView, InventoryViewBuilder<InventoryView>> typed() {
        return typed(InventoryView.class);
    }

    @Override @SuppressWarnings("unchecked")
    public <T extends InventoryView, U extends InventoryViewBuilder<T>> MenuType.Typed<T, U> typed(Class<T> target) {
        if (target == null || !target.isAssignableFrom(type))
            throw new IllegalArgumentException("Cannot view " + key + " as " + target);
        return (MenuType.Typed<T, U>) (MenuType) this;
    }

    @Override public V create(HumanEntity player, String title) {
        return create(player, LegacyComponentSerializer.legacySection().deserialize(title));
    }

    @Override public V create(HumanEntity player, Component title) {
        return builder().title(Objects.requireNonNull(title, "title")).build(player);
    }

    @SuppressWarnings("unchecked")
    @Override public B builder() {
        if (type == org.bukkit.inventory.view.MerchantView.class) return (B) new TradeMenu.Builder();
        if (type != InventoryView.class) throw new UnsupportedOperationException("No builder for " + key);
        return (B) new Builder(key.getKey());
    }

    private static final class Builder implements LocationInventoryViewBuilder<InventoryView> {
        private final String key;
        private Component title;
        private Location location;
        private boolean reachable = true;

        Builder(String key) { this.key = key; }

        @Override public Builder copy() {
            var copy = new Builder(key);
            copy.title = title;
            copy.reachable = reachable;
            copy.location = location == null ? null : location.clone();
            return copy;
        }

        @Override public Builder checkReachable(boolean value) { reachable = value; return this; }
        @Override public Builder location(Location loc) {
            location = loc == null ? null : loc.clone();
            return this;
        }
        @Override public Builder title(Component value) {
            title = Objects.requireNonNull(value, "title");
            return this;
        }

        @Override public InventoryView build(HumanEntity human) {
            if (!(human instanceof com.mcchajian.rt.bukkit.McPlayer player))
                throw new IllegalArgumentException("Expected a server player");
            if (location != null) {
                if (reachable && (location.getWorld() != player.getWorld() ||
                        player.getLocation().distanceSquared(location) > 64))
                    throw new IllegalArgumentException("Inventory is out of reach");
                throw new UnsupportedOperationException("Location-bound " + key);
            }
            VirtualInventory inventory;
            if (key.startsWith("generic_9x")) {
                int size = 9 * Integer.parseInt(key.substring("generic_9x".length()));
                inventory = VirtualInventory.create(null, size, title);
            } else {
                var kind = switch (key) {
                    case "generic_3x3" -> InventoryType.DISPENSER;
                    case "hopper" -> InventoryType.HOPPER;
                    case "shulker_box" -> InventoryType.SHULKER_BOX;
                    default -> throw new UnsupportedOperationException("Cannot build " + key);
                };
                inventory = VirtualInventory.create(null, kind, title);
            }
            return new PlayerMenu(player, inventory);
        }
    }
}
