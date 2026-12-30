package org.astrium.probe;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.function.ToIntFunction;
import java.util.stream.Collectors;
import org.bukkit.Note;
import org.bukkit.inventory.ItemStack;
import org.bukkit.block.BlockFace;
import org.bukkit.block.BlockSupport;
import org.bukkit.block.data.BlockData;
import org.bukkit.block.structure.Mirror;
import org.bukkit.block.structure.StructureRotation;

/** Same public data getters in the reference process and the isolated host plugin. */
public final class BlockDataChecks {
    private BlockDataChecks() {}

    public static String[] toolKeys() {
        var keys = new ArrayList<>(java.util.List.of("air", "apple", "mace", "shears", "trident"));
        for (String material : java.util.List.of("copper", "diamond", "golden", "iron", "netherite", "stone", "wooden")) {
            for (String kind : java.util.List.of("axe", "hoe", "pickaxe", "shovel", "sword")) {
                keys.add(material + "_" + kind);
            }
        }
        return keys.toArray(String[]::new);
    }

    /** The tool rules are keyed by block type. Exercise every tool once for each material. */
    public static String mining(BlockData data, ItemStack[] tools) {
        StringBuilder row = new StringBuilder();
        for (ItemStack tool : tools) {
            if (row.length() != 0) row.append(' ');
            row.append(data.isPreferredTool(tool) ? '1' : '0').append(':')
                    .append(data.getDestroySpeed(tool)).append(':').append(data.getDestroySpeed(tool, true));
        }
        return row.toString();
    }

    private static final BlockFace[] AXIAL = {BlockFace.DOWN, BlockFace.UP, BlockFace.NORTH, BlockFace.SOUTH,
            BlockFace.WEST, BlockFace.EAST};
    private static final BlockSupport[] SUPPORT = {BlockSupport.FULL, BlockSupport.CENTER, BlockSupport.RIGID};

    private static int supportMask(BlockData data) {
        int mask = 0, bit = 1;
        for (BlockFace face : AXIAL) {
            for (BlockSupport support : SUPPORT) {
                if (data.isFaceSturdy(face, support)) mask |= bit;
                bit <<= 1;
            }
        }
        return mask;
    }

    private record Interface(Class<?> type, Method[] reads, Write[] writes) {}

    private record Write(Method write, Method read) {
        private static Write match(Method write, Method[] reads) {
            String name = write.getName().substring(3);
            Class<?>[] args = write.getParameterTypes();
            for (Method read : reads) {
                String getter = read.getName();
                if (args.length != read.getParameterCount() + 1 || read.getReturnType() != args[args.length - 1]
                        || args.length == 2 && args[0] != read.getParameterTypes()[0]) continue;
                if (getter.equals("is" + name) || getter.equals("get" + name) || getter.equals("has" + name)
                        || getter.equals(Character.toLowerCase(name.charAt(0)) + name.substring(1))) {
                    return new Write(write, read);
                }
            }
            throw new IllegalArgumentException("No matching read for " + write);
        }

        private void apply(BlockData from, BlockData to) throws ReflectiveOperationException {
            if (read.getParameterCount() == 0) {
                write.invoke(to, read.invoke(from));
            } else {
                Object index = read.getParameterTypes()[0] == int.class ? 0 : BlockFace.NORTH;
                write.invoke(to, index, read.invoke(from, index));
            }
        }
    }

