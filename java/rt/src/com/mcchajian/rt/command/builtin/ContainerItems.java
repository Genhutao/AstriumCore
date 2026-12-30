package com.mcchajian.rt.command.builtin;

import java.util.Arrays;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;

import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;

import com.mcchajian.rt.NativeBridge;
import com.mcchajian.rt.command.Snbt;
import com.mcchajian.rt.inventory.ContainerStackCodec;
import com.mcchajian.rt.inventory.ItemRegistryIds;
import com.mcchajian.rt.inventory.ModItemRegistry;
import com.mcchajian.rt.inventory.Nbt;

/**
 * One versioned command edit. The NBT view only exposes Slot/id/count. Unmodified
 * stacks and in-place edits retain their native component payload by source slot.
 * An explicit replacement (e.g. /loot replace) creates a fresh stack.
 */
final class ContainerItems {
    private static final Pattern ID = Pattern.compile("[a-z0-9_.-]+:[a-z0-9_./-]+");
    private final int dimension, x, y, z;
    private final long revision;
    final int size;
    final String kind;
    final Nbt.CompoundTag root;
    private final Map<String, String> readOnly;
    private final IdentityHashMap<Nbt.CompoundTag, Integer> origins = new IdentityHashMap<>();
    private final String[] ids;
    private final int[] counts;
    private final int[] sources;
    private static final byte[] EMPTY_PAYLOAD = new byte[0];
    private byte[][] sourcePayloads;
    private byte[][] replacements;

    static ContainerItems open(final int dimension, final int x, final int y, final int z) {
        final long[] version = new long[2];
        final String[] error = new String[1];
        final Nbt.CompoundTag root = DataCommand.blockNbtAt(dimension, x, y, z, error, version);
        if (root == null) throw new IllegalArgumentException(error[0]);
        return new ContainerItems(dimension, x, y, z, root, version);
    }

    private ContainerItems(final int dimension, final int x, final int y, final int z,
                           final Nbt.CompoundTag root, final long[] version) {
        this.dimension = dimension;
        this.x = x;
        this.y = y;
        this.z = z;
        this.root = root;
        revision = version[0];
        size = Math.toIntExact(version[1]);
        kind = root.get("id") instanceof Nbt.StringTag tag ? tag.value() : "";
        if (size <= 0 || size > 256) {
            throw new IllegalArgumentException("Block entity " + kind
                    + " has no writable container Items in this runtime");
        }
        readOnly = readOnlyFields();
        ids = new String[size];
        counts = new int[size];
        sources = new int[size];
        parseItems(null, null);
    }

    private Map<String, String> readOnlyFields() {
        final Map<String, String> fields = new LinkedHashMap<>();
        root.entries().forEach((key, value) -> {
            if (!"Items".equals(key)) fields.put(key, Snbt.stringify(value));
        });
        return fields;
    }

    private static IllegalArgumentException reject(final String reason) {
        return new IllegalArgumentException(reason + "; nothing was modified");
    }

    private static Integer integral(final Nbt.Tag tag) {
        if (tag instanceof Nbt.ByteTag b) return (int) b.value();
        if (tag instanceof Nbt.ShortTag s) return (int) s.value();
        if (tag instanceof Nbt.IntTag i) return i.value();
        if (tag instanceof Nbt.LongTag l && (int) l.value() == l.value()) return (int) l.value();
        return null;
    }

    static boolean storageContainer(final String kind) {
        return switch (kind) {
            case "minecraft:hopper", "minecraft:dropper", "minecraft:dispenser",
                    "minecraft:chest", "minecraft:trapped_chest", "minecraft:barrel",
                    "minecraft:shulker_box" -> true;
            default -> kind.endsWith("_shulker_box");
        };
    }

