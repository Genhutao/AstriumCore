package com.mcchajian.rt.bukkit;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import org.bukkit.Axis;
import org.bukkit.Instrument;
import org.bukkit.Material;
import org.bukkit.Note;
import org.bukkit.block.BlockFace;
import org.bukkit.block.PistonMoveReaction;
import org.bukkit.block.data.BlockData;
import org.bukkit.block.data.Rail;
import org.bukkit.block.structure.Mirror;
import org.bukkit.block.structure.StructureRotation;

import com.mcchajian.rt.NativeBridge;
import com.mcchajian.rt.BlockRegistry;
import com.mcchajian.rt.BlockStateCatalog;
import com.mcchajian.rt.BlockStateTransforms;
import com.mcchajian.rt.command.builtin.BlockStates;

/** A mutable Bukkit snapshot. Only Block.setBlockData or BlockState.update writes a world. */
final class RegistryBlockData implements InvocationHandler {
    private static final Map<Method, String> PROPERTY_NAMES = new ConcurrentHashMap<>();
    private static final BlockFace[] CARDINAL = {BlockFace.DOWN, BlockFace.UP, BlockFace.NORTH,
            BlockFace.SOUTH, BlockFace.WEST, BlockFace.EAST};
    private static final BlockFace[] ROTATION = {BlockFace.SOUTH, BlockFace.SOUTH_SOUTH_WEST,
            BlockFace.SOUTH_WEST, BlockFace.WEST_SOUTH_WEST, BlockFace.WEST, BlockFace.WEST_NORTH_WEST,
            BlockFace.NORTH_WEST, BlockFace.NORTH_NORTH_WEST, BlockFace.NORTH, BlockFace.NORTH_NORTH_EAST,
            BlockFace.NORTH_EAST, BlockFace.EAST_NORTH_EAST, BlockFace.EAST, BlockFace.EAST_SOUTH_EAST,
            BlockFace.SOUTH_EAST, BlockFace.SOUTH_SOUTH_EAST};

    private static final class Traits {
        private static final byte[] TABLE = table();

        private static byte[] table() {
            byte[] result = NativeBridge.blockStateTraits();
            if (result == null || result.length != BlockRegistry.STATE_COUNT) {
                throw new IllegalStateException("Incompatible native block state table");
            }
            return result;
        }
    }

    private final Material material;
    private int state;
    // Non-null only on unmodified parses. An explicit empty property set matches every state of its material.
    private Map<String, String> parsed;

    private RegistryBlockData(int state, Material material, Map<String, String> parsed) {
        this.state = state;
        this.material = material;
        this.parsed = parsed;
    }

    static BlockData snapshot(int state) {
        if (state < 0 || state >= BlockRegistry.STATE_COUNT) state = 0;
        return new RegistryBlockData(state, BlockRegistry.materialOfState(state), null).view();
    }

    static BlockData create(Material material, String properties) {
        if (properties == null) {
            if (material == null || BlockRegistry.blockIndexOfDirect(material) < 0) {
                throw new IllegalArgumentException("Expected a block material");
            }
            return snapshot(BlockRegistry.stateOfMaterial(material));
        }
        if (material != null && !properties.isEmpty() && !properties.startsWith("[")) {
            throw new IllegalArgumentException("Block properties must start with '[' when a material is supplied");
        }
        String token = material == null ? properties : material.getKey() + properties;
        BlockStates.Resolved found = BlockStates.resolve(token);
        if (found.material == null || (material != null && found.material != material)) {
            throw new IllegalArgumentException("Expected an identifiable Bukkit block: " + token);
        }
        return new RegistryBlockData(found.state, found.material, found.requestedProps).view();
    }

    private BlockData view() {
        return (BlockData) Proxy.newProxyInstance(BlockData.class.getClassLoader(),
                BlockDataTypes.interfaces(material), this);
    }

    private static RegistryBlockData own(Object value) {
        return value != null && Proxy.isProxyClass(value.getClass())
                && Proxy.getInvocationHandler(value) instanceof RegistryBlockData data ? data : null;
    }

    static int stateOf(BlockData data) {
        RegistryBlockData local = own(data);
        return local == null ? BlockRegistry.stateOfMaterial(BukkitBridge.materialOfData(data)) : local.state;
    }

    private BlockStateCatalog.Definition definition() {
        return BlockStateCatalog.definition(BlockRegistry.blockOfState(state));
    }

