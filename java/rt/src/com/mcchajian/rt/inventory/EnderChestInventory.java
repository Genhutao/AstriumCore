package com.mcchajian.rt.inventory;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import org.bukkit.Location;
import org.bukkit.entity.HumanEntity;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.inventory.ItemStack;

/**
 * One personal inventory per player, independent of the block used to view it.
 * Storage is the named EnderItems list in playerdata. No world block entity
 * carries a copy. A document which cannot round-trip stays untouched.
 */
public final class EnderChestInventory extends StorageInventory {
    static final int SIZE = 27;
    private static final int CAP = 2 * 1024 * 1024;
    private static final byte[] EMPTY = new byte[0];
    private final HumanEntity owner;
    private final ItemStack[] exposed = new ItemStack[SIZE];
    private int exposedMask;
    // Reuse accepted disk and network payloads until that slot is actually
    // changed. Saving a different slot must not normalize untouched entries.
    private record Entry(String key, int amount, byte[] patch, Nbt.CompoundTag tag) {}
    private record Load(ItemStack[] items, Entry[] entries) {}
    private Entry[] entries = new Entry[SIZE];
    private long revision = 1;
    private byte[] document = EMPTY;
    private Location location;

    public EnderChestInventory(HumanEntity owner) {
        super(SIZE);
        this.owner = owner;
    }

    @Override public HumanEntity getHolder() { return owner; }
    @Override public InventoryType getType() { return InventoryType.ENDER_CHEST; }
    @Override public synchronized List<HumanEntity> getViewers() {
        return location == null ? List.of() : List.of(owner);
    }
    @Override public synchronized Location getLocation() { return location == null ? null : location.clone(); }
    @Override public synchronized int close() {
        if (location == null) return 0;
        location = null;
        changed();
        return 1;
    }

    @Override void readable() {
        if (document == null) throw new IllegalStateException("Unreadable EnderItems preserved in playerdata");
    }

    @Override void changed() {
        if (++revision <= 0) revision = 1;
    }

    @Override void borrowed(int slot) {
        if ((exposedMask & (1 << slot)) == 0) {
            exposed[slot] = slots[slot].clone();
            exposedMask |= 1 << slot;
        }
    }

    // The Bukkit API returns live ItemStack mirrors. A plugin may mutate a
    // borrowed object without calling setItem. Notice that before any CAS.
    private int mutated() {
        int result = 0;
        for (int bits = exposedMask; bits != 0; bits &= bits - 1) {
            int i = Integer.numberOfTrailingZeros(bits);
            if (!exposed[i].equals(slots[i])) result |= 1 << i;
        }
        return result;
    }

    private void checkExposed() {
        int changes = mutated();
        if (changes != 0) publish(slots, changes);
    }

    @Override void replace(ItemStack[] proposed) {
        readable();
        int changes = mutated();
        for (int i = 0; i < SIZE; ++i) if (slots[i] != proposed[i]) changes |= 1 << i;
        if (changes != 0) publish(proposed, changes);
    }

    private void publish(ItemStack[] proposed, int changes) {
        Entry[] next = entries.clone();
        for (int bits = changes; bits != 0; bits &= bits - 1) {
            int i = Integer.numberOfTrailingZeros(bits);
            next[i] = entry(i, proposed[i]);
        }
        byte[] encoded = encode(next);
        // Only a validated, fully encoded batch is visible, including changes
        // to slots outside the packet made through a borrowed Bukkit mirror.
        for (int bits = changes; bits != 0; bits &= bits - 1) {
            int i = Integer.numberOfTrailingZeros(bits);
            if (slots[i] == proposed[i] && next[i] != null) {
                exposed[i] = slots[i].clone();
            } else {
                slots[i] = next[i] == null ? null : proposed[i];
                exposed[i] = null;
                exposedMask &= ~(1 << i);
            }
        }
        entries = next;
        document = encoded;
        changed();
    }

