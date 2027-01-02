package com.mcchajian.rt.inventory;

import static com.mcchajian.rt.inventory.ItemComponentCodec.*;
import static com.mcchajian.rt.inventory.Nbt.*;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.TreeSet;

import io.papermc.paper.datacomponent.DataComponentTypes;
import org.bukkit.Material;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.inventory.ItemStack;

import net.kyori.adventure.text.Component;

/** Protocol 774 codec for server-owned stacks and the runtime item model. */
public final class ContainerStackCodec {
    // Values match container_slots.h / InventoryBridge's container descriptors.
    private static final int STACKABLE = 0x100;
    private static final int EMPTY_BUCKET = 0x200;
    private static final int CUSTOM_PICKUP = 0x400;
    private static final int BINDING_CURSE = 0x800;
    private static final int HAS_RAW_PATCH = 0x2000;
    private static final int EQUIPPABLE = 32;
    private static final int BUNDLE_CONTENTS = 48;
    private static final byte[] NO_PAYLOAD = {};

    private ContainerStackCodec() {}

    /** Wire patch excludes the item id and count. Each result owns its patch array. */
    public record Encoded(int itemId, int maxStackSize, int traits, byte[] wirePatch) {}

    private record Prototype(int itemId, int components, int max, int equipment,
                             boolean emptyBucket, boolean bundle) {}

    private static final class Prototypes {
        private static final Map<String, Prototype> BY_PATH = load();

        private static Map<String, Prototype> load() {
            final Map<String, Prototype> items = new HashMap<>();
            for (final Material material : Material.values()) {
                final int id = ItemRegistryIds.idOf(material);
                if (id <= 0) {
                    continue;
                }
                final int components = ItemComponentDefaults.indexOf(material);
                final int max = ItemComponentDefaults.maxStackSize(material);
                if (components != id || max < 1 || max > 99) {
                    throw new IllegalStateException("Invalid protocol 774 prototype: " + material);
                }
                final String path = material.name().toLowerCase(Locale.ROOT);
                items.put(path, new Prototype(id, components, max, equipment(id),
                        material == Material.BUCKET, ItemComponentDefaults.has(components, BUNDLE_CONTENTS)));
            }
            if (items.size() != ItemRegistryIds.COUNT - 1) {
                throw new IllegalStateException("Incomplete protocol 774 item registry");
            }
            return Map.copyOf(items);
        }
    }

    static int prototypeEquipment(final int id) {
        return equipment(id);
    }

    // Exported from the 1.21.11 Equippable.slot values in reference/mcdata/item_components.json.
    // BODY and SADDLE are animal slots and have no corresponding player inventory slot.
    private static int equipment(final int id) {
        return switch (id) {
            case 357, 887, 954, 958, 962, 966, 970, 974, 978,
                 1233, 1234, 1235, 1236, 1237, 1238, 1239 -> 1; // HEAD
            case 862, 955, 959, 963, 967, 971, 975, 979 -> 2; // CHEST
            case 956, 960, 964, 968, 972, 976, 980 -> 3; // LEGS
            case 957, 961, 965, 969, 973, 977, 981 -> 4; // FEET
            case 1295 -> 5; // OFFHAND
            default -> 0;
        };
    }

    /** Resolve a non-air prototype by its resource location. An absent namespace means minecraft. */
    public static Encoded prototype(final String id) {
        return encode(id, 1, NO_PAYLOAD);
    }

    /**
     * Encode a nonempty stack. The payload has a disk NBT header (TAG_Compound and a zero-length
     * root name), even though network NBT omits the name length entirely.
     * @throws IllegalArgumentException unknown, malformed, invalid or unsupported item data
     */
    public static Encoded encode(final String id, final int count, final byte[] payload) {
        return encode(id, count, payload, false);
    }

    private static byte[] comparisonPatch(final String id, final int count, final byte[] payload) {
        return encode(id, count, payload, true).wirePatch();
    }

    private static Encoded encode(final String id, final int count, final byte[] payload,
                                  final boolean canonicalText) {
        if (id == null || payload == null || count <= 0) {
            throw new IllegalArgumentException("Invalid container stack arguments");
        }
        final String path = id.startsWith("minecraft:") ? id.substring("minecraft:".length()) : id;
        final Prototype prototype = Prototypes.BY_PATH.get(path);
        if (prototype == null) {
            // Mod item: namespaced id outside minecraft, prototype-only (no component support).
            final String modId = ModItemRegistry.normalizeId(id);
            if (modId != null && !modId.startsWith("minecraft:") && path.indexOf(':') >= 0) {
                final int runtimeId = ModItemRegistry.runtimeIdFor(modId);
                if (runtimeId <= 0) {
                    throw new IllegalArgumentException("Unknown mod item: " + id);
                }
                if (payload.length != 0) {
                    throw new IllegalArgumentException("Mod item components are not supported: " + id);
                }
                if (count > 64) {
                    throw new IllegalArgumentException("Container stack count exceeds its maximum");
                }
                return new Encoded(runtimeId, 64,
                        traits(0, 64, false, false, false, false), new byte[] {0, 0});
            }
            throw new IllegalArgumentException("Unknown or empty container item: " + id);
        }
        if (payload.length != 0) {
            return encodePatch(prototype, count, payload, canonicalText);
        }
        if (count > prototype.max()) {
            throw new IllegalArgumentException("Container stack count exceeds its maximum");
        }
        return new Encoded(prototype.itemId(), prototype.max(), traits(prototype.equipment(),
                prototype.max(), prototype.emptyBucket(), prototype.bundle(), false, false)
                | (ItemComponentDefaults.has(prototype.components(), MAX_DAMAGE) ? InventoryBridge.GRINDABLE : 0),
                new byte[] {0, 0});
    }

