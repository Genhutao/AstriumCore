package com.mcchajian.rt.command.builtin;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;
import java.util.zip.GZIPInputStream;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.command.CommandSender;

import com.mcchajian.rt.BlockStateTransforms;
import com.mcchajian.rt.inventory.Nbt;

/**
 * Loads enabled data packs and loaded mod resources for template, jigsaw, structure and
 * configured-feature placement. A single dimension-scoped edit plan includes every
 * selected piece. Strict template mode rejects unresolved palette states and any
 * property fallback. Unsupported block-entity data and entities are reported to the sender.
 */
public final class PlaceCommand implements BuiltinCommand {

    private static final int MAX_BLOCKS = 20000;
    private static final int MAX_PALETTE = 4096;

    @Override
    public String name() {
        return "place";
    }

    @Override
    public String permission() {
        return "minecraft.command.place";
    }

    @Override
    public List<String> aliases() {
        return List.of();
    }

    @Override
    public String usage() {
        return "/place <template <id> [pos] [rotation] [mirror] [integrity] [seed] [strict]"
                + "|jigsaw <pool> <target> <max_depth> [pos]|structure <id> [pos]"
                + "|feature <id> [pos]>";
    }

    @Override
    public String description() {
        return "结构放置（template：数据包+模组 jar 模板；jigsaw/structure：模组 jar 模板池与"
                + "拼图结构 JSON 真实装配；feature：数据包、模组与内置地物）";
    }

    // ==================================================================
    //  模板加载
    // ==================================================================

    private static final class PaletteEntry {
        final String name;
        final Map<String, String> props;

        PaletteEntry(final String name, final Map<String, String> props) {
            this.name = name;
            this.props = props;
        }
    }

    private static final class BlockEntry {
        final int x;
        final int y;
        final int z;
        final int state;
        final Nbt.CompoundTag nbt;

        BlockEntry(final int x, final int y, final int z, final int state,
                   final Nbt.CompoundTag nbt) {
            this.x = x;
            this.y = y;
            this.z = z;
            this.state = state;
            this.nbt = nbt;
        }
    }

    /** 模板里的 minecraft:jigsaw 方块（第 37 轮拼图装配）。 */
    private static final class Jigsaw {
        final int x;
        final int y;
        final int z;
        final int front;   // DIR_*
        final int top;     // DIR_*
        final String pool;
        final String target;
        final String name;
        final String finalState;
        final String joint;

        Jigsaw(final int x, final int y, final int z, final int front, final int top,
               final String pool, final String target, final String name,
               final String finalState, final String joint) {
            this.x = x;
            this.y = y;
            this.z = z;
            this.front = front;
            this.top = top;
            this.pool = pool;
            this.target = target;
            this.name = name;
            this.finalState = finalState;
            this.joint = joint;
        }
    }

    private static final class Template {
        String id;
        int sx;
        int sy;
        int sz;
        final List<PaletteEntry> palette = new ArrayList<PaletteEntry>();
        final List<BlockEntry> blocks = new ArrayList<BlockEntry>();
        final List<Jigsaw> jigsaws = new ArrayList<Jigsaw>();
        int entities;
        int solidBlocks;
    }

    private static final int TEMPLATE_BYTES = 4 * 1024 * 1024;

    /** One budget and one cache per invocation. Failures never fall through to a lower-priority pack. */
    private static final class Resources {
        final CommandResources files = new CommandResources();
        final Nbt.BoundedReader nbt = new Nbt.BoundedReader(TEMPLATE_BYTES, 64, 262144, 524288);
        final Random random;
        final CommandJson json = new CommandJson("Structure", files);
        final Map<String, Template> templates = new HashMap<>();
        final Map<String, Pool> pools = new HashMap<>();
        int bytes = 12 * 1024 * 1024;
        int lookups = 128;
        int matchChecks = 131072;

        Resources() { this(ThreadLocalRandom.current()); }

        Resources(Random random) { this.random = random; }

        private void lookup() {
            if (--lookups < 0) throw new IllegalArgumentException("Structure resource limit exceeded");
        }

        void charge(int operations) {
            if ((matchChecks -= operations) < 0) {
                throw new IllegalArgumentException("Jigsaw search limit exceeded");
            }
        }

        Pool pool(String id) {
            if (!pools.containsKey(id)) {
                lookup();
                pools.put(id, loadPool(json, id));
            }
            return pools.get(id);
        }

        Template template(String id) {
            if (!templates.containsKey(id)) {
                lookup();
                try {
                    byte[] raw = files.source("template", id, TEMPLATE_BYTES, "Template");
                    if (raw != null) {
                        int limit = Math.min(bytes, TEMPLATE_BYTES);
                        if (raw.length >= 2 && (raw[0] & 255) == 0x1f && (raw[1] & 255) == 0x8b) {
                            try (InputStream in = new GZIPInputStream(new ByteArrayInputStream(raw))) {
                                raw = CommandResources.limited(in, limit, "Template");
                            }
                        }
                        if (raw.length > limit) throw new IllegalArgumentException("Template resource size limit exceeded");
                        bytes -= raw.length;
                    }
                    templates.put(id, raw == null ? null : parseTemplate(id, raw, nbt, random));
                } catch (IOException | IllegalArgumentException bad) {
                    throw new IllegalArgumentException("Failed to load template \"" + id + "\": "
                            + bad.getMessage(), bad);
                }
            }
            return templates.get(id);
        }
    }

    private static int listInt(final Nbt.Tag list, final int index, final String what) {
        if (list instanceof Nbt.ListTag) {
            final List<Nbt.Tag> values = ((Nbt.ListTag) list).values();
            if (index < values.size() && values.get(index) instanceof Nbt.IntTag) {
                return ((Nbt.IntTag) values.get(index)).value();
            }
        }
        if (list instanceof Nbt.IntArrayTag) {
            final int[] arr = ((Nbt.IntArrayTag) list).value();
            if (index < arr.length) {
                return arr[index];
            }
        }
        throw new IllegalArgumentException("template: invalid " + what + "[" + index + "]");
    }

    private static int listSize(final Nbt.Tag list) {
        if (list instanceof Nbt.ListTag) {
            return ((Nbt.ListTag) list).values().size();
        }
        if (list instanceof Nbt.IntArrayTag) {
            return ((Nbt.IntArrayTag) list).value().length;
        }
        return 0;
    }

    private static String str(final Nbt.Tag tag, final String what) {
        if (tag instanceof Nbt.StringTag) {
            return ((Nbt.StringTag) tag).value();
        }
        throw new IllegalArgumentException("template: expected string for " + what);
    }

