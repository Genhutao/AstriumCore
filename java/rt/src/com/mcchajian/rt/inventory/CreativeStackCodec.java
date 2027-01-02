package com.mcchajian.rt.inventory;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.util.Arrays;
import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;

import static com.mcchajian.rt.inventory.ItemComponentCodec.readVarInt;
import static com.mcchajian.rt.inventory.ItemComponentCodec.writeVarInt;

/** Validates the length-delimited top-level components of a creative stack.
 * Nested stacks (including shulker contents and crossbow ammunition) use the
 * ordinary component codec. Nothing here mutates an inventory. */
final class CreativeStackCodec {
    private CreativeStackCodec() {}

    // Leave space for every menu slot and the cursor in one 2 MiB sync.
    static final int MAX_PATCH_BYTES = 32 * 1024;
    private static final int TYPES = 104;

    static ItemStack decode(Material material, int count, byte[] input) {
        if (material == null || material.isAir() || count < 1 || count > 99 || input == null
                || input.length < 3 || input.length > MAX_PATCH_BYTES) {
            throw new IllegalArgumentException("Invalid creative item");
        }
        try {
            final var wire = new Nbt.BoundedInput(input, 32, 16384);
            int added = readVarInt(wire), removed = readVarInt(wire);
            if (added < 0 || added > TYPES || removed < 0 || removed > 1 || added + removed < 1)
                throw new IOException("Invalid component counts");
            final byte[][] fields = new byte[TYPES][];
            final var ordinary = new ByteArrayOutputStream(input.length);
            writeVarInt(ordinary, added);
            writeVarInt(ordinary, removed);
            for (int i = 0; i < added; i++) {
                int id = readVarInt(wire), size = readVarInt(wire);
                if (id < 0 || id >= TYPES || fields[id] != null || size < 0 || size > wire.available())
                    throw new IOException("Invalid creative component");
                fields[id] = canonicalLiteral(id, wire.readNBytes(size));
                writeVarInt(ordinary, id);
                ordinary.writeBytes(fields[id]);
            }
            if (removed != 0) {
                int id = readVarInt(wire);
                if (id != ItemComponentCodec.GLIDER || fields[id] != null)
                    throw new IOException("Unsupported creative removal");
                writeVarInt(ordinary, id);
            }
            if (wire.available() != 0) throw new IOException("Trailing creative components");

            final var meta = ItemComponentCodec.readPatch(
                    new Nbt.BoundedInput(ordinary.toByteArray(), 32, 16384), ItemComponentCodec.Scope.ROOT, fields);
            if (meta.containerContents != null || meta.boxValues != null || meta.boxLock != null) {
                if (!ContainerContents.isShulker(material) || count != 1 ||
                        (meta.containerContents != null
                         && meta.containerContents.contents().size() > ContainerContents.SHULKER_SIZE))
                    throw new IOException("Invalid shulker contents");
                if (meta.boxLock != null) checkLock(meta.boxLock.value());
            }
            if (meta.chargedShots != null && material != Material.CROSSBOW)
                throw new IOException("Invalid charged item");
            if (meta.potionContents != null && material != Material.POTION && material != Material.SPLASH_POTION
                    && material != Material.LINGERING_POTION && material != Material.TIPPED_ARROW)
                throw new IOException("Invalid potion item");
            ItemStack stack = new ItemStack(material, count);
            if (!stack.setItemMeta(meta) || count > stack.getMaxStackSize())
                throw new IOException("Invalid creative stack size");

            // Compare individual fields, not insertion order. A claimed length
            // that bleeds into the next field must fail even when decoding the
            // concatenated ordinary payload happens to succeed.
            byte[] patch = ItemComponentCodec.encodePatch((ItemMetaImpl) stack.getItemMeta());
            if (patch.length > MAX_PATCH_BYTES) throw new IOException("Oversized creative patch");
            checkFields(new Nbt.BoundedInput(patch, 32, 16384), added, removed, fields);
            // Includes disk decode and re-encode, nested-stack checks, maximum
            // stack sizes and exact metadata comparison. Never apply a bare
            // replacement when only a subset of the components is supported.
            ContainerStackCodec.encodeDiskStack(stack);
            return stack;
        } catch (IOException | RuntimeException invalid) {
            throw new IllegalArgumentException("Invalid or lossy creative stack", invalid);
        }
    }

    // Vanilla may compact {"text":"..."} to a StringTag. Normalize these
    // two forms using the runtime's own writer, including non-BMP literals.
    // Do not normalize styles, arbitrary plugin data or malformed UTF-8.
    private static byte[] canonicalLiteral(int id, byte[] value) throws IOException {
        if (id != ItemComponentCodec.CUSTOM_NAME && id != ItemComponentCodec.ITEM_NAME &&
                id != ItemComponentCodec.LOCK) return value;
        var tag = Nbt.fromBoundedBytes(value, false, MAX_PATCH_BYTES, 32, 16384);
        if (!Arrays.equals(value, Nbt.toBytes(tag))) throw new IOException("Invalid component NBT");
        if (id != ItemComponentCodec.LOCK) {
            if (tag instanceof Nbt.CompoundTag compound && compound.entries().size() == 1)
                tag = compound.get("text");
            if (tag instanceof Nbt.StringTag literal)
                return ItemComponentCodec.componentValue(net.kyori.adventure.text.Component.text(literal.value()));
        } else if (tag instanceof Nbt.CompoundTag lock
                && lock.get("components") instanceof Nbt.CompoundTag components
                && components.get("minecraft:custom_name") instanceof Nbt.StringTag literal) {
            components.put("minecraft:custom_name", new Nbt.CompoundTag().put("text", literal));
            return Nbt.toBytes(lock);
        }
        return value;
    }

    private static void checkLock(Nbt.CompoundTag predicate) throws IOException {
        for (var entry : predicate.entries().entrySet()) {
            if ("items".equals(entry.getKey()) && entry.getValue() instanceof Nbt.StringTag item) {
                if (item.value().startsWith("minecraft:")) {
                    var key = Material.matchMaterial(item.value());
                    if (key != null && !key.isAir() && key.getKey().toString().equals(item.value())) continue;
                }
            } else if ("components".equals(entry.getKey()) && entry.getValue() instanceof Nbt.CompoundTag components
                    && components.entries().size() == 1) {
                var value = components.get("minecraft:custom_name");
                if (value instanceof Nbt.CompoundTag literal && literal.entries().size() == 1)
                    value = literal.get("text");
                if (value instanceof Nbt.StringTag name && !name.value().isEmpty()) continue;
            }
            throw new IOException("Unsupported lock predicate");
        }
        if (predicate.isEmpty()) throw new IOException("Empty lock predicate");
    }

    private static void checkFields(DataInputStream in, int added, int removed, byte[][] fields)
            throws IOException {
        if (readVarInt(in) != added || readVarInt(in) != removed)
            throw new IOException("Lost creative component");
        for (int i = 0; i < added; i++) {
            int id = readVarInt(in);
            if (id < 0 || id >= TYPES || fields[id] == null ||
                    !Arrays.equals(fields[id], in.readNBytes(fields[id].length)))
                throw new IOException("Changed creative component");
            fields[id] = null;
        }
        if ((removed != 0 && readVarInt(in) != ItemComponentCodec.GLIDER) || in.available() != 0)
            throw new IOException("Changed creative removals");
    }
}