    /** Decode a nonempty item whose id and count were read separately from disk.
     * @throws IllegalArgumentException malformed, unsupported or lossy item data
     */
    public static ItemStack decodeDiskStack(final String id, final int count, final byte[] payload) {
        // Mod item disk stacks: namespaced id outside minecraft, prototype-only (empty payload or
        // the empty wire patch); real components for mod items are not modelled yet.
        final String modId = ModItemRegistry.normalizeId(id);
        if (modId != null && !modId.startsWith("minecraft:")) {
            final int runtimeId = ModItemRegistry.runtimeIdFor(modId);
            if (runtimeId <= 0) {
                throw new IllegalArgumentException("Unknown mod item: " + id);
            }
            final byte[] p = payload == null ? NO_PAYLOAD : payload;
            if (p.length != 0 && !(p.length == 2 && p[0] == 0 && p[1] == 0)) {
                throw new IllegalArgumentException("Mod item components are not supported: " + id);
            }
            if (count <= 0 || count > 64) {
                throw new IllegalArgumentException("Invalid mod item count for " + id + ": " + count);
            }
            return ItemStack.modItem(modId, runtimeId, count);
        }
        final Encoded original = encode(id, count, payload);
        final ItemStack result = new ItemStack(Material.valueOf(vanillaPath(id).toUpperCase(Locale.ROOT)), count);
        try {
            final ItemMetaImpl meta = decodePatch(original.wirePatch());
            if (!result.setItemMeta(meta)) {
                throw invalid("cannot apply decoded metadata");
            }
            final byte[] saved = diskPayload((ItemMetaImpl) result.getItemMeta());
            final Encoded roundTrip = encode(id, count, saved);
            if (original.maxStackSize() != roundTrip.maxStackSize()
                    || (!Arrays.equals(original.wirePatch(), roundTrip.wirePatch())
                    && !Arrays.equals(comparisonPatch(id, count, payload), comparisonPatch(id, count, saved)))) {
                throw invalid("disk component patch cannot round-trip through the runtime item model");
            }
            return result;
        } catch (final UnsupportedOperationException | IllegalStateException | UncheckedIOException e) {
            throw new IllegalArgumentException("Cannot decode disk stack " + id, e);
        } catch (final com.google.gson.JsonParseException e) {
            throw new IllegalArgumentException("Invalid text component for " + id, e);
        }
    }

    /** Encode a nonempty item as empty-named disk NBT containing only its component patch.
     * A validated prototype-only item returns an empty byte array.
     * @throws IllegalArgumentException malformed, unsupported or lossy item data
     */
    public static byte[] encodeDiskStack(final ItemStack stack) {
        if (stack != null && stack.isModItem()) {
            // Mod item: prototype-only disk stack (empty payload = marker "1").
            if (stack.getAmount() <= 0) {
                throw invalid("invalid mod item stack amount");
            }
            return NO_PAYLOAD;
        }
        if (stack == null || stack.getType() == null || stack.getAmount() <= 0
                || !(stack.getItemMeta() instanceof ItemMetaImpl meta)) {
            throw invalid("invalid stack or unsupported item metadata");
        }
        final String id = stack.getType().name().toLowerCase(Locale.ROOT);
        final byte[] payload = diskPayload(meta);
        final ItemMetaImpl restored = (ItemMetaImpl) decodeDiskStack(id, stack.getAmount(), payload).getItemMeta();
        // Validate every encoded field, including explicit empty values and PDC bytes.
        if (!Objects.equals(meta.customModelData, restored.customModelData)
                || !Objects.equals(meta.maxStackSize, restored.maxStackSize)
                || !Objects.equals(meta.damage, restored.damage)
                || !Objects.equals(meta.repairCost, restored.repairCost)
                || !Objects.equals(meta.glintOverride, restored.glintOverride)
                || meta.intangibleProjectile != restored.intangibleProjectile
                || !Objects.equals(meta.chargedShots, restored.chargedShots)
                || !Objects.equals(meta.containerContents, restored.containerContents)
                || !Objects.equals(meta.boxValues, restored.boxValues)
                || !Objects.equals(meta.boxLock, restored.boxLock)
                || !Objects.equals(meta.potionContents, restored.potionContents)
                || !Objects.equals(meta.stewEffects, restored.stewEffects)
                || !Objects.equals(meta.book, restored.book)
                || !Objects.equals(meta.rocket, restored.rocket)
                || !Objects.equals(meta.trim, restored.trim)
                || meta.unbreakable != restored.unbreakable
                || !Objects.equals(meta.glider, restored.glider)
                || !Objects.equals(meta.customName, restored.customName)
                || !Objects.equals(meta.itemName, restored.itemName)
                || !Objects.equals(meta.lore, restored.lore)
                || !Objects.equals(meta.enchantments, restored.enchantments)
                || !Objects.equals(meta.storedEnchantments, restored.storedEnchantments)
                || (meta.customData != null && !meta.customData.isEmpty()
                    && (restored.customData == null || !Arrays.equals(Nbt.toBytes(meta.customData),
                            Nbt.toBytes(restored.customData))))) {
            throw invalid("runtime item metadata cannot round-trip through disk");
        }
        return payload;
    }