    private static void readPalettes(final Nbt.CompoundTag root, final Template template, final Random random) {
        final Nbt.Tag single = root.get("palette");
        final Nbt.Tag alternatives = root.get("palettes");
        if (single != null && alternatives != null) {
            throw new IllegalArgumentException("template cannot declare both palette and palettes");
        }
        final List<Nbt.Tag> tables;
        if (single != null) {
            tables = List.of(single);
        } else if (alternatives instanceof Nbt.ListTag list && !list.values().isEmpty()
                && list.values().size() <= 64) {
            tables = list.values();
        } else {
            throw new IllegalArgumentException("template has no valid palette");
        }
        final int chosen = tables.size() == 1 ? 0 : random.nextInt(tables.size());
        int width = -1;
        for (int i = 0; i < tables.size(); i++) {
            if (!(tables.get(i) instanceof Nbt.ListTag entries) || entries.values().isEmpty()
                    || entries.values().size() > MAX_PALETTE) {
                throw new IllegalArgumentException("template palette size out of range");
            }
            if (width >= 0 && width != entries.values().size()) {
                throw new IllegalArgumentException("template palettes have different sizes");
            }
            width = entries.values().size();
            // Validate every layout, even if this seed would hide the malformed entry.
            // Only the selected table is materialized.
            for (Nbt.Tag raw : entries.values()) {
                if (!(raw instanceof Nbt.CompoundTag entry)) {
                    throw new IllegalArgumentException("template palette entry is not a compound");
                }
                final String name = str(entry.get("Name"), "palette Name");
                final Nbt.Tag properties = entry.get("Properties");
                Map<String, String> props = Map.of();
                if (properties != null) {
                    if (!(properties instanceof Nbt.CompoundTag fields)) {
                        throw new IllegalArgumentException("template palette Properties is not a compound");
                    }
                    if (i == chosen) props = new LinkedHashMap<>();
                    for (var field : fields.entries().entrySet()) {
                        if (!(field.getValue() instanceof Nbt.StringTag value)) {
                            throw new IllegalArgumentException("template palette property must be a string");
                        }
                        if (i == chosen) props.put(field.getKey(), value.value());
                    }
                }
                if (i == chosen) template.palette.add(new PaletteEntry(name, props));
            }
        }
    }

    private static Template parseTemplate(final String id, final byte[] raw,
                                          final Nbt.BoundedReader nbt, final Random random) {
        Nbt.Tag rootTag;
        try {
            rootTag = nbt.read(raw, true);
        } catch (final IllegalArgumentException namedFailed) {
            // Some generated packs contain an unnamed network-format root.
            rootTag = nbt.read(raw, false);
        }
        if (!(rootTag instanceof Nbt.CompoundTag)) {
            throw new IllegalArgumentException("template root is not a compound");
        }
        final Nbt.CompoundTag root = (Nbt.CompoundTag) rootTag;
        final Template t = new Template();
        t.id = id;
        final Nbt.Tag size = root.get("size");
        if (size == null || listSize(size) != 3) {
            throw new IllegalArgumentException("template has no size");
        }
        t.sx = listInt(size, 0, "size");
        t.sy = listInt(size, 1, "size");
        t.sz = listInt(size, 2, "size");
        if (t.sx <= 0 || t.sy <= 0 || t.sz <= 0 || t.sx > 512 || t.sy > 512 || t.sz > 512) {
            throw new IllegalArgumentException("template size out of range: " + t.sx + "x" + t.sy
                    + "x" + t.sz);
        }
        readPalettes(root, t, random);
        final Nbt.Tag entitiesTag = root.get("entities");
        if (entitiesTag != null && !(entitiesTag instanceof Nbt.ListTag)) {
            throw new IllegalArgumentException("template entities is not a list");
        }
        if (entitiesTag instanceof Nbt.ListTag) {
            t.entities = ((Nbt.ListTag) entitiesTag).values().size();
        }
        final Nbt.Tag blocksTag = root.get("blocks");
        if (!(blocksTag instanceof Nbt.ListTag blocks) || blocks.values().isEmpty()) {
            throw new IllegalArgumentException("template has no blocks");
        }
        final Set<Integer> occupied = new HashSet<>();
        for (final Nbt.Tag bt : blocks.values()) {
            if (!(bt instanceof Nbt.CompoundTag)) {
                throw new IllegalArgumentException("template block entry is not a compound");
            }
            final Nbt.CompoundTag bc = (Nbt.CompoundTag) bt;
            final Nbt.Tag pos = bc.get("pos");
            if (pos == null || listSize(pos) != 3) {
                throw new IllegalArgumentException("template block has no pos");
            }
            final int x = listInt(pos, 0, "pos");
            final int y = listInt(pos, 1, "pos");
            final int z = listInt(pos, 2, "pos");
            if (x < 0 || y < 0 || z < 0 || x >= t.sx || y >= t.sy || z >= t.sz) {
                throw new IllegalArgumentException("template block pos outside size: "
                        + x + "," + y + "," + z);
            }
            if (!occupied.add((y * t.sz + z) * t.sx + x)) {
                throw new IllegalArgumentException("duplicate template block position");
            }
            final Nbt.Tag stateTag = bc.get("state");
            if (!(stateTag instanceof Nbt.IntTag)) {
                throw new IllegalArgumentException("template block has no int state");
            }
            final int state = ((Nbt.IntTag) stateTag).value();
            if (state < 0 || state >= t.palette.size()) {
                throw new IllegalArgumentException("template block state index out of range: "
                        + state);
            }
            if (t.blocks.size() >= MAX_BLOCKS) {
                throw new IllegalArgumentException("template has too many blocks (max "
                        + MAX_BLOCKS + ")");
            }
            final Nbt.Tag nbtTag = bc.get("nbt");
            if (nbtTag != null && !(nbtTag instanceof Nbt.CompoundTag)) {
                throw new IllegalArgumentException("template block nbt is not a compound");
            }
            final Nbt.CompoundTag blockNbt =
                    (nbtTag instanceof Nbt.CompoundTag) ? (Nbt.CompoundTag) nbtTag : null;
            t.blocks.add(new BlockEntry(x, y, z, state, blockNbt));
        }
        // 拼图方块目录（第 37 轮）：minecraft:jigsaw 的 palette orientation 决定 front/top，
        // block entity NBT 提供 pool/target/name/final_state/joint。
        for (final BlockEntry b : t.blocks) {
            final PaletteEntry pe = t.palette.get(b.state);
            if (pe == null || b.nbt == null) {
                continue;
            }
            if (!"minecraft:jigsaw".equals(pe.name) && !"jigsaw".equals(pe.name)) {
                continue;
            }
            final String orient = pe.props.getOrDefault("orientation", "north_up");
            final String[] parts = orient.toLowerCase(Locale.ROOT).split("_", 2);
            final int front = parts.length > 0 ? dirOf(parts[0]) : -1;
            final int top = parts.length > 1 ? dirOf(parts[1]) : -1;
            if (front < 0 || top < 0) {
                continue;
            }
            t.jigsaws.add(new Jigsaw(b.x, b.y, b.z, front, top,
                    templateNbtStr(b.nbt, "pool", "minecraft:empty"),
                    templateNbtStr(b.nbt, "target", "minecraft:empty"),
                    templateNbtStr(b.nbt, "name", "minecraft:empty"),
                    templateNbtStr(b.nbt, "final_state", "minecraft:air"),
                    templateNbtStr(b.nbt, "joint", "aligned")));
        }
        t.solidBlocks = countSolidBlocks(t);
        return t;
    }