    /**
     * Structure data is a new inventory, not an edit of an existing slot. Normalize
     * legacy Count and optional count tags. Preserve all unknown component tags in
     * the serialized payload. Native validation checks the actual block and slots.
     */
    static byte[] templateData(final String block, final Nbt.CompoundTag source) {
        if (source == null) return null;
        final String key = CommandResources.id(block, "block");
        final String kind = key.startsWith("minecraft:") && key.endsWith("_shulker_box")
                ? "minecraft:shulker_box" : key;
        if (!storageContainer(kind) && !kind.equals("minecraft:brewing_stand")
                && !kind.equals("minecraft:furnace") && !kind.equals("minecraft:blast_furnace")
                && !kind.equals("minecraft:smoker")) return null;

        if (source.get("id") != null && (!(source.get("id") instanceof Nbt.StringTag id)
                || !CommandResources.id(id.value(), "block entity").equals(kind))) {
            throw reject("Template block entity id does not match " + kind);
        }
        if (source.get("LootTable") != null) {
            throw reject("Template container has an unresolved loot table");
        }
        final Nbt.CompoundTag entity = new Nbt.CompoundTag().putString("id", kind);
        source.entries().forEach((name, value) -> {
            if (!name.equals("Items") && !name.equals("id")
                    && !name.equals("x") && !name.equals("y") && !name.equals("z")) {
                entity.put(name, value);
            }
        });
        final java.util.List<Nbt.Tag> normalized = new java.util.ArrayList<>();
        if (source.get("Items") != null) {
            if (!(source.get("Items") instanceof Nbt.ListTag entries) || entries.values().size() > 27) {
                throw reject("Invalid template container Items");
            }
            int used = 0;
            for (final Nbt.Tag raw : entries.values()) {
                if (!(raw instanceof Nbt.CompoundTag stack) || !(stack.get("id") instanceof Nbt.StringTag item)) {
                    throw reject("Invalid template item");
                }
                final Integer slot = integral(stack.get("Slot"));
                if (slot == null || slot < 0 || slot >= 27 || (used & (1 << slot)) != 0) {
                    throw reject("Invalid or duplicate slot in template Items");
                }
                used |= 1 << slot;
                final String name = CommandResources.id(item.value(), "item");
                if (stack.get("Count") != null && stack.get("count") != null) {
                    throw reject("Ambiguous count in template Items");
                }
                final Nbt.Tag amount = stack.get("count") == null ? stack.get("Count") : stack.get("count");
                final Integer count = amount == null ? Integer.valueOf(1) : integral(amount);
                if (count == null) throw reject("Invalid count in template Items");
                checkNewStack(name, count);
                if (stack.get("components") != null && !(stack.get("components") instanceof Nbt.CompoundTag)) {
                    throw reject("Invalid components in template Items");
                }
                final Nbt.CompoundTag out = new Nbt.CompoundTag().putByte("Slot", slot.byteValue())
                        .putString("id", name).putInt("count", count);
                stack.entries().forEach((field, value) -> {
                    if (!field.equals("Slot") && !field.equals("id")
                            && !field.equals("count") && !field.equals("Count")) out.put(field, value);
                });
                normalized.add(out);
            }
        }
        entity.put("Items", new Nbt.ListTag(Nbt.TAG_COMPOUND, normalized));
        final byte[] raw = Nbt.toBytes(entity);
        final byte[] named = new byte[raw.length + 2];
        named[0] = raw[0];
        System.arraycopy(raw, 1, named, 3, raw.length - 1);
        return named;
    }

    private static void checkNewStack(final String id, final int count) {
        int max = 64;
        if (id.startsWith("minecraft:")) {
            final Material material = Material.getMaterial(id.substring(10).toUpperCase(Locale.ROOT));
            if (ItemRegistryIds.idOf(material) <= 0) {
                throw reject("Invalid item id in block Items: " + id);
            }
            max = Math.min(max, new ItemStack(material).getMaxStackSize());
        } else if (ModItemRegistry.runtimeIdFor(id) < 0) {
            throw reject("Invalid item id in block Items: " + id);
        }
        if (count < 1 || count > max) {
            throw reject("Invalid count in block Items: " + count + " (expected 1.." + max
                    + " for " + id + ")");
        }
    }