    private static byte[] diskPayload(final ItemMetaImpl meta) {
        final var components = new CompoundTag();
        try {
            if (meta.customData != null && !meta.customData.isEmpty()) {
                validateRuntimeNbt(meta.customData, 2);
                components.put("minecraft:custom_data", meta.customData);
            }
            putInt(components, "minecraft:max_stack_size", meta.maxStackSize);
            putInt(components, "minecraft:damage", meta.damage);
            if (meta.unbreakable) {
                components.put("minecraft:unbreakable", new CompoundTag());
            }
            if (meta.glider != null) {
                components.put(meta.glider ? "minecraft:glider" : "!minecraft:glider", new CompoundTag());
            }
            if (meta.customName != null) {
                components.put("minecraft:custom_name", Nbt.fromBytes(componentValue(meta.customName)));
            }
            if (meta.itemName != null) {
                components.put("minecraft:item_name", Nbt.fromBytes(componentValue(meta.itemName)));
            }
            if (meta.lore != null) {
                if (meta.lore.isEmpty()) {
                    throw invalid("runtime wire codec omits an explicit empty lore component");
                }
                final var lines = new ArrayList<Tag>(meta.lore.size());
                for (final Component line : meta.lore) {
                    final Tag tag = Nbt.fromBytes(componentValue(line));
                    lines.add(tag.id() == TAG_COMPOUND ? tag : new CompoundTag().put("", tag));
                }
                components.put("minecraft:lore", new ListTag(TAG_COMPOUND, lines));
            }
            if (meta.enchantments != null) {
                if (meta.enchantments.isEmpty()) {
                    throw invalid("runtime wire codec omits an explicit empty enchantments component");
                }
                final var levels = new CompoundTag();
                meta.enchantments.forEach((enchantment, level) -> levels.putInt(enchantment.getKey().toString(), level));
                components.put("minecraft:enchantments", levels);
            }
            if (meta.storedEnchantments != null) {
                final var levels = new Nbt.CompoundTag();
                meta.storedEnchantments.forEach((key, level) -> levels.putInt(key.getKey().toString(), level));
                components.put("minecraft:stored_enchantments", levels);
            }
            if (meta.customModelData != null) {
                final float modelNumber = meta.customModelData.floatValue();
                if ((double) modelNumber != meta.customModelData.doubleValue()) {
                    throw invalid("custom_model_data integer has no exact float representation");
                }
                final var model = new CompoundTag().put("floats", new ListTag(TAG_FLOAT,
                        List.of(new FloatTag(modelNumber))));
                components.put("minecraft:custom_model_data", model);
            }
            putInt(components, "minecraft:repair_cost", meta.repairCost);
            if (meta.intangibleProjectile) components.put("minecraft:intangible_projectile", new CompoundTag());
            if (meta.chargedShots != null) components.put("minecraft:charged_projectiles", meta.chargedShots.disk());
            if (meta.boxValues != null) components.put("minecraft:block_entity_data", meta.boxValues.disk());
            if (meta.containerContents != null) components.put("minecraft:container", meta.containerContents.disk());
            if (meta.boxLock != null) components.put("minecraft:lock", meta.boxLock.disk());
            if (meta.potionContents != null) {
                components.put("minecraft:potion_contents", meta.potionContents.disk());
            }
            if (meta.book != null) meta.book.put(components);
            if (meta.rocket != null) components.put("minecraft:fireworks", meta.rocket.disk());
            if (meta.stewEffects != null) {
                components.put("minecraft:suspicious_stew_effects", meta.stewEffects.disk());
            }
            if (meta.trim != null) {
                components.put("minecraft:trim", meta.trim.disk());
            }
            if (meta.glintOverride != null) {
                components.putByte("minecraft:enchantment_glint_override", (byte) (meta.glintOverride ? 1 : 0));
            }
            if (components.isEmpty()) {
                return NO_PAYLOAD;
            }
            final var bytes = new ByteArrayOutputStream();
            final var out = new DataOutputStream(bytes);
            out.writeByte(TAG_COMPOUND);
            out.writeUTF("");
            new CompoundTag().put("components", components).writePayload(out);
            return bytes.toByteArray();
        } catch (final IOException | UncheckedIOException e) {
            throw new IllegalArgumentException("Cannot write stack disk NBT", e);
        }
    }

    private static void putInt(final CompoundTag components, final String name, final Integer value) {
        if (value != null) {
            components.putInt(name, value);
        }
    }