    private static String templateNbtStr(final Nbt.CompoundTag nbt, final String key,
                                         final String fallback) {
        final Nbt.Tag tag = nbt.get(key);
        if (tag instanceof Nbt.StringTag) {
            return ((Nbt.StringTag) tag).value();
        }
        return fallback;
    }

    // ==================================================================
    //  坐标 / 旋转 / 镜像
    // ==================================================================

    private static final int ROT_NONE = 0;
    private static final int ROT_CW90 = 1;
    private static final int ROT_180 = 2;
    private static final int ROT_CCW90 = 3;
    private static final int MIRROR_NONE = 0;
    private static final int MIRROR_LEFT_RIGHT = 1;
    private static final int MIRROR_FRONT_BACK = 2;

    /** 旋转/镜像后的尺寸（x/z 可能交换）。 */
    private static int[] transformedSize(final Template t, final int rotation, final int mirror) {
        if (rotation == ROT_CW90 || rotation == ROT_CCW90) {
            return new int[] {t.sz, t.sy, t.sx};
        }
        return new int[] {t.sx, t.sy, t.sz};
    }

    /** 模板局部坐标 → 旋转/镜像后坐标（先镜像后旋转，绕模板原点/包围盒归一化）。 */
    private static int[] transformPos(final Template t, final int x, final int y, final int z,
                                      final int rotation, final int mirror) {
        int mx = x;
        int mz = z;
        if (mirror == MIRROR_LEFT_RIGHT) {
            mz = t.sz - 1 - z;
        } else if (mirror == MIRROR_FRONT_BACK) {
            mx = t.sx - 1 - x;
        }
        switch (rotation) {
            case ROT_CW90:
                return new int[] {t.sz - 1 - mz, y, mx};
            case ROT_180:
                return new int[] {t.sx - 1 - mx, y, t.sz - 1 - mz};
            case ROT_CCW90:
                return new int[] {mz, y, t.sx - 1 - mx};
            default:
                return new int[] {mx, y, mz};
        }
    }

    private static int orientedPalette(BlockStates.Resolved entry, int rotation, int mirror) {
        if (entry.material == null) return entry.state;
        return BlockStateTransforms.transform(entry.state, rotation, mirror);
    }

    private static String paletteToken(final PaletteEntry entry, final int rotation,
                                       final int mirror) {
        // Apply vanilla transforms to the fully resolved state, including
        // any default orientation omitted from a hand-written template.
        boolean custom = entry.name.indexOf(':') >= 0 && !entry.name.startsWith("minecraft:");
        final Map<String, String> props = custom
                ? BlockStateTransforms.properties(entry.name, entry.props, rotation, mirror) : entry.props;
        if (props.isEmpty()) {
            return entry.name;
        }
        final StringBuilder sb = new StringBuilder(entry.name).append('[');
        boolean first = true;
        for (final Map.Entry<String, String> e : props.entrySet()) {
            if (!first) {
                sb.append(',');
            }
            first = false;
            sb.append(e.getKey()).append('=').append(e.getValue());
        }
        return sb.append(']').toString();
    }

    // ==================================================================
    //  template 分支
    // ==================================================================

    private static String normalizeId(final String raw) {
        if (raw == null || raw.isEmpty()) {
            return null;
        }
        try {
            return CommandResources.id(raw.trim().toLowerCase(Locale.ROOT), "structure");
        } catch (IllegalArgumentException invalid) {
            return null;
        }
    }