    private String value(String key) {
        String result = definition().properties(state).get(key);
        if (result == null) throw new IllegalArgumentException(material + " has no property " + key);
        return result;
    }

    private void put(String name, String text) {
        state = definition().with(state, Map.of(name, text));
        parsed = null;
    }

    private String asString(boolean hideUnspecified) {
        String text = BlockStateCatalog.canonical(state);
        if (!hideUnspecified || parsed == null || text.indexOf('[') < 0) return text;
        var result = new StringBuilder(text.substring(0, text.indexOf('[')));
        if (parsed.isEmpty()) return result.toString();
        char separator = '[';
        for (var entry : definition().properties(state).entrySet()) {
            if (!parsed.containsKey(entry.getKey())) continue;
            result.append(separator).append(entry.getKey()).append('=').append(parsed.get(entry.getKey()));
            separator = ',';
        }
        return result.append(']').toString();
    }

    // copyTo changes the live values, but an unmodified parse retains its original selection and text.
    private Map<String, String> selectedValues() {
        var values = definition().properties(state);
        Map<String, String> selected = null;
        for (var entry : parsed.entrySet()) {
            String current = values.get(entry.getKey());
            if (!entry.getValue().equals(current)) {
                if (selected == null) selected = new LinkedHashMap<>(parsed);
                selected.put(entry.getKey(), current);
            }
        }
        return selected == null ? parsed : selected;
    }

    private BlockData merge(Object value) {
        RegistryBlockData other = own(value);
        if (other == null || material != other.material || other.parsed == null) {
            throw new IllegalArgumentException("Merge requires an unmodified parse of the same material");
        }
        return snapshot(definition().with(state, other.selectedValues()));
    }

    private void copyTo(Object target) {
        RegistryBlockData other = own(target);
        if (other == null) throw new IllegalArgumentException("Expected a runtime block data target");
        if (material == other.material) {
            other.state = state;
            return;
        }
        var source = definition();
        var destination = other.definition();
        var current = destination.properties(other.state);
        Map<String, String> updates = null;
        for (var entry : source.properties(state).entrySet()) {
            String key = entry.getKey();
            String previous = current.get(key);
            // Matching an individual value loses type information, e.g. 4-way and 6-way facing.
            if (previous != null && !entry.getValue().equals(previous)
                    && source.choices(key).equals(destination.choices(key))) {
                if (updates == null) updates = new LinkedHashMap<>();
                updates.put(key, entry.getValue());
            }
        }
        if (updates != null) other.state = destination.with(other.state, updates);
    }

    @Override public Object invoke(Object proxy, Method method, Object[] args) {
        String name = method.getName();
        switch (name) {
            case "getMaterial": return material;
            case "isPreferredTool":
                if (args[0] == null) throw new IllegalArgumentException("Tool is required");
                return BlockMining.preferred(material, (org.bukkit.inventory.ItemStack) args[0]);
            case "getDestroySpeed":
                return BlockMining.destroySpeed(material, (org.bukkit.inventory.ItemStack) args[0],
                        args.length == 2 && (boolean) args[1]);
            case "isSupported": return BlockPlacementSupport.supported(state, args[0]);
            case "isFaceSturdy":
                return BlockDataFaces.sturdy(state, (BlockFace) args[0], (org.bukkit.block.BlockSupport) args[1]);
            case "getCollisionShape":
                return org.bukkit.block.BlockBehavior.collisionShape(state, (org.bukkit.Location) args[0]);
            case "getLightEmission": return Traits.TABLE[state] & 15;
            case "isReplaceable": return org.bukkit.block.BlockBehavior.isReplaceable(state);
            case "isOccluding": return BlockDataFlags.isOccluding(material);
            case "getMapColor": return org.bukkit.Color.fromRGB(BlockDataMetadata.mapColor(material, state));
            case "getPlacementMaterial": return BlockDataMetadata.placement(material);
            case "getSoundGroup": return BlockDataMetadata.sound(material, state);
            case "requiresCorrectToolForDrops": return (BlockDataFlags.of(material) & BlockDataFlags.REQUIRES_TOOL) != 0;
            case "isRandomlyTicked": return BlockDataFlags.randomlyTicked(material, state);
            case "getPistonMoveReaction": {
                int flags = BlockDataFlags.of(material);
                if ((flags & BlockDataFlags.PISTON_BLOCK) != 0) return PistonMoveReaction.BLOCK;
                if ((flags & BlockDataFlags.PISTON_BREAK) != 0) return PistonMoveReaction.BREAK;
                if ((flags & BlockDataFlags.PISTON_PUSH_ONLY) != 0) return PistonMoveReaction.PUSH_ONLY;
                return PistonMoveReaction.MOVE;
            }
            case "clone": return new RegistryBlockData(state, material, parsed).view();
            case "getAsString": return asString(args != null && (boolean) args[0]);
            case "hashCode": return state;
            case "toString": return "McBlockData{" + material + ", state=" + state + "}";
            case "equals": {
                RegistryBlockData other = own(args[0]);
                return other != null && state == other.state;
            }
            case "matches": {
                RegistryBlockData other = own(args[0]);
                return other != null && material == other.material && (state == other.state
                        || other.parsed != null && definition().matches(state, other.selectedValues()));
            }
            case "merge": return merge(args[0]);
            case "copyTo": copyTo(args[0]); return null;
            case "createBlockState": return new McBlockState(null, 0, 0, 0, state);
            case "rotate":
                if (!(args[0] instanceof StructureRotation rotation)) throw new IllegalArgumentException("Missing rotation");
                state = BlockStateTransforms.transform(state, rotation.ordinal(), 0);
                parsed = null;
                return null;
            case "mirror":
                if (!(args[0] instanceof Mirror mirror)) throw new IllegalArgumentException("Missing mirror");
                state = BlockStateTransforms.transform(state, 0, mirror.ordinal());
                parsed = null;
                return null;
            default:
                if (method.getDeclaringClass() == BlockData.class) {
                    throw new UnsupportedOperationException("Not implemented: BlockData." + name);
                }
                return property(method, args);
        }
    }

