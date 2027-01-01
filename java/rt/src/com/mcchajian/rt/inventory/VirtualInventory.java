package com.mcchajian.rt.inventory;

import com.mcchajian.rt.bukkit.McPlayer;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.bukkit.Location;
import org.bukkit.entity.HumanEntity;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;

/** A plugin owns these stacks, independently of all viewers and level lifetimes. */
public final class VirtualInventory extends StorageInventory {
    private static final byte[] UNCHANGED = new byte[0];
    private final InventoryHolder holder;
    private final InventoryType type;
    final Component title;
    private final LinkedHashSet<McPlayer> viewers = new LinkedHashSet<>();
    private final ItemStack[] exposed;
    private long mask;
    private long revision = 1;
    private byte[] encoded;

    private VirtualInventory(InventoryHolder holder, InventoryType type, int size, Component title) {
        super(size);
        this.holder = holder;
        this.type = type;
        this.title = title == null ? type.defaultTitle() : title;
        this.exposed = new ItemStack[size];
    }

    public static VirtualInventory create(InventoryHolder holder, InventoryType type, Component title) {
        if (type == null || !type.isCreatable()) throw new IllegalArgumentException("Non-creatable " + type);
        return new VirtualInventory(holder, type, type.getDefaultSize(), title);
    }

    public static VirtualInventory create(InventoryHolder holder, int size, Component title) {
        if (size < 9 || size > 54 || size % 9 != 0)
            throw new IllegalArgumentException("Size must be a multiple of 9 between 9 and 54");
        return new VirtualInventory(holder, InventoryType.CHEST, size, title);
    }

    public static Component legacy(String title) {
        return LegacyComponentSerializer.legacySection().deserialize(Objects.requireNonNull(title, "title"));
    }

    int menuId() {
        return switch (type) {
            case CHEST -> getSize() / 9 - 1;
            case BARREL, ENDER_CHEST -> 2;
            case DISPENSER, DROPPER -> 6;
            case HOPPER -> 16;
            case SHULKER_BOX -> 20;
            default -> throw new IllegalArgumentException("Cannot open plugin " + type + " as storage");
        };
    }

    @Override public InventoryType getType() { return type; }
    @Override public InventoryHolder getHolder() { return holder; }
    @Override public Location getLocation() { return null; }
    @Override public synchronized List<HumanEntity> getViewers() { return List.copyOf(viewers); }
    synchronized void attach(McPlayer player) { viewers.add(player); }
    synchronized void detach(McPlayer player) { viewers.remove(player); }

    @Override public int close() {
        int closed = 0;
        for (var player : getViewers()) {
            if (player.getOpenInventory().getTopInventory() != this) continue;
            player.closeInventory();
            if (!getViewers().contains(player)) closed++;
        }
        return closed;
    }

    @Override void readable() {}
    @Override void changed() {
        encoded = null;
        if (++revision <= 0) revision = 1;
    }
    @Override void borrowed(int slot) {
        if ((mask & (1L << slot)) == 0) {
            mask |= 1L << slot;
            exposed[slot] = MenuImage.copy(slots[slot]);
        }
    }

    private void checkExposed() {
        for (long bits = mask; bits != 0; bits &= bits - 1) {
            int slot = Long.numberOfTrailingZeros(bits);
            if (!MenuImage.same(slots[slot], exposed[slot])) {
                exposed[slot] = MenuImage.copy(slots[slot]);
                changed();
            }
        }
    }

    @Override void replace(ItemStack[] next) {
        for (int slot = 0; slot < slots.length; slot++) {
            if (next[slot] == slots[slot]) continue;
            mask &= ~(1L << slot);
            exposed[slot] = null;
            slots[slot] = next[slot];
        }
        changed();
    }

    synchronized byte[] snapshot(long previous) {
        checkExposed();
        if (previous == revision) return UNCHANGED;
        if (encoded != null) return encoded;
        var bytes = new ByteArrayOutputStream();
        try (var out = new DataOutputStream(bytes)) {
            out.writeLong(revision);
            out.writeInt(getMaxStackSize());
            out.writeByte(getSize());
            out.writeUTF(type.name());
            for (int i = 0; i < slots.length; ++i) {
                if (!empty(slots[i])) MenuImage.writeStack(out, i, slots[i]);
            }
        } catch (IOException problem) {
            throw new UncheckedIOException(problem);
        }
        return encoded = bytes.toByteArray();
    }

    // The player monitor, then this inventory's monitor, are held through
    // prepare, revision validation and both publications. Never run plugins here.
    synchronized boolean commit(long expected, byte[] edits) {
        checkExposed();
        if (revision != expected || edits == null || edits.length > MenuImage.LIMIT) return false;
        if (edits.length == 0) return true;
        var next = slots.clone();
        long seen = 0;
        try (var in = new DataInputStream(new ByteArrayInputStream(edits))) {
            while (in.available() > 0) {
                int slot = in.readUnsignedByte();
                if (slot >= getSize() || (seen & (1L << slot)) != 0) return false;
                seen |= 1L << slot;
                int count = in.readUnsignedByte();
                next[slot] = count == 0 ? null : MenuImage.readStack(in, count);
            }
        } catch (IOException | IllegalArgumentException problem) {
            return false;
        }
        replace(next);
        return true;
    }
}