    private boolean template(final CommandSender sender, final String[] args) {
        // args: [0]=template [1]=id [2..4]=pos [5]=rotation [6]=mirror [7]=integrity
        //       [8]=seed [9]=strict
        if (args.length != 2 && (args.length < 5 || args.length > 10)) {
            return CommandSupport.usage(sender, this);
        }
        final String norm = normalizeId(args[1]);
        if (norm == null) {
            return CommandSupport.error(sender, "There is no template with id \"" + args[1] + "\"");
        }
        final int[] pos = resolvePos(sender, args, 2);
        final int originX = pos[0], originY = pos[1], originZ = pos[2];
        int rotation = ROT_NONE;
        if (args.length >= 6) {
            switch (CommandSupport.lower(args[5])) {
                case "none": rotation = ROT_NONE; break;
                case "clockwise_90": rotation = ROT_CW90; break;
                case "180": rotation = ROT_180; break;
                case "counterclockwise_90": rotation = ROT_CCW90; break;
                default:
                    return CommandSupport.error(sender, "Invalid rotation: " + args[5]
                            + " (expected none, clockwise_90, 180, or counterclockwise_90)");
            }
        }
        int mirror = MIRROR_NONE;
        if (args.length >= 7) {
            switch (CommandSupport.lower(args[6])) {
                case "none": mirror = MIRROR_NONE; break;
                case "left_right": mirror = MIRROR_LEFT_RIGHT; break;
                case "front_back": mirror = MIRROR_FRONT_BACK; break;
                default:
                    return CommandSupport.error(sender, "Invalid mirror: " + args[6]
                            + " (expected none, left_right, or front_back)");
            }
        }
        float integrity = 1.0f;
        if (args.length >= 8) {
            final Double parsed = CommandSupport.parseDouble(args[7]);
            if (parsed == null || !Double.isFinite(parsed.doubleValue())
                    || parsed.doubleValue() < 0.0d || parsed.doubleValue() > 1.0d) {
                return CommandSupport.error(sender, "Invalid integrity: " + args[7]
                        + " (expected 0.0..1.0)");
            }
            integrity = parsed.floatValue();
        }
        long seed = 0L;
        if (args.length >= 9) {
            try {
                seed = Long.parseLong(args[8]);
            } catch (final NumberFormatException ex) {
                return CommandSupport.error(sender, "Invalid seed: " + args[8]);
            }
        }
        boolean strict = false;
        if (args.length == 10) {
            if (!"strict".equalsIgnoreCase(args[9])) {
                return CommandSupport.usage(sender, this);
            }
            strict = true;
        } else if (args.length == 9) {
            // strict 只能跟在 seed 之后；没有额外 token。
        }
        final World world = CommandSupport.world(sender);
        if (world == null) {
            return CommandSupport.error(sender, "No world is available.");
        }
        final Random random = new Random(seed);
        final Template t = new Resources(random).template(norm);
        if (t == null) {
            return CommandSupport.error(sender, "There is no template with id \"" + norm + "\"");
        }
        final CommandBlocks.Sparse edits =
                new CommandBlocks.Sparse(world, ExecuteCommand.commandDimension(sender), "Template");
        final int[] size = transformedSize(t, rotation, mirror);
        edits.validateBox(originX, originY, originZ, size[0], size[1], size[2]);
        // palette 预解析（strict 时先全量校验，失败则不写任何方块）。
        final int[] resolvedStates = new int[t.palette.size()];
        final String[] invalidPalette = new String[1];
        int paletteFallbacks = 0;
        for (int i = 0; i < t.palette.size(); i++) {
            final PaletteEntry pe = t.palette.get(i);
            final String token = paletteToken(pe, rotation, mirror);
            int state = -1;
            int origin = -1;
            try {
                final BlockStates.Resolved r = BlockStates.resolve(token);
                state = orientedPalette(r, rotation, mirror);
                origin = 0;
            } catch (final BlockStates.BlockStateException exactFailed) {
                if (!strict && !pe.props.isEmpty() && !token.equals(pe.name)) {
                    try {
                        final BlockStates.Resolved r = BlockStates.resolve(pe.name);
                        state = orientedPalette(r, rotation, mirror);
                        origin = 1;
                    } catch (final BlockStates.BlockStateException baseFailed) {
                        state = -1;
                    }
                }
            }
            resolvedStates[i] = state;
            if (origin == 1) {
                paletteFallbacks++;
            }
            if (state < 0 && invalidPalette[0] == null) {
                invalidPalette[0] = pe.name + (pe.props.isEmpty() ? "" : " [properties]");
            }
        }
        if (strict && invalidPalette[0] != null) {
            return CommandSupport.error(sender, "Failed to place template");
        }
        final Random rnd = integrity < 1.0f ? random : null;
        int skippedUnknown = 0;
        int skippedIntegrity = 0;
        int nbtIgnored = 0;
        for (final BlockEntry b : t.blocks) {
            final int[] local = transformPos(t, b.x, b.y, b.z, rotation, mirror);
            final int wx = originX + local[0];
            final int wy = originY + local[1];
            final int wz = originZ + local[2];
            if (rnd != null && rnd.nextFloat() >= integrity) {
                skippedIntegrity++;
                continue;
            }
            final int state = resolvedStates[b.state];
            if (state < 0) {
                skippedUnknown++;
                continue;
            }
            final byte[] payload = ContainerItems.templateData(t.palette.get(b.state).name, b.nbt);
            if (b.nbt != null && payload == null) {
                if (strict) return CommandSupport.error(sender, "Unsupported template block entity in strict mode");
                ++nbtIgnored;
            }
            edits.putTemplate(wx, wy, wz, state, payload);
        }
        if (edits.publish(sender) == 0) {
            return CommandSupport.error(sender, "Failed to place template");
        }
        CommandSupport.send(sender, "Loaded template \"" + norm + "\" at " + originX + ", "
                + originY + ", " + originZ);
        final StringBuilder notes = new StringBuilder();
        if (skippedUnknown > 0) {
            notes.append(skippedUnknown).append(" block(s) skipped: unsupported block state");
            if (invalidPalette[0] != null) {
                notes.append(" (").append(invalidPalette[0]).append(")");
            }
        }
        if (skippedIntegrity > 0) {
            if (notes.length() > 0) {
                notes.append("; ");
            }
            notes.append(skippedIntegrity).append(" block(s) dropped by integrity=")
                    .append(integrity).append(" (seed=").append(seed).append(")");
        }
        if (paletteFallbacks > 0) {
            if (notes.length() > 0) {
                notes.append("; ");
            }
            notes.append(paletteFallbacks).append(" palette entr(ies) placed as base block"
                    + " (properties not available on this runtime's block state)");
        }
        if (nbtIgnored > 0) {
            if (notes.length() > 0) {
                notes.append("; ");
            }
            notes.append(nbtIgnored).append(" block-entity NBT payload(s) not applied");
        }
        if (t.entities > 0) {
            if (notes.length() > 0) {
                notes.append("; ");
            }
            notes.append(t.entities).append(" template entity(ies) not spawned");
        }
        if (notes.length() > 0) {
            CommandSupport.send(sender, "(" + notes + ")");
        }
        return true;
    }


    // ==================================================================
    //  jigsaw / structure（第 37 轮）：模板池 + 拼图装配
    // ==================================================================

    private static final int DIR_NORTH = 0;
    private static final int DIR_EAST = 1;
    private static final int DIR_SOUTH = 2;
    private static final int DIR_WEST = 3;
    private static final int DIR_UP = 4;
    private static final int DIR_DOWN = 5;
    private static final int MAX_PIECES = 48;
    private static final int MAX_ASSEMBLY_BLOCKS = 20000;

    private static int dirOf(final String name) {
        switch (name) {
            case "north": return DIR_NORTH;
            case "east": return DIR_EAST;
            case "south": return DIR_SOUTH;
            case "west": return DIR_WEST;
            case "up": return DIR_UP;
            case "down": return DIR_DOWN;
            default: return -1;
        }
    }

    private static int oppositeDir(final int dir) {
        switch (dir) {
            case DIR_NORTH: return DIR_SOUTH;
            case DIR_SOUTH: return DIR_NORTH;
            case DIR_EAST: return DIR_WEST;
            case DIR_WEST: return DIR_EAST;
            case DIR_UP: return DIR_DOWN;
            case DIR_DOWN: return DIR_UP;
            default: return -1;
        }
    }

    private static int[] dirVec(final int dir) {
        switch (dir) {
            case DIR_NORTH: return new int[] {0, 0, -1};
            case DIR_EAST: return new int[] {1, 0, 0};
            case DIR_SOUTH: return new int[] {0, 0, 1};
            case DIR_WEST: return new int[] {-1, 0, 0};
            case DIR_UP: return new int[] {0, 1, 0};
            case DIR_DOWN: return new int[] {0, -1, 0};
            default: return new int[] {0, 0, 0};
        }
    }

    /** 方向随旋转的变换（与 transformPos 的坐标旋转一致：cw90 时 north→east）。 */
    private static int rotateDir(final int dir, final int rotation) {
        if (dir == DIR_UP || dir == DIR_DOWN) {
            return dir;
        }
        switch (rotation) {
            case ROT_CW90: return (dir + 1) % 4;
            case ROT_180: return (dir + 2) % 4;
            case ROT_CCW90: return (dir + 3) % 4;
            default: return dir;
        }
    }

    private static String rotationName(final int rotation) {
        switch (rotation) {
            case ROT_CW90: return "clockwise_90";
            case ROT_180: return "180";
            case ROT_CCW90: return "counterclockwise_90";
            default: return "none";
        }
    }

    // ---------------------------------------------------------------- 池 / 元素

