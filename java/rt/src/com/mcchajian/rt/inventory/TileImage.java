package com.mcchajian.rt.inventory;

import com.mcchajian.rt.NativeBridge;
import com.mcchajian.rt.bukkit.McWorld;
import java.io.*;
import net.kyori.adventure.text.Component;
import org.bukkit.Material;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.inventory.ItemStack;
import static com.mcchajian.rt.inventory.Nbt.*;

/** Immutable repository versions. The native side retains unrecognized disk fields. */
final class TileImage {
    // One optional metadata mask on the wire, independent dirty keys in Java.
    static final int SPEED = 128, HISTORY = 256, BREW_LENGTH = 512;
    static final int COOK_FIELDS = SPEED | HISTORY | BREW_LENGTH;
    static final int PDC = 1, NAME = 2, LOCK = 4, TIMERS = 8, COOLDOWN = 16, BREW = 32, FUEL = 64;
    static final String DATA = "PublicBukkitValues";
    static final int MAX_ENTITY = 16 * 1024 * 1024;

    static InventoryType type(Material material) {
        return switch (material) {
            case CHEST, TRAPPED_CHEST -> InventoryType.CHEST;
            case BARREL -> InventoryType.BARREL;
            case HOPPER -> InventoryType.HOPPER;
            case DISPENSER -> InventoryType.DISPENSER;
            case DROPPER -> InventoryType.DROPPER;
            case FURNACE -> InventoryType.FURNACE;
            case BLAST_FURNACE -> InventoryType.BLAST_FURNACE;
            case SMOKER -> InventoryType.SMOKER;
            case BREWING_STAND -> InventoryType.BREWING;
            case SHULKER_BOX, WHITE_SHULKER_BOX, ORANGE_SHULKER_BOX, MAGENTA_SHULKER_BOX,
                    LIGHT_BLUE_SHULKER_BOX, YELLOW_SHULKER_BOX, LIME_SHULKER_BOX, PINK_SHULKER_BOX,
                    GRAY_SHULKER_BOX, LIGHT_GRAY_SHULKER_BOX, CYAN_SHULKER_BOX, PURPLE_SHULKER_BOX,
                    BLUE_SHULKER_BOX, BROWN_SHULKER_BOX, GREEN_SHULKER_BOX, RED_SHULKER_BOX,
                    BLACK_SHULKER_BOX -> InventoryType.SHULKER_BOX;
            default -> null;
        };
    }

    record Part(int x, int y, int z, int state, long revision, long identity, long slots, int size,
                CompoundTag nbt) {
        private static Part read(DataInputStream in) throws IOException {
            int x = in.readInt(), y = in.readInt(), z = in.readInt(), state = in.readInt();
            long revision = in.readLong(), identity = in.readLong(), slots = in.readLong();
            int count = in.readUnsignedByte(), length = in.readInt();
            if (count < 1 || count > 27 || length < 0 || length > MAX_ENTITY || length > in.available())
                throw new IOException("Invalid tile image");
            var root = length == 0 ? new CompoundTag()
                    : (CompoundTag) fromBoundedBytes(in.readNBytes(length), true, MAX_ENTITY, 128, 262144);
            return new Part(x, y, z, state, revision, identity, slots, count, root);
        }

        private void unpack(ItemStack[] all, int base) {
            if (!(nbt.get("Items") instanceof ListTag items)) return;
            for (Tag tag : items.values()) {
                var body = (CompoundTag) tag;
                int slot = number(body, "Slot", -1);
                var name = ((StringTag) body.get("id")).value();
                int amount = number(body, "count", 1);
                if (slot < 0 || slot >= size || all[base + slot] != null)
                    throw new IllegalStateException("Invalid tile inventory slot");
                var fields = new CompoundTag();
                fields.entries().putAll(body.entries());
                fields.entries().keySet().removeAll(java.util.List.of("Slot", "id", "count"));
                all[base + slot] = ContainerStackCodec.decodeDiskStack(name, amount,
                        fields.isEmpty() ? new byte[0] : toNamedBytes(fields, ""));
            }
        }
    }

    static int number(CompoundTag root, String name, int fallback) {
        return switch (root.get(name)) {
            case ByteTag b -> b.value();
            case ShortTag s -> s.value();
            case IntTag i -> i.value();
            case null, default -> fallback;
        };
    }

    final McWorld world;
    final boolean joined;
    final Part first, second;
    private ItemStack[] items;

