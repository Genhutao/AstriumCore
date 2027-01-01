package com.mcchajian.rt.inventory;

import com.mcchajian.rt.NativeBridge;
import java.io.DataInputStream;
import java.io.IOException;
import java.util.Arrays;
import java.util.Locale;
import java.util.Objects;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.bukkit.GameMode;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import static com.mcchajian.rt.inventory.Nbt.*;

/** Block-owned title and access requirements. A double chest checks both halves. */
final class TileAccess {
    private static final int LIMIT = 262144;
    private final CompoundTag[] fields = new CompoundTag[2];
    Component title;

    void read(DataInputStream in) throws IOException {
        int length = in.readInt();
        if (fields[1] != null || length < 4 || length > LIMIT || length > in.available())
            throw new IOException("Invalid container metadata");
        var data = (CompoundTag) fromBoundedBytes(in.readNBytes(length), true, LIMIT, 64, 16384);
        fields[fields[0] == null ? 0 : 1] = data;
        if (title == null && data.get("CustomName") != null)
            title = TileImage.component(data.get("CustomName"));
    }

    boolean permits(Player player) {
        if (player.getGameMode() == GameMode.SPECTATOR) return true;
        var hand = player.getInventory().getItemInMainHand();
        for (var root : fields) {
            if (root == null) continue;
            var lock = root.get("lock");
            if (lock == null) lock = root.get("Lock");
            if (lock != null && !matches(lock, hand)) return false;
        }
        return true;
    }

    private static boolean matches(Tag lock, ItemStack hand) {
        if (lock instanceof StringTag old) {
            if (old.value().isEmpty()) return true;
            return !StorageInventory.empty(hand) && !hand.isModItem() && Objects.equals(
                    LegacyComponentSerializer.legacySection().deserialize(old.value()), hand.getItemMeta().displayName());
        }
        if (!(lock instanceof CompoundTag filter)) return false;
        if (filter.isEmpty()) return true;
        if (StorageInventory.empty(hand)) return false;
        var id = hand.isModItem() ? hand.getModItemId()
                : "minecraft:" + hand.getType().name().toLowerCase(Locale.ROOT);
        for (var entry : filter.entries().entrySet()) {
            var requirement = entry.getValue();
            boolean accepted = switch (entry.getKey()) {
                case "items" -> matchType(id, requirement);
                case "count" -> matchCount(hand.getAmount(), requirement);
                case "components" -> matchComponents(hand, requirement);
                default -> false; // Unknown predicate types cannot grant access.
            };
            if (!accepted) return false;
        }
        return true;
    }

    private static boolean matchCount(int amount, Tag requirement) {
        if (requirement instanceof IntTag count) return count.value() == amount;
        if (!(requirement instanceof CompoundTag range)) return false;
        for (var bound : range.entries().entrySet()) {
            if (!(bound.getValue() instanceof IntTag count)) return false;
            if (bound.getKey().equals("min")) {
                if (amount < count.value()) return false;
            } else if (bound.getKey().equals("max")) {
                if (amount > count.value()) return false;
            } else return false;
        }
        return true;
    }

    private static boolean matchType(String id, Tag requirement) {
        if (requirement instanceof ListTag allowed) {
            for (var option : allowed.values()) if (matchType(id, option)) return true;
            return false;
        }
        if (!(requirement instanceof StringTag name)) return false;
        String value = name.value();
        if (value.startsWith("#")) {
            String tag = value.substring(1);
            return NativeBridge.itemTagContains(id, tag.contains(":") ? tag : "minecraft:" + tag) > 0;
        }
        return id.equals(value.contains(":") ? value : "minecraft:" + value);
    }

    private static boolean matchComponents(ItemStack hand, Tag requirement) {
        if (!(requirement instanceof CompoundTag required)) return false;
        if (required.isEmpty()) return true;
        byte[] payload = ContainerStackCodec.encodeDiskStack(hand);
        if (payload.length == 0 || !(fromNamedBytes(payload).child("components") instanceof CompoundTag actual))
            return false;
        for (var component : required.entries().entrySet()) {
            String key = component.getKey();
            if (!key.contains(":")) key = "minecraft:" + key;
            Tag have = actual.get(key);
            if (have == null) return false;
            if (key.equals("minecraft:custom_name")) {
                if (!TileImage.component(have).equals(TileImage.component(component.getValue()))) return false;
            } else if (!matchesTag(have, component.getValue())) return false;
        }
        return true;
    }

    private static boolean matchesTag(Tag a, Tag b) {
        if (a instanceof CompoundTag left && b instanceof CompoundTag right) {
            if (!left.entries().keySet().equals(right.entries().keySet())) return false;
            for (var key : left.entries().keySet())
                if (!matchesTag(left.get(key), right.get(key))) return false;
            return true;
        }
        return Arrays.equals(toBytes(a), toBytes(b));
    }
}