    private static final class PoolElement {
        int weight = 1;
        String type = "";
        String location;
    }

    private static final class Pool {
        final List<PoolElement> elements = new ArrayList<PoolElement>();
        String fallback = "minecraft:empty";
    }

    private static boolean supportedElement(final PoolElement e) {
        return "minecraft:single_pool_element".equals(e.type)
                || "minecraft:legacy_single_pool_element".equals(e.type);
    }

    private static Pool loadPool(final CommandJson json, final String id) {
        final String text = json.source("template_pool", id);
        if (text == null) {
            return null;
        }
        try {
            final JsonObject root = json.parse(text, id).getAsJsonObject();
            final Pool p = new Pool();
            final JsonElement fb = root.get("fallback");
            if (fb != null && fb.isJsonPrimitive()) {
                p.fallback = fb.getAsString();
            }
            final JsonElement els = root.get("elements");
            if (els != null && els.isJsonArray()) {
                for (final JsonElement el : els.getAsJsonArray()) {
                    if (!el.isJsonObject()) {
                        continue;
                    }
                    final JsonObject eo = el.getAsJsonObject();
                    int weight = 1;
                    if (eo.has("weight")) {
                        final JsonElement value = eo.get("weight");
                        if (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isNumber()) {
                            throw new IllegalArgumentException("Invalid template pool weight");
                        }
                        try {
                            weight = value.getAsBigDecimal().intValueExact();
                        } catch (ArithmeticException ex) {
                            throw new IllegalArgumentException("Invalid template pool weight", ex);
                        }
                        if (weight < 1) throw new IllegalArgumentException("Invalid template pool weight");
                    }
                    final JsonElement elem = eo.get("element");
                    if (elem == null || !elem.isJsonObject()) {
                        continue;
                    }
                    final JsonObject inner = elem.getAsJsonObject();
                    final PoolElement pe = new PoolElement();
                    pe.weight = weight;
                    if (inner.has("element_type") && inner.get("element_type").isJsonPrimitive()) {
                        pe.type = inner.get("element_type").getAsString();
                    }
                    if (inner.has("location") && inner.get("location").isJsonPrimitive()) {
                        pe.location = inner.get("location").getAsString();
                    }
                    if (p.elements.size() >= 512) throw new IllegalArgumentException("Template pool too large");
                    p.elements.add(pe);
                }
            }
            return p;
        } catch (final IllegalStateException | NumberFormatException ex) {
            throw new IllegalArgumentException("Invalid template pool " + id, ex);
        }
    }

    /** 池 + fallback 链（最多 8 层）；只有可用（single_pool_element 且带 location）元素才算非空。 */
    private static Pool resolvePool(final Resources resources, final String rawId) {
        String id = normalizeId(rawId);
        if (id == null) {
            return null;
        }
        final Set<String> seen = new HashSet<String>();
        for (int depth = 0; depth < 8; depth++) {
            if (id == null || "minecraft:empty".equals(id) || !seen.add(id)) {
                return null;
            }
            final Pool p = resources.pool(id);
            if (p == null) {
                return null;
            }
            resources.charge(p.elements.size());
            for (final PoolElement e : p.elements) {
                if (supportedElement(e) && e.location != null && !e.location.isEmpty()) {
                    return p;
                }
            }
            id = normalizeId(p.fallback);
        }
        return null;
    }

    // Ordering independent exponential samples produces weighted draws without replacement.
    // Neither the allocation nor the number of matching attempts scales with a numeric weight.
    private record Candidate(PoolElement element, double key) {}

    private static List<PoolElement> weightedCandidates(final Resources resources, final Pool pool) {
        resources.charge(pool.elements.size());
        if (pool.elements.size() == 1) return pool.elements;
        final List<Candidate> order = new ArrayList<>(pool.elements.size());
        for (final PoolElement element : pool.elements) {
            if (!supportedElement(element) || element.location == null || element.location.isEmpty()) continue;
            final double sample = -Math.log1p(-resources.random.nextDouble()) / element.weight;
            order.add(new Candidate(element, sample));
        }
        order.sort(Comparator.comparingDouble(Candidate::key));
        final List<PoolElement> result = new ArrayList<>(order.size());
        for (Candidate candidate : order) result.add(candidate.element);
        return result;
    }

    private static boolean airLikeName(final String name) {
        String n = name.toLowerCase(Locale.ROOT);
        if (n.startsWith("minecraft:")) {
            n = n.substring("minecraft:".length());
        }
        return "air".equals(n) || "cave_air".equals(n) || "void_air".equals(n)
                || "structure_void".equals(n);
    }

    private static int countSolidBlocks(final Template t) {
        int n = 0;
        for (final BlockEntry b : t.blocks) {
            final PaletteEntry pe = t.palette.get(b.state);
            if (pe == null) {
                continue;
            }
            if ("minecraft:jigsaw".equals(pe.name) || "jigsaw".equals(pe.name)) {
                final String fs = (b.nbt != null)
                        ? templateNbtStr(b.nbt, "final_state", "minecraft:air") : "minecraft:air";
                if (!airLikeName(fs)) {
                    n++;
                }
                continue;
            }
            if (!airLikeName(pe.name)) {
                n++;
            }
        }
        return n;
    }

    /** 取 palette 在指定 rotation 下的真实 state；失败返回 -1。 */
    private static int resolvePieceState(final PaletteEntry pe, final int rotation) {
        final String token = paletteToken(pe, rotation, MIRROR_NONE);
        try {
            return BlockStates.resolve(token).state;
        } catch (final BlockStates.BlockStateException exactFailed) {
            if (!pe.props.isEmpty() && !token.equals(pe.name)) {
                try {
                    return BlockStates.resolve(pe.name).state;
                } catch (final BlockStates.BlockStateException ignored) {
                    return -1;
                }
            }
            return -1;
        }
    }

    private static final class Assembly {
        final Resources resources;
        final CommandBlocks.Sparse edits;

        Assembly(Resources resources, CommandBlocks.Sparse edits) {
            this.resources = resources;
            this.edits = edits;
        }

        int nbtIgnored;
        int entitiesIgnored;
        String error; // null=ok; no-pool / no-start / failed
        int pieces;
        int blocks;
        int skippedUnsupported;
        int skippedUnknown;
        boolean capped;
        boolean airSkipped;
        final List<String> notes = new ArrayList<String>();
    }

    private static final class PieceTask {
        final Template t;
        final int ox;
        final int oy;
        final int oz;
        final int rot;
        final int depth;

        PieceTask(final Template t, final int ox, final int oy, final int oz, final int rot,
                  final int depth) {
            this.t = t;
            this.ox = ox;
            this.oy = oy;
            this.oz = oz;
            this.rot = rot;
            this.depth = depth;
        }
    }