    /** Dispatch extended Bukkit interfaces through the actual state domains, including per-material ranges. */
    private Object property(Method method, Object[] args) {
        String name = method.getName();
        switch (name) {
            case "getAxes": return choices(Axis.class, "axis");
            case "getShapes": return choices(Rail.Shape.class, "shape");
            case "getVerticalDirections": return choices(BlockFace.class, "vertical_direction");
            case "getAllowedFaces": return faces(true);
            case "getFaces": return definition().choices("facing").isEmpty()
                    ? faces(false) : choices(BlockFace.class, "facing");
            case "hasFace": return Boolean.parseBoolean(value(face(args[0])));
            case "getHeight": return read(face(args[0]), method.getReturnType());
            case "setHeight": write(face(args[0]), args[1]); return null;
            case "getFace":
                if (args != null) return read(face(args[0]), method.getReturnType());
                break;
            case "setFace":
                if (args.length == 2) { write(face(args[0]), args[1]); return null; }
                break;
            case "getBottles": return occupied(true);
            case "getOccupiedSlots": return occupied(false);
            case "getMaximumBottles": return 3;
            case "getMaximumOccupiedSlots": return 6;
            case "hasBottle": return Boolean.parseBoolean(value(indexed(true, (int) args[0])));
            case "isSlotOccupied": return Boolean.parseBoolean(value(indexed(false, (int) args[0])));
            case "setBottle": write(indexed(true, (int) args[0]), args[1]); return null;
            case "setSlotOccupied": write(indexed(false, (int) args[0]), args[1]); return null;
            case "getRotation": return ROTATION[Integer.parseInt(value("rotation"))];
            case "setRotation": put("rotation", Integer.toString(rotation(args[0]))); return null;
            case "isActive": return !"uprooted".equals(value("creaking_heart_state"));
            case "setActive":
                put("creaking_heart_state", (boolean) args[0] ? "awake" : "uprooted");
                return null;
            default: break;
        }
        String key = PROPERTY_NAMES.computeIfAbsent(method, RegistryBlockData::key);
        if (name.startsWith("getMaximum") || name.startsWith("getMinimum")) {
            boolean minimum = name.startsWith("getMinimum");
            int limit = minimum ? Integer.MAX_VALUE : Integer.MIN_VALUE;
            var choices = definition().choices(key);
            if (choices.isEmpty()) throw new IllegalArgumentException("No range for " + key);
            for (String option : choices) {
                int number = Integer.parseInt(option);
                limit = minimum ? Math.min(number, limit) : Math.max(number, limit);
            }
            return limit;
        }
        if (name.startsWith("set")) {
            write(key, args[0]);
            return null;
        }
        return read(key, method.getReturnType());
    }

