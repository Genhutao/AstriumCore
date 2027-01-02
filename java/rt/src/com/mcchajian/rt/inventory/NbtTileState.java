package com.mcchajian.rt.inventory;

import com.mcchajian.rt.bukkit.McBlockState;
import com.mcchajian.rt.bukkit.McWorld;
import java.util.Arrays;
import java.util.Objects;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.block.BlockState;
import org.bukkit.block.TileState;
import org.bukkit.persistence.PersistentDataContainer;
import static com.mcchajian.rt.inventory.Nbt.*;

/**
 * A loaded tile owns a complete document. Writes compare the original bytes
 * under the store lock, including fields which this API does not interpret.
 */
abstract class NbtTileState extends McBlockState implements TileState {
    interface Reader { byte[] read(int dim, int x, int y, int z); }
    interface Writer { boolean write(int dim, int x, int y, int z, byte[] old, byte[] next); }
    interface Instance { long read(int dim, int x, int y, int z); }
    interface GuardedWriter {
        boolean write(int dim, int x, int y, int z, long instance, byte[] old, byte[] next);
    }
    interface Factory {
        NbtTileState create(World world, int x, int y, int z, int state, boolean snapshot, byte[] raw, CompoundTag doc);
    }

    record Codec(String type, Reader reader, Instance instance, GuardedWriter writer,
                 java.util.function.Predicate<CompoundTag> valid, Factory factory) {
        Codec(String type, Reader reader, Writer writer,
              java.util.function.Predicate<CompoundTag> valid, Factory factory) {
            this(type, reader, null, (dim,x,y,z,ignored,old,next) -> writer.write(dim,x,y,z,old,next), valid, factory);
        }
        NbtTileState capture(McWorld world, int x, int y, int z, int state, boolean snapshot) {
            try {
                long owner = instance == null ? 0 : instance.read(world.dimensionId(), x, y, z);
                if (instance != null && owner == 0) return null;
                byte[] raw = reader.read(world.dimensionId(), x, y, z);
                var doc = document(raw, x, y, z);
                if (doc == null) return null;
                var tile = factory.create(world, x, y, z, state, snapshot, raw, doc);
                return tile.instance == owner ? tile : null;
            } catch (UnsatisfiedLinkError oldHost) {
                return null;
            }
        }

        CompoundTag document(byte[] bytes, int x, int y, int z) {
            if (bytes == null || bytes.length < 4 || bytes[1] != 0 || bytes[2] != 0) return null;
            try {
                if (!(fromBoundedBytes(bytes, true, 2 << 20, 64, 131072) instanceof CompoundTag doc) ||
                        !(doc.get("id") instanceof StringTag id) ||
                        !(("minecraft:" + type).equals(id.value()) || type.equals(id.value())) ||
                        !(doc.get("x") instanceof IntTag tx) || tx.value() != x ||
                        !(doc.get("y") instanceof IntTag ty) || ty.value() != y ||
                        !(doc.get("z") instanceof IntTag tz) || tz.value() != z ||
                        doc.get(DATA) != null && !(doc.get(DATA) instanceof CompoundTag)) return null;
                return valid.test(doc) ? doc : null;
            } catch (IllegalArgumentException malformed) {
                return null;
            }
        }
    }

    private static final String DATA = TileImage.DATA;
    private final Codec codec;
    private final boolean snapshot;
    private final int original;
    final long instance;
    private byte[] expected;
    private CompoundTag root;
    private McPersistentDataContainer data;
    private long generation;

    NbtTileState(Codec codec, World world, int x, int y, int z, int state, boolean snapshot,
                 byte[] raw, CompoundTag doc) {
        super(world, x, y, z, state);
        this.codec = codec;
        this.original = state;
        instance = codec.instance == null || !(world instanceof McWorld mc) ? 0 :
                codec.instance.read(mc.dimensionId(), x, y, z);
        this.snapshot = snapshot;
        attach(raw, doc);
    }

    private void attach(byte[] raw, CompoundTag doc) {
        expected = raw;
        root = doc;
        long token = ++generation;
        var values = doc.get(DATA) instanceof CompoundTag stored ? copyCompound(stored) : new CompoundTag();
        data = new McPersistentDataContainer(values, next -> {
            if (token != generation) throw new IllegalStateException("Detached tile data");
            McPersistentDataContainer.encodeStored(next, DATA);
            change(DATA, next.isEmpty() ? null : next);
        });
    }

    final CompoundTag current() {
        if (!snapshot) {
            int dim = ((McWorld) getWorld()).dimensionId();
            if (codec.instance != null && codec.instance.read(dim, getX(), getY(), getZ()) != instance)
                throw new IllegalStateException("Tile has been replaced");
            byte[] raw = codec.reader.read(dim, getX(), getY(), getZ());
            if (!Arrays.equals(raw, expected)) {
                var doc = codec.document(raw, getX(), getY(), getZ());
                if (doc == null) throw new IllegalStateException("Tile no longer present");
                attach(raw, doc);
            }
        }
        return root;
    }

    final void change(String key, Tag value) {
        change(key, value, null);
    }

    final void change(String key, Tag value, String obsoleteKey) {
        // Existing components are privately owned. Only replace the edited field.
        var next = new CompoundTag();
        next.entries().putAll(root.entries());
        if (obsoleteKey != null) next.entries().remove(obsoleteKey);
        if (value == null) next.entries().remove(key);
        else next.put(key, value);
        if (!snapshot && !commit(next)) throw new IllegalStateException("Stale tile state");
        root = next;
    }

    final byte[] expectedDocument() { return expected.clone(); }

    final boolean matchesDocument(int dim) {
        return expected != null && Arrays.equals(expected, codec.reader.read(dim, getX(), getY(), getZ()));
    }

    private boolean commit(CompoundTag next) {
        if (!Bukkit.isPrimaryThread()) throw new IllegalStateException("Off-thread tile update");
        if (getStateId() != original || !(getWorld() instanceof McWorld world) || expected == null) return false;
        byte[] proposal = McPersistentDataContainer.encodeStored(next, "");
        if (!codec.writer.write(world.dimensionId(), getX(), getY(), getZ(), instance, expected, proposal))
            return false;
        expected = proposal;
        return true;
    }

    @Override public boolean isSnapshot() { return snapshot; }
    @Override public PersistentDataContainer getPersistentDataContainer() { current(); return data; }

    @Override public boolean update(boolean force, boolean physics) {
        if (!isPlaced()) return true;
        if (getStateId() != original) return super.update(force, physics);
        // Even a forced state update may not overwrite another plugin's newer NBT.
        return commit(root);
    }

    @Override public BlockState copy() { return copy(new Location(null, getX(), getY(), getZ())); }

    @Override public BlockState copy(Location dest) {
        Objects.requireNonNull(dest, "location");
        int x = dest.getBlockX(), y = dest.getBlockY(), z = dest.getBlockZ();
        byte[] raw = null;
        if (dest.getWorld() != null) {
            if (!(dest.getWorld() instanceof McWorld target))
                throw new IllegalArgumentException("Expected a tile world");
            raw = codec.reader.read(target.dimensionId(), x, y, z);
            if (codec.document(raw, x, y, z) == null) throw new IllegalArgumentException("Expected a destination tile");
        }
        var next = copyCompound(current()).putInt("x", x).putInt("y", y).putInt("z", z);
        return codec.factory.create(dest.getWorld(), x, y, z, getStateId(), true, raw, next);
    }
}