    public synchronized byte[] save() {
        checkExposed();
        return document == null ? null : document.clone();
    }

    /** A command never borrows an active Bukkit mirror, including during a slot predicate. */
    public synchronized ItemStack commandCopy(int slot) {
        readable();
        if (slot < 0 || slot >= SIZE) throw new IllegalArgumentException("Invalid ender chest slot");
        return empty(slots[slot]) ? null : slots[slot].clone();
    }

    /** An independent, bounded view of the exact EnderItems document used by playerdata. */
    public synchronized Nbt.ListTag commandEntries() {
        readable();
        checkExposed();
        if (document.length == 0) return new Nbt.ListTag(Nbt.TAG_COMPOUND, List.of());
        return (Nbt.ListTag) reader().read(document, true);
    }

    /** Publish a complete /loot replace range at one revision. Keep unaffected mirrors and entries. */
    public synchronized void replaceCommandSlots(int first, int count, List<ItemStack> items) {
        readable();
        if (first < 0 || first >= SIZE || count < 0 || count > SIZE - first) {
            throw new IllegalArgumentException("Invalid ender chest slot range");
        }
        if (count == 0) return;
        var next = slots.clone();
        for (int i = 0; i < count; ++i) {
            var item = i < items.size() ? items.get(i) : null;
            next[first + i] = empty(item) ? null : item.clone();
        }
        replace(next);
    }

    private static Nbt.BoundedReader reader() {
        return new Nbt.BoundedReader(CAP, 128, 131072, 262144);
    }

    private static String key(ItemStack item) {
        return item.isModItem() ? item.getModItemId() : "minecraft:" + item.getType().name().toLowerCase(Locale.ROOT);
    }

    private static Entry entry(int slot, ItemStack item) {
        if (empty(item)) return null;
        if (item.isModItem() && (item.hasItemMeta() || item.getAmount() > 64)) {
            throw new IllegalArgumentException("Unsupported mod item count or metadata");
        }
        byte[] patch = ContainerStackCodec.encodeDiskStack(item);
        String name = key(item);
        var tag = new Nbt.CompoundTag().putByte("Slot", (byte) slot)
                .putString("id", name).putInt("count", item.getAmount());
        if (patch.length != 0) tag.put("components", reader().read(patch, true).child("components"));
        return new Entry(name, item.getAmount(), patch, tag);
    }

    private static byte[] encode(Entry[] entries) {
        var tags = new ArrayList<Nbt.Tag>(SIZE);
        int available = CAP;
        for (Entry entry : entries) {
            if (entry == null) continue;
            if ((available -= entry.patch.length) < 0) throw new IllegalArgumentException("EnderItems too large");
            tags.add(entry.tag);
        }
        byte[] result = Nbt.toNamedBytes(new Nbt.ListTag(Nbt.TAG_COMPOUND, tags), "EnderItems");
        if (result.length > CAP) throw new IllegalArgumentException("EnderItems too large");
        // Enforce the same depth/tag budget on write as on reload.
        reader().read(result, true);
        return result;
    }

    private static Load decode(byte[] raw) {
        var result = new Load(new ItemStack[SIZE], new Entry[SIZE]);
        if (raw.length == 0) return result;
        if (!(reader().read(raw, true) instanceof Nbt.ListTag list)
                || list.values().size() > SIZE || (list.elementId() != Nbt.TAG_COMPOUND &&
                    !(list.elementId() == Nbt.TAG_END && list.values().isEmpty()))) {
            throw new IllegalArgumentException("Expected EnderItems list");
        }
        for (Nbt.Tag entry : list.values()) {
            var tag = (Nbt.CompoundTag) entry;
            if (!(tag.get("Slot") instanceof Nbt.ByteTag slot)
                    || !(tag.get("id") instanceof Nbt.StringTag name)
                    || slot.value() < 0 || slot.value() >= SIZE || result.items[slot.value()] != null) {
                throw new IllegalArgumentException("Invalid or duplicate EnderItems slot");
            }
            var count = tag.get("count");
            if (count != null && !(count instanceof Nbt.IntTag)) throw new IllegalArgumentException("Invalid item count");
            int amount = count == null ? 1 : ((Nbt.IntTag) count).value();
            var components = tag.get("components");
            if ((components != null && !(components instanceof Nbt.CompoundTag)) ||
                tag.entries().size() != 2 + (count == null ? 0 : 1) + (components == null ? 0 : 1)) {
                throw new IllegalArgumentException("Unrecognized ender item data");
            }
            byte[] payload = components == null ? EMPTY :
                    Nbt.toNamedBytes(new Nbt.CompoundTag().put("components", components), "");
            var item = ContainerStackCodec.decodeDiskStack(name.value(), amount, payload);
            result.items[slot.value()] = item;
            result.entries[slot.value()] = new Entry(key(item), amount, payload, tag);
        }
        return result;
    }