    private static void validateRuntimeNbt(final Tag tag, final int depth) {
        if (tag == null || depth > MAX_NBT_DEPTH) {
            throw invalid("invalid custom_data tag or nesting");
        }
        switch (tag) {
            case CompoundTag compound -> {
                for (final var entry : compound.entries().entrySet()) {
                    if (entry.getKey() == null) {
                        throw invalid("null custom_data field name");
                    }
                    validateRuntimeNbt(entry.getValue(), depth + 1);
                }
            }
            case ListTag list -> {
                for (final Tag element : list.values()) {
                    if (element == null || element.id() != list.elementId()) {
                        throw invalid("inconsistent custom_data list element type");
                    }
                    validateRuntimeNbt(element, depth + 1);
                }
            }
            case FloatTag value -> {
                if (Float.floatToRawIntBits(value.value()) != Float.floatToIntBits(value.value())) {
                    throw invalid("custom_data float NaN payload cannot be preserved");
                }
            }
            case DoubleTag value -> {
                if (Double.doubleToRawLongBits(value.value()) != Double.doubleToLongBits(value.value())) {
                    throw invalid("custom_data double NaN payload cannot be preserved");
                }
            }
            case ByteTag ignored -> { }
            case ShortTag ignored -> { }
            case IntTag ignored -> { }
            case LongTag ignored -> { }
            case StringTag ignored -> { }
            case ByteArrayTag ignored -> { }
            case IntArrayTag ignored -> { }
            case LongArrayTag ignored -> { }
            default -> throw invalid("unknown runtime custom_data tag implementation");
        }
    }

    private static int traits(final int equipment, final int max, final boolean emptyBucket,
                              final boolean bundle, final boolean binding, final boolean patched) {
        return equipment | (max > 1 ? STACKABLE : 0) | (emptyBucket ? EMPTY_BUCKET : 0)
                | (bundle ? CUSTOM_PICKUP : 0) | (binding ? BINDING_CURSE : 0)
                | (patched ? HAS_RAW_PATCH : 0);
    }

    private static final int MAX_NBT_BYTES = 2 * 1024 * 1024;
    private static final int MAX_NBT_DEPTH = 512;

    private static Encoded encodePatch(final Prototype prototype, final int count, final byte[] payload,
                                       final boolean canonicalText) {
        if (payload.length > MAX_NBT_BYTES) {
            throw invalid("NBT exceeds the network size limit");
        }
        final DiskNbt nbt = new DiskNbt(payload);
        final Map<String, Value> root = nbt.readRoot();
        final Value components = root.get("components");
        if (root.size() != (components == null ? 0 : 1)) {
            throw invalid("unrecognized stack fields " + root.keySet());
        }
        final var added = new TreeMap<Integer, byte[]>();
        final var removed = new TreeSet<Integer>();
        int max = prototype.max();
        int equipment = prototype.equipment();
        boolean bundle = prototype.bundle();
        boolean maxDamage = ItemComponentDefaults.has(prototype.components(), MAX_DAMAGE);
        boolean binding = false;
        boolean enchanted = false;
        boolean unbreakable = false;
        if (components != null) {
            for (final var entry : components.compound().entrySet()) {
                final String key = entry.getKey();
                final boolean removal = key.startsWith("!");
                final String path = vanillaPath(removal ? key.substring(1) : key);
                final Integer type = ComponentIds.VALUES.get(path);
                if (type == null || added.containsKey(type) || removed.contains(type)) {
                    throw invalid("unknown or duplicate component " + key);
                }
                final Value value = entry.getValue();
                if (removal) {
                    requireUnit(value, key);
                    removed.add(type);
                    switch (type) {
                        case MAX_STACK_SIZE -> max = 1; // ItemStack#getMaxStackSize fallback
                        case MAX_DAMAGE -> maxDamage = false;
                        case EQUIPPABLE -> equipment = 0;
                        case BUNDLE_CONTENTS -> bundle = false;
                    }
                } else {
                    final byte[] wire;
                    switch (type) {
                        case CUSTOM_DATA -> {
                            value.compound();
                            wire = nbt.networkTag(value);
                        }
                        case MAX_STACK_SIZE -> {
                            max = rangedInt(value, 1, 99, key);
                            wire = intValue(max);
                        }
                        case MAX_DAMAGE -> {
                            maxDamage = true;
                            wire = intValue(rangedInt(value, 1, Integer.MAX_VALUE, key));
                        }
                        case DAMAGE, REPAIR_COST -> wire = intValue(rangedInt(value, 0, Integer.MAX_VALUE, key));
                        case UNBREAKABLE, GLIDER, INTANGIBLE_PROJECTILE -> {
                            if (type == UNBREAKABLE) unbreakable = true;
                            requireUnit(value, key);
                            // The fallback stream codec for this unit keeps the empty compound.
                            wire = type == INTANGIBLE_PROJECTILE ? nbt.networkTag(value) : NO_PAYLOAD;
                        }
                        case CUSTOM_NAME, ITEM_NAME -> wire = textValue(nbt, value, canonicalText);
                        case LORE -> wire = loreValue(nbt, value, canonicalText);
                        case ENCHANTMENTS, STORED_ENCHANTMENTS -> {
                            final Map<Enchantment, Integer> values = enchantments(value);
                            wire = enchantmentsValue(values);
                            enchanted |= !values.isEmpty();
                            if (type == ENCHANTMENTS) {
                                binding = values.containsKey(Enchantment.BINDING_CURSE);
                            }
                        }
                        case CUSTOM_MODEL_DATA -> wire = customModelDataValue(value);
                        case ENCHANTMENT_GLINT_OVERRIDE -> wire = boolValue(bool(value));
                        case CHARGED_PROJECTILES -> wire = chargedShots(nbt, value).wire();
                        case CONTAINER -> wire = containerContents(nbt, value).wire();
                        case BLOCK_ENTITY_DATA, LOCK -> wire = ShulkerData.fromDisk(type, nbt.networkTag(value)).wire();
                        case POTION_CONTENTS -> wire = potionContents(value).wire();
                        case WRITABLE_BOOK_CONTENT, WRITTEN_BOOK_CONTENT -> {
                            if (added.containsKey(WRITABLE_BOOK_CONTENT) || added.containsKey(WRITTEN_BOOK_CONTENT))
                                throw invalid("conflicting book contents");
                            wire = BookContents.fromDisk(type, nbt.networkTag(value)).wire();
                        }
                        case FIREWORKS -> wire = rocketFlight(value).wire();
                        case SUSPICIOUS_STEW_EFFECTS -> wire = stewEffects(value).wire();
                        case TRIM -> wire = trimValue(value).wire();
                        default -> throw invalid("unsupported component " + key);
                    }
                    added.put(type, wire);
                }
            }
        }
        if (count > max || (maxDamage && max > 1)) {
            throw invalid("invalid count or stackable damageable item");
        }
        final var wire = new ByteArrayOutputStream();
        writeVarInt(wire, added.size());
        writeVarInt(wire, removed.size());
        for (final var item : added.entrySet()) {
            writeVarInt(wire, item.getKey());
            wire.writeBytes(item.getValue());
        }
        removed.forEach(type -> writeVarInt(wire, type));
        if (wire.size() > MAX_NBT_BYTES) {
            throw invalid("component patch exceeds the network size limit");
        }
        return new Encoded(prototype.itemId(), max,
                traits(equipment, max, prototype.emptyBucket(), bundle, binding, true)
                | (enchanted || (maxDamage && !unbreakable) ? InventoryBridge.GRINDABLE : 0), wire.toByteArray());
    }

