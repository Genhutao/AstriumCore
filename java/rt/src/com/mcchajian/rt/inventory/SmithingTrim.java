package com.mcchajian.rt.inventory;

import java.util.Arrays;
import java.util.Locale;
import java.util.Map;

import com.mcchajian.rt.inventory.Nbt.CompoundTag;
import com.mcchajian.rt.inventory.Nbt.StringTag;
import com.mcchajian.rt.inventory.Nbt.Tag;

/**
 * Writes the real 1.21.11 {@code minecraft:trim} component onto an armour stack's disk NBT.
 *
 * <p>Vanilla stores the component as {@code {material:"<ns>:<material>", pattern:"<ns>:<pattern>"}}
 * inside the item's {@code components} compound (see {@code ArmorTrim.CODEC}: two registry-key
 * fields named {@code material} and {@code pattern}). Smithing does not change the item id, so this
 * is a component patch over the existing stack, not an item transformation.
 *
 * <p>The material/pattern indices are the wire-table order used by the native smithing planner
 * ({@code native/src/net/tags_data.cpp}: 18 {@code trim_pattern} entries, 11 {@code trim_material}
 * entries, both in the order the shipped registry iterates).
 *
 * <p>Contract (fixed, see task-224):
 * <ul>
 *   <li>returns {@code null} when the request cannot be honoured (bad index, non-armour base,
 *       malformed payload) — the caller must reject the transaction, never substitute;</li>
 *   <li>returns an empty array when the base already carries exactly this material+pattern
 *       (vanilla: applying the same trim consumes nothing);</li>
 *   <li>otherwise returns the full replacement disk payload with all other components preserved.</li>
 * </ul>
 */
public final class SmithingTrim {

    private SmithingTrim() {
    }

    // The trim pattern/material wire tables live in ArmorTrimValue so the component codec and
    // the smithing writer can never disagree about the registry order.

    /** Armour item ids that accept a trim (vanilla trimmable tag: the armour pieces). */
    private static final String[] TRIMMABLE = {
        "minecraft:leather_helmet", "minecraft:leather_chestplate",
        "minecraft:leather_leggings", "minecraft:leather_boots",
        "minecraft:chainmail_helmet", "minecraft:chainmail_chestplate",
        "minecraft:chainmail_leggings", "minecraft:chainmail_boots",
        "minecraft:iron_helmet", "minecraft:iron_chestplate",
        "minecraft:iron_leggings", "minecraft:iron_boots",
        "minecraft:golden_helmet", "minecraft:golden_chestplate",
        "minecraft:golden_leggings", "minecraft:golden_boots",
        "minecraft:diamond_helmet", "minecraft:diamond_chestplate",
        "minecraft:diamond_leggings", "minecraft:diamond_boots",
        "minecraft:netherite_helmet", "minecraft:netherite_chestplate",
        "minecraft:netherite_leggings", "minecraft:netherite_boots",
        "minecraft:turtle_helmet",
    };

    /** Number of {@code trim_material} entries (native wire table size). */
    public static int materialCount() {
        return ArmorTrimValue.MATERIALS.length;
    }

    /** Number of {@code trim_pattern} entries (native wire table size). */
    public static int patternCount() {
        return ArmorTrimValue.PATTERNS.length;
    }

    /**
     * Applies a trim to an armour stack's disk components.
     *
     * @param baseId   the base item id ({@code minecraft:iron_chestplate})
     * @param payload  the stack's current disk component payload (may be null or empty)
     * @param material zero-based index into the {@code trim_material} wire table
     * @param pattern  zero-based index into the {@code trim_pattern} wire table
     * @return replacement disk payload, an empty array when already applied, or {@code null} on refusal
     */
    public static byte[] smithingTrimPayload(final String baseId, final byte[] payload,
                                            final int material, final int pattern) {
        if (baseId == null || material < 0 || material >= ArmorTrimValue.MATERIALS.length
                || pattern < 0 || pattern >= ArmorTrimValue.PATTERNS.length) {
            return null;
        }
        final String id = baseId.trim().toLowerCase(Locale.ROOT);
        if (Arrays.stream(TRIMMABLE).noneMatch(id::equals)) {
            return null;
        }
        final ArmorTrimValue wanted = new ArmorTrimValue(material, pattern);

        final CompoundTag root;
        try {
            root = readRoot(payload);
        } catch (final RuntimeException e) {
            return null;
        }
        if (root == null) {
            return null;
        }
        final CompoundTag components;
        final Tag existing = root.get("components");
        if (existing == null) {
            components = new CompoundTag();
        } else if (existing instanceof CompoundTag compound) {
            components = compound;
        } else {
            return null;
        }
        final Tag existingTrim = components.get("minecraft:trim");
        if (existingTrim instanceof CompoundTag current
                && wanted.equals(ArmorTrimValue.fromDisk(current))) {
            return new byte[0];
        }
        components.put("minecraft:trim", wanted.disk());
        return writeRoot(components);
    }

    /**
     * Reads the {@code {components:{...}}} disk root.
     *
     * <p>The stack payload is a NAMED root compound: {@code u8 TAG_COMPOUND + UTF "" + payload},
     * exactly what {@code ContainerStackCodec.diskPayload} writes. {@link Nbt#fromBytes} decodes
     * the unnamed variant used for nested component values, so it must not be used here: feeding
     * it a real payload makes it read the empty root name as the first compound entry.
     */
    private static CompoundTag readRoot(final byte[] payload) {
        if (payload == null || payload.length == 0) {
            return new CompoundTag();
        }
        final Tag root = Nbt.fromNamedBytes(payload);
        if (!(root instanceof CompoundTag compound)) {
            throw new IllegalArgumentException("disk payload root is not a compound");
        }
        return compound;
    }

    private static byte[] writeRoot(final CompoundTag components) {
        try {
            final java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream(64);
            final java.io.DataOutputStream out = new java.io.DataOutputStream(bytes);
            out.writeByte(Nbt.TAG_COMPOUND);
            out.writeUTF("");
            new CompoundTag().put("components", components).writePayload(out);
            out.flush();
            return bytes.toByteArray();
        } catch (final java.io.IOException e) {
            throw new IllegalArgumentException("Cannot write stack disk NBT", e);
        }
    }

    /** Component entry count of a disk payload, for callers that preserve the rest verbatim. */
    static Map<String, Tag> componentsOf(final byte[] payload) {
        final CompoundTag root = readRoot(payload);
        final Tag components = root.get("components");
        return components instanceof CompoundTag compound ? compound.entries() : Map.of();
    }
}