    /** Validate first. A rejected manual reload cannot modify the live slots. */
    public synchronized boolean restore(byte[] raw, boolean initial) {
        Load after;
        try {
            if (raw == null) throw new IllegalArgumentException("Unavailable EnderItems");
            after = decode(raw);
        } catch (RuntimeException ex) {
            if (initial) {
                document = null;
                System.err.println("[ender-chest] Preserving unreadable EnderItems: " + ex.getMessage());
            }
            return false;
        }
        install(after, raw.clone());
        return true;
    }

    private void install(Load after, byte[] bytes) {
        System.arraycopy(after.items, 0, slots, 0, SIZE);
        entries = after.entries;
        Arrays.fill(exposed, null);
        exposedMask = 0;
        document = bytes;
        changed();
    }

    public synchronized void installLoaded(EnderChestInventory staged) {
        install(new Load(staged.slots, staged.entries.clone()), staged.document);
    }

    synchronized byte[] open(int x, int y, int z) {
        if (document == null) return null;
        location = new Location(owner.getWorld(), x, y, z);
        changed();
        try {
            return snapshot(0);
        } catch (RuntimeException ex) {
            location = null;
            throw ex;
        }
    }

    // Wire between InventoryBridge and the native menu. The prefix is an
    // i64 revision and i32 stack limit. The remaining records are sparse,
    // ordered and use the same component document as ordinary chests.
    synchronized byte[] snapshot(long previous) {
        if (document == null || location == null) return null;
        checkExposed();
        if (revision == previous) return EMPTY;
        var bytes = new ByteArrayOutputStream();
        try (var out = new DataOutputStream(bytes)) {
            out.writeLong(revision);
            out.writeInt(getMaxStackSize());
            for (int i = 0; i < SIZE; ++i) {
                Entry record = entries[i];
                if (record == null) continue;
                out.writeByte(i);
                out.writeByte(record.amount);
                out.writeUTF(record.key);
                out.writeInt(record.patch.length);
                out.write(record.patch);
            }
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
        return bytes.toByteArray();
    }

    synchronized boolean commit(long expected, byte[] edits) {
        if (document == null || location == null || edits == null || edits.length > CAP + 4096) return false;
        checkExposed();
        if (revision != expected) return false;
        if (edits.length == 0) return true;
        var next = slots.clone();
        int seen = 0;
        try (var in = new DataInputStream(new ByteArrayInputStream(edits))) {
            while (in.available() != 0) {
                int slot = in.readUnsignedByte();
                if (slot >= SIZE || (seen & (1 << slot)) != 0) return false;
                seen |= 1 << slot;
                int count = in.readUnsignedByte();
                if (count == 0) {
                    next[slot] = null;
                } else {
                    String id = in.readUTF();
                    int length = in.readInt();
                    if (length < 0 || length > in.available()) return false;
                    next[slot] = ContainerStackCodec.decodeDiskStack(id, count, in.readNBytes(length));
                }
            }
            replace(next);
            return true;
        } catch (IOException | IllegalArgumentException ex) {
            return false;
        }
    }
}