    /** Stage non-air cells and jigsaw substitutions. Every admitted piece commits together. */
    private static void placePiece(final Template t, final int ox,
                                      final int oy, final int oz, final int rot,
                                      final Assembly a, final String label) {
        final int[] stateCache = new int[t.palette.size()];
        Arrays.fill(stateCache, -1);
        for (final BlockEntry b : t.blocks) {
            final PaletteEntry pe = t.palette.get(b.state);
            if (pe == null) {
                continue;
            }
            final int[] lp = transformPos(t, b.x, b.y, b.z, rot, MIRROR_NONE);
            final int wx = ox + lp[0];
            final int wy = oy + lp[1];
            final int wz = oz + lp[2];
            final int state;
            if ("minecraft:jigsaw".equals(pe.name) || "jigsaw".equals(pe.name)) {
                final String fs = (b.nbt != null)
                        ? templateNbtStr(b.nbt, "final_state", "minecraft:air") : "minecraft:air";
                if (airLikeName(fs)) {
                    a.airSkipped = true;
                    continue;
                }
                try {
                    state = BlockStates.resolve(fs.toLowerCase(Locale.ROOT)).state;
                } catch (final BlockStates.BlockStateException ex) {
                    a.skippedUnknown++;
                    continue;
                }
            } else {
                if (airLikeName(pe.name)) {
                    a.airSkipped = true;
                    continue;
                }
                if (stateCache[b.state] == -1) {
                    stateCache[b.state] = resolvePieceState(pe, rot);
                }
                state = stateCache[b.state];
                if (state < 0) {
                    a.skippedUnknown++;
                    continue;
                }
            }
            final boolean marker = "minecraft:jigsaw".equals(pe.name) || "jigsaw".equals(pe.name);
            final byte[] payload = marker ? null : ContainerItems.templateData(pe.name, b.nbt);
            if (!marker && b.nbt != null && payload == null) ++a.nbtIgnored;
            a.edits.putTemplate(wx, wy, wz, state, payload);
            ++a.blocks;
        }
        a.entitiesIgnored += t.entities;
        if (a.notes.size() < 12) {
            a.notes.add(label + "@" + ox + "," + oy + "," + oz + " rot=" + rotationName(rot));
        }
    }

    private static Template loadElementTemplate(final PoolElement element, final Assembly a) {
        if (element == null || element.location == null) {
            return null;
        }
        final String loc = normalizeId(element.location);
        if (loc == null) {
            a.skippedUnsupported++;
            return null;
        }
        a.resources.charge(1);
        final Template template = a.resources.template(loc);
        if (template == null) a.skippedUnsupported++;
        return template;
    }

    /**
     * 拼图装配核心。返回 {@link Assembly}：error=null 成功；no-pool（池不存在）；no-start
     * （start 模板里没有名为 target 的 jigsaw）；failed。start 旋转固定 none（确定性；原版随机），
     * 子片旋转取首个满足 canAttach 的朝向；子片 bbox 必须完全在已装载区域；上限 48 片 / 20000 块。
     */
    private static Assembly assemble(final CommandSender sender, final World world, final Resources resources,
                                     final String poolId, final String target,
                                     final int maxDepth, final int givenX, final int givenY,
                                     final int givenZ) {
        final Assembly a = new Assembly(resources,
                new CommandBlocks.Sparse(world, ExecuteCommand.commandDimension(sender), "Structure"));
        final Pool startPool = resolvePool(resources, poolId);
        if (startPool == null) {
            a.error = (resources.pool(poolId) == null) ? "no-pool" : "failed";
            return a;
        }
        final List<PoolElement> startCands = weightedCandidates(resources, startPool);
        final boolean anchored = target != null && !"minecraft:empty".equals(target);
        boolean sawTemplate = false;
        Template startTpl = null;
        Jigsaw anchor = null;
        for (final PoolElement e : startCands) {
            final Template t = loadElementTemplate(e, a);
            if (t == null) continue;
            sawTemplate = true;
            if (anchored) {
                for (final Jigsaw j : t.jigsaws) {
                    resources.charge(1);
                    if (target.equals(j.name)) {
                        anchor = j;
                        break;
                    }
                }
                if (anchor == null) continue;
            }
            startTpl = t;
            break;
        }
        if (startTpl == null) {
            a.error = sawTemplate && anchored ? "no-start" : "failed";
            return a;
        }
        final int ox = givenX - (anchor == null ? 0 : anchor.x);
        final int oy = givenY - (anchor == null ? 0 : anchor.y);
        final int oz = givenZ - (anchor == null ? 0 : anchor.z);
        final int[] ssize = transformedSize(startTpl, ROT_NONE, MIRROR_NONE);
        a.edits.validateBox(ox, oy, oz, ssize[0], ssize[1], ssize[2]);
        placePiece(startTpl, ox, oy, oz, ROT_NONE, a, startTpl.id);
        a.pieces = 1;
        final ArrayDeque<PieceTask> queue = new ArrayDeque<PieceTask>();
        queue.add(new PieceTask(startTpl, ox, oy, oz, ROT_NONE, 0));
        while (!queue.isEmpty()) {
            final PieceTask cur = queue.poll();
            if (cur.depth >= maxDepth) {
                continue;
            }
            for (final Jigsaw pj : cur.t.jigsaws) {
                if (a.pieces >= MAX_PIECES || a.blocks >= MAX_ASSEMBLY_BLOCKS) {
                    a.capped = true;
                    break;
                }
                if (pj.pool == null || pj.pool.isEmpty() || "minecraft:empty".equals(pj.pool)) {
                    continue;
                }
                final int pFront = rotateDir(pj.front, cur.rot);
                final int pTop = rotateDir(pj.top, cur.rot);
                final int[] pLocal = transformPos(cur.t, pj.x, pj.y, pj.z, cur.rot, MIRROR_NONE);
                final int pwx = cur.ox + pLocal[0];
                final int pwy = cur.oy + pLocal[1];
                final int pwz = cur.oz + pLocal[2];
                resources.charge(1);
                final Pool childPool = resolvePool(resources, pj.pool);
                if (childPool == null) {
                    a.skippedUnsupported++;
                    continue;
                }
                final List<PoolElement> cands = weightedCandidates(resources, childPool);
                boolean attached = false;
                final Set<String> attempted = new HashSet<>();
                final int[] frontVec = dirVec(pFront);
                for (final PoolElement ce : cands) {
                    if (a.pieces >= MAX_PIECES || a.blocks >= MAX_ASSEMBLY_BLOCKS) {
                        a.capped = true;
                        break;
                    }
                    if (!attempted.add(ce.location)) continue;
                    final Template childTpl = loadElementTemplate(ce, a);
                    if (childTpl == null) {
                        continue;
                    }
                    if (a.blocks + childTpl.solidBlocks > MAX_ASSEMBLY_BLOCKS) {
                        a.capped = true;
                        continue;
                    }
                    for (final int crot : new int[] {ROT_NONE, ROT_CW90, ROT_180, ROT_CCW90}) {
                        Jigsaw match = null;
                        int[] matchLocal = null;
                        for (final Jigsaw cj : childTpl.jigsaws) {
                            resources.charge(1);
                            if (!pj.target.equals(cj.name)) {
                                continue;
                            }
                            final int cFront = rotateDir(cj.front, crot);
                            final int cTop = rotateDir(cj.top, crot);
                            if (cFront != oppositeDir(pFront)) {
                                continue;
                            }
                            if (!"rollable".equals(pj.joint) && cTop != pTop) {
                                continue;
                            }
                            match = cj;
                            matchLocal = transformPos(childTpl, cj.x, cj.y, cj.z, crot,
                                    MIRROR_NONE);
                            break;
                        }
                        if (match == null) {
                            continue;
                        }
                        final int tx = pwx + frontVec[0];
                        final int ty = pwy + frontVec[1];
                        final int tz = pwz + frontVec[2];
                        final int cox = tx - matchLocal[0];
                        final int coy = ty - matchLocal[1];
                        final int coz = tz - matchLocal[2];
                        final int[] csize = transformedSize(childTpl, crot, MIRROR_NONE);
                        a.edits.validateBox(cox, coy, coz, csize[0], csize[1], csize[2]);
                        placePiece(childTpl, cox, coy, coz, crot, a,
                                ce.location != null ? ce.location : childTpl.id);
                        a.pieces++;
                        if (cur.depth + 1 < maxDepth) {
                            queue.add(new PieceTask(childTpl, cox, coy, coz, crot, cur.depth + 1));
                        }
                        attached = true;
                        break;
                    }
                    if (attached) {
                        break;
                    }
                }
            }
        }
        a.blocks = a.edits.publish(sender);
        if (a.blocks == 0) a.error = "failed";
        return a;
    }