    private static String key(Method method) {
        String name = method.getName();
        return switch (name) {
            case "getAttachedFace", "setAttachedFace" -> "face";
            case "hasRecord" -> "has_record";
            case "hasBook" -> "has_book";
            case "getPhase", "setPhase" -> "sculk_sensor_phase";
            case "getTrialSpawnerState", "setTrialSpawnerState" ->
                    method.getDeclaringClass() == org.bukkit.block.data.type.Vault.class
                            ? "vault_state" : "trial_spawner_state";
            default -> {
                int start = name.startsWith("getMaximum") || name.startsWith("getMinimum") ? 10
                        : name.startsWith("is") ? 2 : 3;
                StringBuilder key = new StringBuilder();
                for (int i = start; i < name.length(); ++i) {
                    char c = name.charAt(i);
                    if (i > start && Character.isUpperCase(c)) key.append('_');
                    key.append(Character.toLowerCase(c));
                }
                yield key.toString();
            }
        };
    }

    private static int rotation(Object value) {
        for (int i = 0; i < ROTATION.length; ++i) if (ROTATION[i] == value) return i;
        throw new IllegalArgumentException("Expected a horizontal rotation");
    }

    private static String indexed(boolean bottle, int index) {
        if (index < 0 || index >= (bottle ? 3 : 6)) throw new IllegalArgumentException("Invalid slot " + index);
        return bottle ? "has_bottle_" + index : "slot_" + index + "_occupied";
    }

    private Set<Integer> occupied(boolean bottle) {
        Set<Integer> result = new LinkedHashSet<>();
        for (int i = 0; i < (bottle ? 3 : 6); ++i) {
            if (Boolean.parseBoolean(value(indexed(bottle, i)))) result.add(i);
        }
        return result;
    }

    private static String face(Object value) {
        if (!(value instanceof BlockFace direction)) throw new IllegalArgumentException("Expected a block face");
        return direction.name().toLowerCase(Locale.ROOT);
    }

    private Set<BlockFace> faces(boolean allowed) {
        var result = EnumSet.noneOf(BlockFace.class);
        var props = definition().properties(state);
        for (BlockFace direction : CARDINAL) {
            String option = props.get(face(direction));
            if (option != null && (allowed || Boolean.parseBoolean(option))) result.add(direction);
        }
        return result;
    }

    private <E extends Enum<E>> Set<E> choices(Class<E> type, String key) {
        var result = EnumSet.noneOf(type);
        for (String choice : definition().choices(key)) result.add(Enum.valueOf(type, choice.toUpperCase(Locale.ROOT)));
        return result;
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    private Object read(String key, Class<?> type) {
        String raw = value(key);
        if (type == int.class) return Integer.parseInt(raw);
        if (type == boolean.class) return Boolean.parseBoolean(raw);
        if (type == Note.class) return new Note(Integer.parseInt(raw));
        if (type == Instrument.class) {
            raw = switch (raw) {
                case "harp" -> "piano";
                case "basedrum" -> "bass_drum";
                case "snare" -> "snare_drum";
                case "hat" -> "sticks";
                case "bass" -> "bass_guitar";
                default -> raw;
            };
        }
        if (key.equals("half")) {
            if (raw.equals("upper")) raw = "top";
            else if (raw.equals("lower")) raw = "bottom";
        }
        if (type.isEnum()) return Enum.valueOf((Class) type, raw.toUpperCase(Locale.ROOT));
        throw new UnsupportedOperationException("Unsupported property type " + type);
    }

    private void write(String key, Object option) {
        if (option == null) throw new IllegalArgumentException("Null block data " + key);
        String raw;
        if (option instanceof Note note) raw = Byte.toString(note.getId());
        else if (option instanceof Instrument instrument) {
            raw = switch (instrument) {
                case PIANO -> "harp";
                case BASS_DRUM -> "basedrum";
                case SNARE_DRUM -> "snare";
                case STICKS -> "hat";
                case BASS_GUITAR -> "bass";
                default -> instrument.name().toLowerCase(Locale.ROOT);
            };
        } else if (option instanceof Enum<?> constant) raw = constant.name().toLowerCase(Locale.ROOT);
        else if (option instanceof Integer || option instanceof Boolean) raw = option.toString();
        else throw new IllegalArgumentException("Invalid property value " + option);
        if (key.equals("half") && definition().choices(key).contains("upper")) {
            if (raw.equals("top")) raw = "upper";
            else if (raw.equals("bottom")) raw = "lower";
        }
        put(key, raw);
    }
}