    /** Disk {@code {material:"ns:id", pattern:"ns:id"}} -> {@link ArmorTrimValue}. */
    private static ArmorTrimValue trimValue(Value value) {
        if (value.type() != TAG_COMPOUND) {
            throw invalid("trim must be a compound");
        }
        final var fields = value.compound();
        if (fields.size() != 2 || !fields.containsKey("material") || !fields.containsKey("pattern")) {
            throw invalid("trim must hold exactly material and pattern");
        }
        final int material = trimIndex(ArmorTrimValue.MATERIALS, vanillaPath(fields.get("material").string()));
        final int pattern = trimIndex(ArmorTrimValue.PATTERNS, vanillaPath(fields.get("pattern").string()));
        if (material < 0 || pattern < 0) {
            throw invalid("unknown trim material or pattern");
        }
        return new ArmorTrimValue(material, pattern);
    }

    private static int trimIndex(final String[] table, final String name) {
        for (int i = 0; i < table.length; ++i) {
            if (table[i].equals(name)) return i;
        }
        return -1;
    }

    private static ItemStack nestedStack(DiskNbt nbt, Value entry, boolean projectile) {
        var fields = entry.compound();
        var count = fields.get("count");
        var patch = fields.get("components");
        if (!fields.containsKey("id") || fields.size() != 1 + (count == null ? 0 : 1) + (patch == null ? 0 : 1))
            throw invalid("unexpected nested stack fields");
        byte[] payload = NO_PAYLOAD;
        if (patch != null) {
            for (var name : patch.compound().keySet()) {
                var key = vanillaPath(name.startsWith("!") ? name.substring(1) : name);
                if (key.equals("container") || key.equals("block_entity_data") || key.equals("lock") ||
                        (projectile && key.equals("charged_projectiles")))
                    throw invalid("nested storage or projectile");
            }
            var root = new CompoundTag().put("components", Nbt.fromBytes(nbt.networkTag(patch)));
            payload = Nbt.toNamedBytes(root, "");
        }
        return decodeDiskStack(fields.get("id").string(), count == null ? 1 :
                rangedInt(count, 1, 99, "nested stack count"), payload);
    }

    private static ChargedShots chargedShots(DiskNbt nbt, Value value) {
        if (value.type() != TAG_LIST || value.list().size() > ChargedShots.LIMIT)
            throw invalid("invalid charged projectile list");
        var shots = new ArrayList<ItemStack>(value.list().size());
        for (var entry : value.list()) shots.add(nestedStack(nbt, entry, true));
        return new ChargedShots(shots);
    }

    private static ContainerContents containerContents(DiskNbt nbt, Value value) {
        if (value.type() != TAG_LIST || value.list().size() > ContainerContents.MAX_SIZE)
            throw invalid("invalid container list");
        var slots = new ArrayList<ItemStack>(value.list().size());
        for (var entry : value.list()) {
            var fields = entry.compound();
            if (fields.size() != 2 || !fields.containsKey("slot") || !fields.containsKey("item"))
                throw invalid("unexpected container slot fields");
            int slot = rangedInt(fields.get("slot"), 0, ContainerContents.MAX_SIZE - 1, "container slot");
            while (slots.size() <= slot) slots.add(ItemStack.empty());
            if (!slots.get(slot).isEmpty()) throw invalid("duplicate container slot");
            slots.set(slot, nestedStack(nbt, fields.get("item"), false));
        }
        return ContainerContents.of(slots);
    }