    private static String assemblyNote(final Assembly a) {
        final StringBuilder sb = new StringBuilder();
        sb.append("(pieces=").append(a.pieces).append(", blocks=").append(a.blocks);
        if (a.nbtIgnored > 0) sb.append(", ignored_block_entities=").append(a.nbtIgnored);
        if (a.entitiesIgnored > 0) sb.append(", ignored_entities=").append(a.entitiesIgnored);
        if (a.skippedUnsupported > 0) {
            sb.append(", unsupported_elements=").append(a.skippedUnsupported);
        }
        if (a.skippedUnknown > 0) {
            sb.append(", skipped_unknown=").append(a.skippedUnknown);
        }
        if (a.airSkipped) {
            sb.append(", air_cells_not_carved=true");
        }
        if (a.capped) {
            sb.append(", capped=true");
        }
        if (!a.notes.isEmpty()) {
            sb.append("; ");
            final int n = Math.min(a.notes.size(), 10);
            for (int i = 0; i < n; i++) {
                if (i > 0) {
                    sb.append("; ");
                }
                sb.append(i).append('=').append(a.notes.get(i));
            }
            if (a.notes.size() > n) {
                sb.append("; ...");
            }
        }
        return sb.append(')').toString();
    }

    // ---------------------------------------------------------------- pos 参数

    /**
     * 解析可选 pos（3 token，支持相对和局部坐标）；省略时用执行坐标 / 世界出生点；控制台省略且无
     * 世界抛 {@link IllegalArgumentException}（消息即回执）。args.length 必须等于 index 或 index+3。
     */
    private static int[] resolvePos(final CommandSender sender, final String[] args,
                                    final int index) {
        if (args.length == index) {
            final Location loc = ExecuteCommand.commandOrigin(sender);
            if (loc != null) {
                return new int[] {(int) Math.floor(loc.getX()), (int) Math.floor(loc.getY()),
                        (int) Math.floor(loc.getZ())};
            }
            final World w = CommandSupport.world(sender);
            if (w == null) {
                throw new IllegalArgumentException("No world is available.");
            }
            try {
                final Location spawn = w.getSpawnLocation();
                return new int[] {(int) Math.floor(spawn.getX()), (int) Math.floor(spawn.getY()),
                        (int) Math.floor(spawn.getZ())};
            } catch (final RuntimeException ex) {
                throw new IllegalArgumentException("A position is required (no source position"
                        + " is available for this sender).");
            }
        }
        try {
            return CommandBlocks.positions(sender, Arrays.copyOfRange(args, index, index + 3), 1);
        } catch (IllegalArgumentException bad) {
            if (bad.getMessage().startsWith("That position")) throw bad;
            throw new IllegalArgumentException("Invalid position: " + args[index] + " "
                    + args[index + 1] + " " + args[index + 2]);
        }
    }

    // ---------------------------------------------------------------- jigsaw / structure 分支

    /** {@code /place jigsaw <pool> <target> <max_depth> [pos]}。 */
    private boolean jigsaw(final CommandSender sender, final String[] args) {
        if (args.length != 4 && args.length != 7) {
            return CommandSupport.usage(sender, this);
        }
        final String poolId = normalizeId(args[1]);
        if (poolId == null) {
            return CommandSupport.error(sender, "There is no template pool with type \""
                    + args[1] + "\"");
        }
        final String target = normalizeId(args[2]);
        if (target == null) {
            return CommandSupport.error(sender, "Invalid target: " + args[2]);
        }
        final Integer depth = CommandSupport.parseInt(args[3]);
        if (depth == null || depth.intValue() < 0 || depth.intValue() > 8) {
            return CommandSupport.error(sender, "Invalid max depth: " + args[3]
                    + " (expected integer 0..8)");
        }
        final int[] pos;
        try {
            pos = resolvePos(sender, args, 4);
        } catch (final IllegalArgumentException ex) {
            return CommandSupport.error(sender, ex.getMessage());
        }
        final World world = CommandSupport.world(sender);
        if (world == null) {
            return CommandSupport.error(sender, "No world is available.");
        }
        final Assembly a = assemble(sender, world, new Resources(), poolId, target,
                depth.intValue(), pos[0], pos[1], pos[2]);
        if ("no-pool".equals(a.error)) {
            return CommandSupport.error(sender, "There is no template pool with type \""
                    + poolId + "\"");
        }
        if (a.error != null) {
            String extra = "";
            if ("no-start".equals(a.error)) {
                extra = " (no starting jigsaw named \"" + target + "\" in the start element)";
            }
            return CommandSupport.error(sender, "Failed to generate jigsaw" + extra);
        }
        CommandSupport.send(sender, "Generated jigsaw at " + pos[0] + ", " + pos[1] + ", "
                + pos[2]);
        CommandSupport.send(sender, assemblyNote(a));
        return true;
    }