    private static final ClassValue<Interface> INTERFACE = new ClassValue<>() {
        @Override protected Interface computeValue(Class<?> implementation) {
            var found = new LinkedHashSet<Class<?>>();
            for (var c = implementation; c != null; c = c.getSuperclass()) {
                for (var type : c.getInterfaces()) if (BlockData.class.isAssignableFrom(type)) found.add(type);
            }
            var specific = found.stream().filter(c -> found.stream().noneMatch(
                    other -> other != c && c.isAssignableFrom(other))).toList();
            if (specific.size() != 1) throw new IllegalArgumentException("Ambiguous data type " + implementation);
            var type = specific.getFirst();
            Method[] reads = Arrays.stream(type.getMethods())
                    .filter(m -> m.getDeclaringClass() != BlockData.class && !Modifier.isStatic(m.getModifiers())
                            && m.getReturnType() != void.class)
                    .sorted(Comparator.comparing(Method::getName)).toArray(Method[]::new);
            Write[] writes = Arrays.stream(type.getMethods())
                    .filter(m -> m.getDeclaringClass() != BlockData.class && !Modifier.isStatic(m.getModifiers())
                            && m.getName().startsWith("set") && m.getReturnType() == void.class)
                    .sorted(Comparator.comparing(Method::getName))
                    .map(m -> Write.match(m, reads)).toArray(Write[]::new);
            return new Interface(type, reads, writes);
        }
    };

    public static String type(BlockData value) {
        return INTERFACE.get(value.getClass()).type.getName();
    }

    private static String format(Object value) {
        if (value instanceof Enum<?> item) return item.name();
        if (value instanceof Note note) return String.valueOf(note.getId());
        if (value instanceof Set<?> set) {
            return set.stream().map(BlockDataChecks::format).sorted().collect(Collectors.joining(","));
        }
        return String.valueOf(value);
    }

    public static String properties(BlockData value) throws ReflectiveOperationException {
        StringBuilder out = new StringBuilder();
        for (Method read : INTERFACE.get(value.getClass()).reads) {
            Object actual;
            if (read.getParameterCount() == 0) actual = read.invoke(value);
            else if (read.getParameterTypes()[0] == BlockFace.class) actual = read.invoke(value, BlockFace.NORTH);
            else if (read.getParameterTypes()[0] == int.class) actual = read.invoke(value, 0);
            else throw new IllegalArgumentException("Unexpected getter " + read);
            if (out.length() != 0) out.append(' ');
            out.append(read.getName()).append('=').append(format(actual));
        }
        return out.toString();
    }

    /** Isolate every operation on a clone and capture the resulting wire state, including deprecated aliases. */
    @SuppressWarnings("removal")
    public static String behavior(int id, BlockData data, BlockData defaults, ToIntFunction<BlockData> lookup)
            throws ReflectiveOperationException {
        var row = new StringBuilder().append(id);
        for (var rotation : StructureRotation.values()) {
            if (rotation == StructureRotation.NONE) continue;
            BlockData copy = data.clone();
            copy.rotate(rotation);
            row.append('\t').append(lookup.applyAsInt(copy));
        }
        for (var mirror : Mirror.values()) {
            if (mirror == Mirror.NONE) continue;
            BlockData copy = data.clone();
            copy.mirror(mirror);
            row.append('\t').append(lookup.applyAsInt(copy));
        }
        row.append('\t').append(data.getLightEmission()).append('\t').append(data.isOccluding()).append('\t')
                .append(data.requiresCorrectToolForDrops()).append('\t').append(data.isRandomlyTicked())
                .append('\t').append(data.isReplaceable()).append('\t').append(data.getPistonMoveReaction()).append('\t');
        boolean first = true;
        for (Write writer : INTERFACE.get(data.getClass()).writes) {
            BlockData copy = data.clone();
            writer.apply(defaults, copy);
            if (!first) row.append(' ');
            first = false;
            row.append(writer.write.getName()).append('=').append(lookup.applyAsInt(copy));
        }
        var group = data.getSoundGroup();
        row.append('\t').append(data.getMapColor().asRGB()).append('\t').append(data.getPlacementMaterial().getKey().getKey())
                .append('\t').append(group.getVolume()).append('\t').append(group.getPitch())
                .append('\t').append(group.getBreakSound().key().value())
                .append('\t').append(group.getStepSound().key().value())
                .append('\t').append(group.getPlaceSound().key().value())
                .append('\t').append(group.getHitSound().key().value())
                .append('\t').append(group.getFallSound().key().value())
                .append('\t').append(supportMask(data));
        return row.toString();
    }
}