    private static RocketFlight rocketFlight(Value value) {
        var fields = value.compound();
        var power = fields.get("flight_duration");
        var stars = fields.get("explosions");
        if (fields.size() != (power == null ? 0 : 1) + (stars == null ? 0 : 1)
                || (stars != null && (stars.type != TAG_LIST || !stars.list().isEmpty()))) {
            throw invalid("unsupported fireworks fields or explosion payload");
        }
        // The vanilla saved codec treats the signed TAG_Byte as unsigned.
        int duration = power == null ? 0 : power.type == TAG_BYTE
                ? (rangedInt(power, -128, 127, "rocket duration") & 255)
                : rangedInt(power, 0, 255, "rocket duration");
        return new RocketFlight(duration);
    }

    private static StewEffects stewEffects(Value value) {
        if (value.type() != TAG_LIST) throw invalid("stew effects must be a list");
        var entries = new ArrayList<io.papermc.paper.potion.SuspiciousEffectEntry>();
        for (var entry : value.list()) {
            var fields = entry.compound();
            var ticks = fields.get("duration");
            if (!fields.containsKey("id") || fields.size() != (ticks == null ? 1 : 2)) {
                throw invalid("invalid stew effect fields");
            }
            var id = org.bukkit.NamespacedKey.fromString(fields.get("id").string());
            var type = org.bukkit.potion.PotionEffectType.getByKey(id);
            if (type == null) throw invalid("unknown stew effect " + id);
            int duration = ticks == null ? StewEffects.DEFAULT_DURATION
                    : rangedInt(ticks, Integer.MIN_VALUE, Integer.MAX_VALUE, "stew duration");
            entries.add(io.papermc.paper.potion.SuspiciousEffectEntry.create(type, duration));
        }
        return new StewEffects(entries);
    }

    private static BasePotionContents potionContents(Value value) {
        if (value.type() == TAG_COMPOUND) {
            final var fields = value.compound();
            if (fields.isEmpty()) return BasePotionContents.EMPTY;
            if (fields.size() != 1 || !fields.containsKey("potion")) {
                throw invalid("unsupported custom potion contents");
            }
            value = fields.get("potion");
        }
        return BasePotionContents.byName(vanillaPath(value.string()));
    }

    private static String vanillaPath(final String key) {
        return key.startsWith("minecraft:") ? key.substring("minecraft:".length()) : key;
    }

    private static final class ComponentIds {
        private static final Map<String, Integer> VALUES = load();

        private static Map<String, Integer> load() {
            final Map<String, Integer> result = new HashMap<>();
            for (int id = 0; id < DataComponentTypes.registrySize(); id++) {
                final var type = DataComponentTypes.byId(id);
                if (type.isPersistent()) {
                    result.put(type.getKey().getKey(), id);
                }
            }
            return Map.copyOf(result);
        }
    }

    private static IllegalArgumentException invalid(final String reason) {
        return new IllegalArgumentException("Invalid or unsupported container stack: " + reason);
    }

    private static void requireUnit(final Value value, final String component) {
        if (!value.compound().isEmpty()) {
            throw invalid("expected an empty compound for " + component);
        }
    }

    private static int rangedInt(final Value value, final int min, final int max, final String component) {
        if (value.type() < TAG_BYTE || value.type() > TAG_LONG
                || value.number() < min || value.number() > max) {
            throw invalid("invalid integer for " + component);
        }
        return (int) value.number();
    }

    private static boolean bool(final Value value) {
        if (value.type() != TAG_BYTE || (value.number() != 0 && value.number() != 1)) {
            throw invalid("expected TAG_Byte 0 or 1 for boolean");
        }
        return value.number() == 1;
    }

    private static Map<Enchantment, Integer> enchantments(final Value value) {
        final var result = new TreeMap<Enchantment, Integer>(
                java.util.Comparator.comparingInt(Enchantment::networkId));
        for (final var entry : value.compound().entrySet()) {
            final String key = vanillaPath(entry.getKey());
            Enchantment enchantment = null;
            for (final Enchantment candidate : Enchantment.values()) {
                if (candidate.getKey().getKey().equals(key)) {
                    enchantment = candidate;
                    break;
                }
            }
            if (enchantment == null || result.putIfAbsent(enchantment,
                    rangedInt(entry.getValue(), 1, 255, key)) != null) {
                throw invalid("unknown or duplicate enchantment " + key);
            }
        }
        return result;
    }

    // The vanilla persistent and stream codecs both consume Component NBT. Forward supported
    // literal forms without a JSON conversion, including mixed-list wrappers and MUTF-8.
    private static byte[] textValue(final DiskNbt nbt, final Value value, final boolean canonicalText) {
        validateText(value);
        return canonicalText ? Nbt.toBytes(canonicalTextTag(value)) : nbt.networkTag(value);
    }

    // A literal string is equivalent to {text: ...}, and compound field order is irrelevant.
    // Compare every field and preserve child ordering and styling after those two equivalences.
    private static Tag canonicalTextTag(final Value value) {
        if (value.type() == TAG_STRING) {
            return new CompoundTag().putString("text", value.string());
        }
        if (value.type() == TAG_LIST) {
            return canonicalTextList(value.list());
        }
        final var text = new CompoundTag();
        for (final var entry : new TreeMap<>(value.compound()).entrySet()) {
            final Value field = entry.getValue();
            final Tag tag = switch (entry.getKey()) {
                case "extra" -> canonicalTextList(field.list());
                case "bold", "italic", "underlined", "strikethrough", "obfuscated" -> new ByteTag((byte) field.number());
                default -> new StringTag(field.string());
            };
            text.put(entry.getKey(), tag);
        }
        return text;
    }

