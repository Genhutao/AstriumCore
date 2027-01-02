package com.mcchajian.rt.inventory;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.util.Arrays;
import static com.mcchajian.rt.inventory.ItemComponentCodec.*;
import static com.mcchajian.rt.inventory.Nbt.*;

/**
 * Extra data belonging to the tile, independent from the inventory and the
 * item's own custom_data. All public API views receive detached NBT trees.
 */
final class ShulkerData {
    private static final String TYPE = "minecraft:shulker_box";
    private static final int SHULKER_ENTITY = 24; // protocol 774 block_entity_type
    private static final int MAX_BYTES = 2 * 1024 * 1024;
    private final int component;
    private final byte[] bytes;

    private ShulkerData(int component, CompoundTag value) {
        this.component = component;
        this.bytes = toBytes(value);
        if (bytes.length > MAX_BYTES) throw new IllegalArgumentException("Box metadata too large");
    }

    static ShulkerData values(CompoundTag values) {
        return values == null || values.isEmpty() ? null :
                new ShulkerData(BLOCK_ENTITY_DATA, new CompoundTag().put(TileImage.DATA, values));
    }

    static ShulkerData lock(CompoundTag predicate) {
        return predicate == null || predicate.isEmpty() ? null : new ShulkerData(LOCK, predicate);
    }

    private static ShulkerData checked(int component, Tag tag, boolean named) {
        if (!(tag instanceof CompoundTag body)) throw new IllegalArgumentException("Expected a compound");
        if (component == LOCK) {
            if (body.isEmpty()) throw new IllegalArgumentException("Empty lock predicate");
            return lock(body);
        }
        if (component != BLOCK_ENTITY_DATA) throw new IllegalArgumentException("Unexpected block component");
        if (named && (!(body.get("id") instanceof StringTag name) || !TYPE.equals(name.value())))
            throw new IllegalArgumentException("Wrong block entity type");
        if (body.entries().size() != (named ? 2 : 1) ||
                !(body.get(TileImage.DATA) instanceof CompoundTag pdc) || pdc.isEmpty())
            throw new IllegalArgumentException("Unsupported block entity data");
        return values(pdc);
    }

    static ShulkerData fromDisk(int component, byte[] nbt) {
        return checked(component, fromBoundedBytes(nbt, false, MAX_BYTES, 128, 262144), true);
    }

    static ShulkerData read(int component, DataInputStream input) throws IOException {
        if (component == BLOCK_ENTITY_DATA && readVarInt(input) != SHULKER_ENTITY)
            throw new IOException("Unsupported portable block entity type");
        return checked(component, readTag(input), false);
    }

    void write(ByteArrayOutputStream out) {
        if (component == BLOCK_ENTITY_DATA) writeVarInt(out, SHULKER_ENTITY);
        out.writeBytes(bytes);
    }

    byte[] wire() {
        var out = new ByteArrayOutputStream(bytes.length + 1);
        write(out);
        return out.toByteArray();
    }

    CompoundTag disk() {
        var result = (CompoundTag) fromBytes(bytes);
        if (component == BLOCK_ENTITY_DATA) result.putString("id", TYPE);
        return result;
    }

    CompoundTag value() {
        var root = (CompoundTag) fromBytes(bytes);
        return component == BLOCK_ENTITY_DATA ? (CompoundTag) root.get(TileImage.DATA) : root;
    }

    @Override public int hashCode() { return 31 * component + Arrays.hashCode(bytes); }

    @Override public boolean equals(Object other) {
        return other instanceof ShulkerData that && component == that.component && Arrays.equals(bytes, that.bytes);
    }
}
