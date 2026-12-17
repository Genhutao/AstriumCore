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

    /** {@code minecraft:trim_pattern} wire order (18 entries). */
    private static final String[] PATTERNS = {
        "bolt", "coast", "dune", "eye", "flow", "host", "raiser", "rib", "sentry",
        "shaper", "silence", "snout", "spire", "tide", "vex", "ward", "wayfinder", "wild",
    };

    /** {@code minecraft:trim_material} wire order (11 entries). */
    private static final String[] MATERIALS = {
        "amethyst", "copper", "diamond", "emerald", "gold", "iron", "lapis",
        "netherite", "quartz", "redstone", "resin",
    };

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
        return MATERIALS.length;
    }

    /** Number of {@code trim_pattern} entries (native wire table size). */
    public static int patternCount() {
        return PATTERNS.length;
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
        if (baseId == null || material < 0 || material >= MATERIALS.length
                || pattern < 0 || pattern >= PATTERNS.length) {
            return null;
        }
        final String id = baseId.trim().toLowerCase(Locale.ROOT);
        if (Arrays.stream(TRIMMABLE).noneMatch(id::equals)) {
            return null;
        }
        final String materialId = "minecraft:" + MATERIALS[material];
        final String patternId = "minecraft:" + PATTERNS[pattern];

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
        if (existingTrim instanceof CompoundTag trim && materialId.equals(stringValue(trim, "material"))
                && patternId.equals(stringValue(trim, "pattern"))) {
            return new byte[0];
        }
        final CompoundTag trim = new CompoundTag();
        trim.putString("material", materialId);
        trim.putString("pattern", patternId);
        components.put("minecraft:trim", trim);
        return writeRoot(components);
    }

    private static String stringValue(final CompoundTag compound, final String name) {
        final Tag tag = compound.get(name);
        return tag instanceof StringTag string ? string.value() : null;
    }

    /** Reads the {@code {components:{...}}} root; a null/empty payload yields an empty component set. */
    private static CompoundTag readRoot(final byte[] payload) {
        if (payload == null || payload.length == 0) {
            return new CompoundTag();
        }
        final Tag root = Nbt.fromBytes(payload);
        if (!(root instanceof CompoundTag compound)) {
            throw new IllegalArgumentException("disk payload root is not a compound");
        }
        return compound;
    }

    private static byte[] writeRoot(final CompoundTag components) {
        return Nbt.toBytes(new CompoundTag().put("components", components));
    }

    /** Component entry count of a disk payload, for callers that preserve the rest verbatim. */
    static Map<String, Tag> componentsOf(final byte[] payload) {
        final CompoundTag root = readRoot(payload);
        final Tag components = root.get("components");
        return components instanceof CompoundTag compound ? compound.entries() : Map.of();
    }
}