    private static ListTag canonicalTextList(final List<Value> values) {
        final var tags = new ArrayList<Tag>(values.size());
        for (final Value value : values) {
            final Tag text = canonicalTextTag(unwrapListElement(value));
            tags.add(text.id() == TAG_COMPOUND ? text : new CompoundTag().put("", text));
        }
        return new ListTag(TAG_COMPOUND, tags);
    }

    private static void validateText(final Value value) {
        if (value.type() == TAG_STRING) {
            return;
        }
        if (value.type() == TAG_LIST) {
            if (value.list().isEmpty()) {
                throw invalid("empty text component list");
            }
            value.list().forEach(element -> validateText(unwrapListElement(element)));
            return;
        }
        final Map<String, Value> fields = value.compound();
        final Value text = fields.get("text");
        if (text == null || text.type() != TAG_STRING) {
            throw invalid("unsupported text component format");
        }
        for (final var entry : fields.entrySet()) {
            final Value field = entry.getValue();
            switch (entry.getKey()) {
                case "text" -> { }
                case "extra" -> {
                    if (field.list().isEmpty()) {
                        throw invalid("empty text component 'extra' list");
                    }
                    field.list().forEach(element -> validateText(unwrapListElement(element)));
                }
                case "bold", "italic", "underlined", "strikethrough", "obfuscated" -> bool(field);
                case "color" -> {
                    if (!field.string().matches("#[0-9A-Fa-f]{6}|black|dark_blue|dark_green|dark_aqua|dark_red"
                            + "|dark_purple|gold|gray|dark_gray|blue|green|aqua|red|light_purple|yellow|white")) {
                        throw invalid("unsupported text color");
                    }
                }
                case "insertion" -> field.string();
                default -> throw invalid("unsupported text field " + entry.getKey());
            }
        }
    }

    private static Value unwrapListElement(final Value value) {
        if (value.type() == TAG_COMPOUND && value.compound().size() == 1) {
            return value.compound().getOrDefault("", value);
        }
        return value;
    }

    private static byte[] loreValue(final DiskNbt nbt, final Value value, final boolean canonicalText) {
        final List<Value> lines = value.list();
        if (lines.size() > 256) {
            throw invalid("too many lore lines");
        }
        final var wire = new ByteArrayOutputStream();
        writeVarInt(wire, lines.size());
        for (final Value line : lines) {
            wire.writeBytes(textValue(nbt, unwrapListElement(line), canonicalText));
        }
        return wire.toByteArray();
    }

    private static byte[] customModelDataValue(final Value value) {
        final var fields = value.compound();
        for (final String key : fields.keySet()) {
            if (!List.of("floats", "flags", "strings", "colors").contains(key)) {
                throw invalid("unknown custom_model_data field " + key);
            }
        }
        final var wire = new ByteArrayOutputStream();
        final List<Value> floats = listOrEmpty(fields, "floats");
        writeVarInt(wire, floats.size());
        for (final Value f : floats) {
            if (f.type() != TAG_FLOAT || !Float.isFinite(Float.intBitsToFloat((int) f.number()))) {
                throw invalid("unsupported custom_model_data float tag");
            }
            writeI32(wire, (int) f.number());
        }
        final List<Value> flags = listOrEmpty(fields, "flags");
        writeVarInt(wire, flags.size());
        for (final Value flag : flags) {
            wire.write(bool(flag) ? 1 : 0);
        }
        final List<Value> strings = listOrEmpty(fields, "strings");
        writeVarInt(wire, strings.size());
        for (final Value s : strings) {
            final String str = s.string();
            if (str.length() > 32767 || !StandardCharsets.UTF_8.newEncoder().canEncode(str)) {
                throw invalid("unencodable custom_model_data string");
            }
            final byte[] bytes = str.getBytes(StandardCharsets.UTF_8);
            writeVarInt(wire, bytes.length);
            wire.writeBytes(bytes);
        }
        final List<Value> colors = listOrEmpty(fields, "colors");
        writeVarInt(wire, colors.size());
        for (final Value color : colors) {
            writeI32(wire, rangedInt(color, Integer.MIN_VALUE, Integer.MAX_VALUE, "color"));
        }
        return wire.toByteArray();
    }

    private static List<Value> listOrEmpty(final Map<String, Value> fields, final String key) {
        final Value value = fields.get(key);
        return value == null ? List.of() : value.list();
    }

    private static void writeI32(final ByteArrayOutputStream wire, final int bits) {
        wire.write(bits >>> 24);
        wire.write(bits >>> 16);
        wire.write(bits >>> 8);
        wire.write(bits);
    }

    private record Value(int type, int start, int end, Object data) {
        @SuppressWarnings("unchecked")
        Map<String, Value> compound() {
            if (type != TAG_COMPOUND) throw invalid("expected TAG_Compound");
            return (Map<String, Value>) data;
        }

        @SuppressWarnings("unchecked")
        List<Value> list() {
            if (type != TAG_LIST && type != TAG_BYTE_ARRAY && type != TAG_INT_ARRAY) {
                throw invalid("expected NBT list");
            }
            return (List<Value>) data;
        }