    private void parseItems(final String[] before, final int[] originalCounts) {
        Arrays.fill(sources, -1);
        final Nbt.Tag items = root.get("Items");
        if (items == null) return;
        if (!(items instanceof Nbt.ListTag list)) {
            throw reject("Block-entity Items must be a list of {Slot,id,count} compounds");
        }
        for (final Nbt.Tag raw : list.values()) {
            if (!(raw instanceof Nbt.CompoundTag entry)) {
                throw reject("Block-entity Items must be a list of {Slot,id,count} compounds");
            }
            if (entry.entries().size() != 3 || entry.get("Slot") == null
                    || entry.get("id") == null || entry.get("count") == null) {
                throw reject("Block-entity Items entries must contain exactly Slot, id, and count"
                        + " (item components/extra tags are not supported)");
            }
            final Integer slot = integral(entry.get("Slot"));
            if (slot == null || slot < 0 || slot >= size) {
                throw reject("Invalid slot in block Items: " + Snbt.stringify(entry.get("Slot"))
                        + " (container has " + size + " slots)");
            }
            if (ids[slot] != null) throw reject("Duplicate slot in block Items: " + slot);
            if (!(entry.get("id") instanceof Nbt.StringTag name)) {
                throw reject("Block-entity Items entry id must be a string");
            }
            final String key = name.value().toLowerCase(Locale.ROOT);
            final String id = key.indexOf(':') >= 0 ? key : "minecraft:" + key;
            if (!ID.matcher(id).matches()) throw reject("Invalid item id in block Items: " + key);
            final Integer count = integral(entry.get("count"));
            if (count == null || count < 1 || count > 64) {
                throw reject("Invalid count in block Items: " + Snbt.stringify(entry.get("count"))
                        + " (expected 1..64; omit empty slots)");
            }
            if (before == null) {
                origins.put(entry, slot);
                sources[slot] = slot;
            } else {
                final int source = origins.getOrDefault(entry, slot);
                if (id.equals(before[source])) sources[slot] = source;
                // Do not reinterpret pre-existing opaque mod stacks when a neighbour changes.
                if (sources[slot] < 0 || count != originalCounts[source]) checkNewStack(id, count);
            }
            ids[slot] = id;
            counts[slot] = count;
        }
    }

    void commitNbt() {
        final Map<String, String> after = readOnlyFields();
        if (!readOnly.equals(after)) {
            final String key = readOnly.keySet().stream()
                    .filter(k -> !Objects.equals(readOnly.get(k), after.get(k))).findFirst()
                    .orElseGet(() -> after.keySet().stream().filter(k -> !readOnly.containsKey(k))
                            .findFirst().orElse("?"));
            throw new IllegalArgumentException("Block-entity NBT writes other than Items are not"
                    + " supported by this runtime (cannot change '" + key
                    + "'; nothing was modified)");
        }
        final String[] before = ids.clone();
        final int[] originalCounts = counts.clone();
        Arrays.fill(ids, null);
        Arrays.fill(counts, 0);
        parseItems(before, originalCounts);
        commitSlots();
    }

    /** Filter against one revision. Decode full stacks only for predicates that need components. */
    int matchingCount(final CommandItemPredicate predicate, final int slot) {
        int matched = 0;
        for (int i = slot < 0 ? 0 : slot; i < size && (slot < 0 || i == slot); ++i) {
            if (ids[i] != null && predicate.accepts(ids[i])
                    && predicate.test(counts[i], predicate.needsComponents() ? copyForPlayer(i) : null)) {
                matched += counts[i];
            }
        }
        return matched;
    }

    /**
     * Distribute one roll in container order. Merge only byte-identical component data.
     * Existing payloads are queried once per source, only after id and capacity match.
     * Unrecognized components stay untouched, with no lossy conversion through ItemMeta.
     * Returns the count not placed, leaving the caller's stack unchanged.
     */
    int insert(final ItemStack stack) {
        final String id = ItemArgument.id(stack);
        final byte[] data = encodeLoot(stack);
        int left = stack.getAmount();
        checkNewStack(id, left);
        final int limit = Math.min(64, stack.getMaxStackSize());
        if (limit <= 0 || left > limit) throw reject("Invalid loot amount for " + id + ": " + left);
        for (int i = 0; i < size && left > 0; ++i) {
            if (ids[i] == null) {
                ids[i] = id;
                counts[i] = left;
                freshStack(i, data);
                return 0;
            }
            if (counts[i] >= limit || !id.equals(ids[i])) continue;
            if (!Arrays.equals(components(i), data)) continue;
            final int moved = Math.min(left, limit - counts[i]);
            counts[i] += moved;
            left -= moved;
        }
        return left;
    }

    private static byte[] encodeLoot(ItemStack stack) {
        if (stack == null || !stack.hasItemMeta()) return EMPTY_PAYLOAD;
        if (stack.isModItem()) throw reject("Unsupported mod item components: " + ItemArgument.id(stack));
        return ContainerStackCodec.encodeDiskStack(stack);
    }

    private byte[] components(int slot) {
        int origin = sources[slot];
        if (origin < 0) return replacements == null || replacements[slot] == null
                ? EMPTY_PAYLOAD : replacements[slot];
        if (sourcePayloads == null) sourcePayloads = new byte[size][];
        if (sourcePayloads[origin] == null) sourcePayloads[origin] = payload(origin);
        return sourcePayloads[origin];
    }