    private TileImage(McWorld world, boolean joined, Part first, Part second) {
        this.world = world;
        this.joined = joined;
        this.first = first;
        this.second = second;
    }

    static TileImage detached(Part part) {
        return new TileImage(null, false, part, null);
    }

    static TileImage read(McWorld world, int x, int y, int z, boolean joined) {
        return access(world, x, y, z, joined, null, null);
    }

    private static TileImage access(McWorld world, int x, int y, int z, boolean joined, TileImage expected,
                                    byte[] edits) {
        byte[] bytes = NativeBridge.worldTileInventory(world.dimensionId(), x, y, z, joined,
                expected == null ? 0 : expected.first.revision,
                expected == null || expected.second == null ? 0 : expected.second.revision, edits);
        if (bytes == null) return null;
        if (bytes.length == 0) return expected;
        try {
            var in = new DataInputStream(new ByteArrayInputStream(bytes));
            int parts = in.readUnsignedByte();
            if (parts != 1 && !(parts == 2 && joined)) throw new IOException("Invalid tile count");
            var first = Part.read(in);
            var second = parts > 1 ? Part.read(in) : null;
            if (in.available() != 0) throw new IOException("Trailing tile data");
            return new TileImage(world, joined, first, second);
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    int size() { return first.size + (second == null ? 0 : second.size); }

    TileImage side(boolean right) {
        return new TileImage(world, false, right ? second : first, null);
    }

    TileImage fresh() {
        TileImage now = access(world, first.x, first.y, first.z, joined, this, null);
        if (now == null || now.first.identity != first.identity ||
                (now.second == null) != (second == null) ||
                second != null && second.identity != now.second.identity)
            throw new IllegalStateException("The block inventory has been replaced");
        return now;
    }

    private synchronized ItemStack[] contents() {
        if (items == null) {
            ItemStack[] snapshot = new ItemStack[size()];
            first.unpack(snapshot, 0);
            if (second != null) second.unpack(snapshot, first.size);
            items = snapshot;
        }
        return items;
    }

    boolean at(int x, int y, int z) {
        return first.x == x && first.y == y && first.z == z ||
                second != null && second.x == x && second.y == y && second.z == z;
    }

    boolean differs(ItemStack[] candidate) {
        var before = contents();
        for (int i = 0; i < candidate.length; i++)
            if (!MenuImage.same(candidate[i], before[i])) return true;
        return false;
    }

    ItemStack[] copy() {
        var result = contents().clone();
        for (int i = 0; i < result.length; ++i) result[i] = MenuImage.copy(result[i]);
        return result;
    }

    /** A null result indicates a rejected transaction. Empty edits only check freshness. */
    TileImage apply(ItemStack[] changed, int flags, CompoundTag data, int[] numbers) {
        if (!org.bukkit.Bukkit.isPrimaryThread()) throw new IllegalStateException("Off-thread tile update");
        try {
            var bytes = new ByteArrayOutputStream();
            var out = new DataOutputStream(bytes);
            out.writeLong(first.identity);
            out.writeLong(first.slots);
            if (second != null) {
                out.writeLong(second.identity);
                out.writeLong(second.slots);
            }
            out.writeByte((flags & 127) | ((flags & COOK_FIELDS) == 0 ? 0 : 128));
            if ((flags & (PDC | NAME | LOCK | COOK_FIELDS)) != 0) {
                byte[] patch = toNamedBytes(data, "");
                out.writeInt(patch.length);
                out.write(patch);
            }
            if (numbers != null) {
                if ((flags & TIMERS) != 0) for (int i = 0; i < 4; ++i) out.writeInt(numbers[i]);
                if ((flags & COOLDOWN) != 0) out.writeInt(numbers[4]);
                if ((flags & BREW) != 0) out.writeInt(numbers[5]);
                if ((flags & FUEL) != 0) out.writeInt(numbers[6]);
            }
            if (changed != null) {
                var before = contents();
                if (before.length != changed.length) throw new IllegalArgumentException("Mismatched tile size");
                for (int i = 0; i < before.length; ++i)
                    if (!MenuImage.same(before[i], changed[i])) MenuImage.writeStack(out, i, changed[i]);
            }
            return access(world, first.x, first.y, first.z, joined, this, bytes.toByteArray());
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    static Component component(Tag tag) {
        return tag == null ? null : ItemComponentCodec.componentFromTag(tag);
    }
    static Tag text(Component name) {
        return fromBytes(ItemComponentCodec.componentValue(name));
    }
}