        long number() {
            return (long) data;
        }

        String string() {
            if (type != TAG_STRING) throw invalid("expected TAG_String");
            return (String) data;
        }
    }

    /** Bounded disk parser retaining exact value spans, even for opaque custom_data. */
    private static final class DiskNbt {
        private final byte[] bytes;
        private final DataInputStream in;
        private long accountedBytes;

        DiskNbt(final byte[] bytes) {
            this.bytes = bytes;
            this.in = new DataInputStream(new ByteArrayInputStream(bytes));
        }

        Map<String, Value> readRoot() {
            try {
                if (in.readUnsignedByte() != TAG_COMPOUND || in.readUnsignedShort() != 0) {
                    throw invalid("expected unnamed disk compound");
                }
                final Map<String, Value> result = readValue(TAG_COMPOUND, 0, true).compound();
                if (in.available() != 0) {
                    throw invalid("trailing NBT bytes");
                }
                return result;
            } catch (final IOException e) {
                throw new IllegalArgumentException("Malformed container stack NBT", e);
            }
        }

        private int position() throws IOException {
            return bytes.length - in.available();
        }

        byte[] networkTag(final Value value) {
            final byte[] result = new byte[1 + value.end() - value.start()];
            result[0] = (byte) value.type();
            System.arraycopy(bytes, value.start(), result, 1, result.length - 1);
            return result;
        }

        private Value readValue(final int type, final int depth, final boolean retain) throws IOException {
            if (depth > MAX_NBT_DEPTH) {
                throw invalid("NBT exceeds the depth limit");
            }
            final int start = position();
            // Charge the vanilla decoder's heap accounting against the whole payload. The
            // disk root adds a small overhead to the individual wire NBT values it contains.
            account(switch (type) {
                case TAG_BYTE -> 9;
                case TAG_SHORT -> 10;
                case TAG_INT, TAG_FLOAT -> 12;
                case TAG_LONG, TAG_DOUBLE -> 16;
                case TAG_STRING, TAG_LIST -> 36;
                case TAG_COMPOUND -> 48;
                case TAG_BYTE_ARRAY, TAG_INT_ARRAY, TAG_LONG_ARRAY -> 24;
                default -> throw invalid("unknown NBT type " + type);
            });
            final Object data = switch (type) {
                case TAG_BYTE -> (long) in.readByte();
                case TAG_SHORT -> (long) in.readShort();
                case TAG_INT, TAG_FLOAT -> (long) in.readInt();
                case TAG_LONG, TAG_DOUBLE -> in.readLong();
                case TAG_STRING -> {
                    final String text = in.readUTF();
                    account(2L * text.length());
                    yield text;
                }
                case TAG_COMPOUND -> readCompound(depth, retain);
                case TAG_LIST -> readList(depth, retain);
                case TAG_BYTE_ARRAY -> readArray(TAG_BYTE, 1, retain);
                case TAG_INT_ARRAY -> readArray(TAG_INT, 4, retain);
                case TAG_LONG_ARRAY -> readArray(TAG_LONG, 8, false);
                default -> throw invalid("unknown NBT type " + type);
            };
            return new Value(type, start, position(), data);
        }

        private void account(final long bytes) {
            accountedBytes += bytes;
            if (accountedBytes > MAX_NBT_BYTES) {
                throw invalid("NBT exceeds the decoder heap quota");
            }
        }

        private Map<String, Value> readCompound(final int depth, final boolean retain) throws IOException {
            final var fields = new LinkedHashMap<String, Value>();
            int childType;
            while ((childType = in.readUnsignedByte()) != TAG_END) {
                final String key = in.readUTF();
                account(64L + 2L * key.length());
                final boolean opaque = depth == 2 && vanillaPath(key).equals("custom_data");
                final Value child = readValue(childType, depth + 1, retain && !opaque);
                if (fields.putIfAbsent(key, retain ? child : SEEN) != null) {
                    throw invalid("duplicate NBT field " + key);
                }
            }
            return fields;
        }

        private static final Value SEEN = new Value(TAG_END, 0, 0, null);

        private int length(final int minimumElementSize) throws IOException {
            final int length = in.readInt();
            if (length < 0 || length > in.available() / minimumElementSize) {
                throw invalid("invalid NBT array or list length");
            }
            return length;
        }

        private List<Value> readList(final int depth, final boolean retain) throws IOException {
            final int childType = in.readUnsignedByte();
            final int length = length(1);
            if (childType > TAG_LONG_ARRAY || (childType == TAG_END && length != 0)) {
                throw invalid("invalid NBT list element type");
            }
            account(4L * length);
            final var values = retain ? new ArrayList<Value>() : null;
            for (int i = 0; i < length; i++) {
                final Value element = readValue(childType, depth + 1, retain);
                if (retain) values.add(element);
            }
            return retain ? values : List.of();
        }

        private List<Value> readArray(final int type, final int width, final boolean retain) throws IOException {
            final int length = length(width);
            account((long) length * width);
            if (!retain) {
                in.skipNBytes((long) length * width);
                return List.of();
            }
            final var values = new ArrayList<Value>();
            for (int i = 0; i < length; i++) {
                final long number = width == 1 ? in.readByte() : in.readInt();
                values.add(new Value(type, 0, 0, number));
            }
            return values;
        }
    }
}