    /** {@code /place structure <id> [pos]}（仅 jigsaw 结构：start_pool + size + 可选 start_jigsaw_name）。 */
    private boolean structure(final CommandSender sender, final String[] args) {
        if (args.length != 2 && args.length != 5) {
            return CommandSupport.usage(sender, this);
        }
        final String id = normalizeId(args[1]);
        if (id == null) {
            return CommandSupport.error(sender, "There is no structure with type \"" + args[1]
                    + "\"");
        }
        final Resources resources = new Resources();
        final String text = resources.json.source("structure", id);
        if (text == null) {
            return CommandSupport.error(sender, "There is no structure with type \"" + id + "\"");
        }
        final JsonObject root;
        try {
            root = resources.json.parse(text, id).getAsJsonObject();
        } catch (final RuntimeException ex) {
            return CommandSupport.error(sender, "Failed to place structure");
        }
        final String type = root.has("type") && root.get("type").isJsonPrimitive()
                ? root.get("type").getAsString() : "unknown";
        final String poolRaw = root.has("start_pool") && root.get("start_pool").isJsonPrimitive()
                ? root.get("start_pool").getAsString() : "";
        if (poolRaw.isEmpty()) {
            return CommandSupport.error(sender, "Structure \"" + id + "\" (type \"" + type
                    + "\") has no start_pool: /place structure only implements jigsaw structures"
                    + " assembled from worldgen/template_pool + templates; vanilla feature/terrain"
                    + " structure generation is not implemented by this runtime.");
        }
        final String poolId = normalizeId(poolRaw);
        if (poolId == null || resources.pool(poolId) == null) {
            return CommandSupport.error(sender, "There is no template pool with type \""
                    + poolRaw + "\"");
        }
        int size = 1;
        if (root.has("size") && root.get("size").isJsonPrimitive()) {
            try {
                size = root.get("size").getAsInt();
            } catch (final RuntimeException ignored) {
                size = 1;
            }
        }
        size = Math.max(0, Math.min(8, size));
        String startName = null;
        if (root.has("start_jigsaw_name") && root.get("start_jigsaw_name").isJsonPrimitive()) {
            startName = normalizeId(root.get("start_jigsaw_name").getAsString());
        }
        final int[] pos;
        try {
            pos = resolvePos(sender, args, 2);
        } catch (final IllegalArgumentException ex) {
            return CommandSupport.error(sender, ex.getMessage());
        }
        final World world = CommandSupport.world(sender);
        if (world == null) {
            return CommandSupport.error(sender, "No world is available.");
        }
        final Assembly a = assemble(sender, world, resources, poolId, startName, size,
                pos[0], pos[1], pos[2]);
        if (a.error != null) {
            return CommandSupport.error(sender, "Failed to place structure");
        }
        CommandSupport.send(sender, "Generated structure \"" + id + "\" at " + pos[0] + ", "
                + pos[1] + ", " + pos[2]);
        CommandSupport.send(sender, assemblyNote(a));
        return true;
    }

    private boolean feature(final CommandSender sender, final String[] args) {
        if (args.length != 2 && args.length != 5) return CommandSupport.usage(sender, this);
        try {
            final String id = ConfiguredFeatures.id(args[1]);
            final int[] pos = resolvePos(sender, args, 2);
            final World world = CommandSupport.world(sender);
            if (world == null) return CommandSupport.error(sender, "No world is available.");
            final FeaturePlan plan = new FeaturePlan(world, ExecuteCommand.commandDimension(sender));
            final FeaturePlan.Pos at = new FeaturePlan.Pos(pos[0], pos[1], pos[2]);
            plan.validateOrigin(at);
            final FeaturePlan.Feature feature = new ConfiguredFeatures().compile(id);
            if (!plan.run(feature, at)) return CommandSupport.error(sender, "Failed to place feature " + id);
            final int changed = plan.publish(sender);
            if (changed == 0) return CommandSupport.error(sender, "Failed to place feature " + id);
            CommandSupport.send(sender, "Generated feature \"" + id + "\" at " + pos[0] + ", "
                    + pos[1] + ", " + pos[2] + " (" + changed + " blocks)");
            return true;
        } catch (final IllegalArgumentException ex) {
            return CommandSupport.error(sender, ex.getMessage());
        }
    }

    @Override
    public boolean execute(final CommandSender sender, final String label, final String[] args) {
        try {
            return dispatch(sender, args);
        } catch (IllegalArgumentException bad) {
            return CommandSupport.error(sender, bad.getMessage());
        }
    }

    private boolean dispatch(final CommandSender sender, final String[] args) {
        if (args == null || args.length < 1) {
            return CommandSupport.usage(sender, this);
        }
        switch (CommandSupport.lower(args[0])) {
            case "template":
                return template(sender, args);
            case "feature":
                return feature(sender, args);
            case "jigsaw":
                return jigsaw(sender, args);
            case "structure":
                return structure(sender, args);
            default:
                return CommandSupport.error(sender, "Unknown place action: " + args[0]
                        + " (expected feature, jigsaw, structure, or template).");
        }
    }

    @Override
    public List<String> tabComplete(final CommandSender sender, final String[] args) {
        if (args == null || args.length <= 1) {
            return List.of("feature", "jigsaw", "structure", "template");
        }
        if (args.length == 2 && ("template".equalsIgnoreCase(args[0])
                || "feature".equalsIgnoreCase(args[0])
                || "structure".equalsIgnoreCase(args[0])
                || "jigsaw".equalsIgnoreCase(args[0]))) {
            final String prefix = args[1] == null ? "" : args[1].toLowerCase(Locale.ROOT);
            final List<String> ids;
            if ("feature".equalsIgnoreCase(args[0])) {
                ids = ConfiguredFeatures.ids();
            } else if ("structure".equalsIgnoreCase(args[0])) {
                ids = CommandResources.ids("structure", Set.of());
            } else if ("jigsaw".equalsIgnoreCase(args[0])) {
                ids = CommandResources.ids("template_pool", Set.of());
            } else {
                ids = CommandResources.ids("template", Set.of());
            }
            final List<String> out = new ArrayList<String>();
            for (final String id : ids) {
                if (id.startsWith(prefix) || ("feature".equalsIgnoreCase(args[0])
                        && !prefix.contains(":") && id.startsWith("minecraft:" + prefix))) {
                    out.add(id);
                    if (out.size() >= 60) {
                        break;
                    }
                }
            }
            return out;
        }
        if (args.length == 4 && "jigsaw".equalsIgnoreCase(args[0])) {
            return List.of("0", "1", "2", "3");
        }
        if (args.length == 6 && "template".equalsIgnoreCase(args[0])) {
            return List.of("none", "clockwise_90", "180", "counterclockwise_90");
        }
        if (args.length == 7 && "template".equalsIgnoreCase(args[0])) {
            return List.of("none", "left_right", "front_back");
        }
        if (args.length == 10 && "template".equalsIgnoreCase(args[0])) {
            return List.of("strict");
        }
        return List.of();
    }
}