    private void freshStack(int slot, byte[] data) {
        sources[slot] = -1;
        if (data.length != 0) {
            if (replacements == null) replacements = new byte[size][];
            replacements[slot] = data;
        } else if (replacements != null) {
            replacements[slot] = null;
        }
    }

    void checkSlot(final int slot) {
        if (slot < 0 || slot >= size) {
            throw reject("Invalid container slot: " + slot + " (container has " + size + " slots)");
        }
    }

    private byte[] payload(final int slot) {
        final byte[] payload;
        try {
            payload = NativeBridge.worldContainerPayloadInDimension(dimension, x, y, z, revision, slot);
        } catch (final LinkageError unavailable) {
            throw reject("Container component bridge unavailable (requires a running host)");
        }
        if (payload == null) throw reject("Container changed or component data unavailable");
        return payload;
    }

    /** Decode only for transfer into a Java inventory. Never substitute the id/count projection. */
    ItemStack copyForPlayer(final int slot) {
        checkSlot(slot);
        final byte[] payload = payload(slot);
        if (ids[slot] == null) return null;
        try {
            return ContainerStackCodec.decodeDiskStack(ids[slot], counts[slot], payload);
        } catch (final IllegalArgumentException invalid) {
            throw reject("Cannot copy components of " + ids[slot] + " into a player inventory");
        }
    }

    /** A direct single-slot operation. Other slots retain their original component bytes. */
    void replaceFromPlayer(final int slot, final ItemStack stack) {
        checkSlot(slot);
        final String id;
        final int count;
        final byte[] payload;
        if (stack == null || stack.isEmpty()) {
            id = null;
            count = 0;
            payload = new byte[0];
        } else {
            id = ItemArgument.id(stack);
            if (stack.isModItem() && stack.hasItemMeta()) {
                throw reject("Unsupported mod item components: " + id);
            }
            count = stack.getAmount();
            if (count < 1 || count > 64 || count > stack.getMaxStackSize()) {
                throw reject("Invalid replacement amount for " + id + ": " + count);
            }
            try {
                payload = ContainerStackCodec.encodeDiskStack(stack);
            } catch (final IllegalArgumentException invalid) {
                throw reject("Cannot copy components of " + id + " into a container");
            }
        }
        try {
            checkCommit(NativeBridge.worldContainerReplaceInDimension(dimension, x, y, z, revision, slot, id, count, payload));
        } catch (final LinkageError unavailable) {
            throw reject("Container component bridge unavailable (requires a running host)");
        }
    }

    /** Raw server-side copy explicitly allows duplication, unlike a move in an Items edit. */
    void copyFromBlock(final int slot, final ContainerItems source, final int sourceSlot) {
        checkSlot(slot);
        source.checkSlot(sourceSlot);
        if (source.dimension != dimension) throw reject("Container dimensions differ");
        try {
            checkCommit(NativeBridge.worldContainerCopyInDimension(dimension, x, y, z, revision, slot, source.x, source.y,
                    source.z, source.revision, sourceSlot));
        } catch (final LinkageError unavailable) {
            throw reject("Container component bridge unavailable (requires a running host)");
        }
    }

    void replace(final int slot, final ItemStack stack) {
        checkSlot(slot);
        if (stack == null) {
            ids[slot] = null;
            counts[slot] = 0;
        } else {
            final String id = stack.isModItem() ? stack.getModItemId()
                    : "minecraft:" + stack.getType().name().toLowerCase(Locale.ROOT);
            checkNewStack(id, stack.getAmount());
            ids[slot] = id;
            counts[slot] = stack.getAmount();
        }
        freshStack(slot, encodeLoot(stack));
    }

    void commitSlots() {
        final int rc;
        try {
            rc = replacements == null
                    ? NativeBridge.worldContainerCommitInDimension(dimension, x, y, z, revision, ids, counts, sources)
                    : NativeBridge.worldContainerCommitWithPayloads(dimension, x, y, z, revision,
                            ids, counts, sources, replacements);
        } catch (final LinkageError unbound) {
            throw reject("Container write bridge unavailable (requires a running host)");
        }
        checkCommit(rc);
    }

    private static void checkCommit(final int rc) {
        if (rc == -2) throw reject("Container changed during command");
        if (rc != 0) throw reject("Container rejected slot update (native rc=" + rc + ")");
    }
}
