package com.mcchajian.rt.command.builtin;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.TreeMap;
import java.util.zip.GZIPInputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

import com.mcchajian.rt.bukkit.McBlock;
import com.mcchajian.rt.bukkit.McWorld;
import com.mcchajian.rt.inventory.Nbt;
import com.mcchajian.rt.mod.ModLoader;

/**
 * {@code /place} —— 结构模板放置（原版 1.21.11 {@code PlaceCommand} 对齐；真实实现 {@code template} 分支）。
 *
 * <p><b>真实实现</b>：{@code /place template <template> [pos] [rotation] [mirror] [integrity] [seed] [strict]}：
 * <ul>
 *   <li>模板来源：世界数据包 {@code <world>/datapacks/<pack>/data/<ns>/structure/<path>.nbt} 与
 *       <b>已加载模组 jar</b> 的 {@code data/<ns>/structure/<path>.nbt}（gzip NBT，1.21.11 模板格式：
 *       {@code size}/{@code palette}/{@code blocks}/{@code entities}）——可把模组自带结构（如
 *       fishofthieves 的 {@code guardian_fruit_tree_*}、graveyard 的祭坛/地穴）真实放置进世界；</li>
 *   <li>坐标：{@code pos} 为模板原点（绝对整数，或玩家发送者 {@code ~}/{@code ~N} 相对坐标；省略时用玩家
 *       所在方块 / 世界出生点）；放置范围所有区块必须已装载（否则 {@code That position is not loaded} /
 *       {@code That position is out of this world!}）；</li>
 *   <li>{@code rotation}（{@code none|clockwise_90|180|counterclockwise_90}）与 {@code mirror}
 *       （{@code none|left_right|front_back}）：按标准几何变换模板局部坐标，并同步变换常见方块状态属性
 *       （{@code facing}、{@code axis}、{@code rotation}；楼梯/铁轨 {@code shape} 近似处理）；</li>
 *   <li>逐方块经 {@link McBlock#setBlockState(int, boolean)} 真实写入 world（Block Update 0x08 广播、
 *       BlockPlaceEvent 语义、dirty 区块随存档写回）；</li>
 *   <li>{@code integrity}（0..1，默认 1.0）按 {@code java.util.Random(seed)} 顺序抽样跳过（记录；注：
 *       Paper 1.21.11 {@code PlaceCommand} 字节码对 0..1 的 integrity 条件疑似失效，本运行时按文档语义
 *       真实生效）；{@code strict} 字面量：模板 palette 含无法解析的方块状态时，严格模式整条失败且不写任何
 *       方块；非严格模式跳过未知方块并提示；</li>
 *   <li>成功：{@code Loaded template "<id>" at x, y, z}（原版文案）；未知模板：
 *       {@code There is no template with id "<id>"}；失败：{@code Failed to place template}；</li>
 *   <li><b>未实现（如实提示）</b>：模板内 {@code block_entities} NBT（箱子内容/告示牌文本等）不应用；
 *       {@code entities} 不生成；模组方块 palette 中的属性被忽略（{@link BlockStates} 的命名空间路径直接
 *       落到运行时默认 state——模组方块为单状态）；未知/不支持的方块状态按 strict/非严格规则处理。</li>
 * </ul>
 *
 * <p><b>未实现分支</b>：{@code feature} / {@code jigsaw} / {@code structure} —— 本运行时无原版
 * configured-feature / template-pool / structure-start 注册表与数据源，明确报错（不伪造放置）。
 *
 * <p>权限：{@code minecraft.command.place}（默认 OP；vanilla 权限等级 2）。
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
                + "|feature <id> [pos]|jigsaw <pool> <target> <max_depth> [pos]|structure <id> [pos]>";
    }

    @Override
    public String description() {
        return "结构模板放置（数据包 + 模组 jar 模板；rotation/mirror/integrity/strict 真实写入世界）";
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
        final boolean hasNbt;

        BlockEntry(final int x, final int y, final int z, final int state, final boolean hasNbt) {
            this.x = x;
            this.y = y;
            this.z = z;
            this.state = state;
            this.hasNbt = hasNbt;
        }
    }

    private static final class Template {
        String id;
        int sx;
        int sy;
        int sz;
        final List<PaletteEntry> palette = new ArrayList<PaletteEntry>();
        final List<BlockEntry> blocks = new ArrayList<BlockEntry>();
        int entities;
    }

    /** 模组 jar 模板索引：id -> {jarPath, entryName}（首次使用时扫描，进程内缓存）。 */
    private static Map<String, String[]> modTemplateIndex;

    private static synchronized Map<String, String[]> modIndex() {
        if (modTemplateIndex != null) {
            return modTemplateIndex;
        }
        final Map<String, String[]> out = new TreeMap<String, String[]>();
        try {
            final List<Path> jars = ModLoader.loadedJarPaths();
            for (final Path jar : jars) {
                if (jar == null || !Files.isRegularFile(jar)) {
                    continue;
                }
                try (ZipFile zf = new ZipFile(jar.toFile())) {
                    final java.util.Enumeration<? extends ZipEntry> en = zf.entries();
                    while (en.hasMoreElements()) {
                        final ZipEntry ze = en.nextElement();
                        final String n = ze.getName();
                        if (ze.isDirectory() || !n.endsWith(".nbt")) {
                            continue;
                        }
                        final String id = templateIdFromEntry(n);
                        if (id != null && !out.containsKey(id)) {
                            out.put(id, new String[] {jar.toString(), n});
                        }
                    }
                } catch (final IOException ignored) {
                    // 单个模组 jar 不可读：跳过（不影响其它 jar）；模板查找会如实报不存在。
                }
            }
        } catch (final RuntimeException ignored) {
            // 模组加载器不可用（独立 JVM 自测）：无模组模板。
        }
        modTemplateIndex = Collections.unmodifiableMap(out);
        return modTemplateIndex;
    }

    /** data/<ns>/structure/<path>.nbt（也兼容 structures/）→ "<ns>:<path>"。 */
    private static String templateIdFromEntry(final String name) {
        if (!name.startsWith("data/")) {
            return null;
        }
        final String rest = name.substring("data/".length());
        final int slash = rest.indexOf('/');
        if (slash <= 0) {
            return null;
        }
        final String ns = rest.substring(0, slash);
        String tail = rest.substring(slash + 1);
        if (tail.startsWith("structure/")) {
            tail = tail.substring("structure/".length());
        } else if (tail.startsWith("structures/")) {
            tail = tail.substring("structures/".length());
        } else {
            return null;
        }
        if (!tail.endsWith(".nbt") || tail.length() <= 4) {
            return null;
        }
        return ns + ":" + tail.substring(0, tail.length() - 4);
    }

    /** 世界目录：宿主导出的 level.dat 父目录 → MCCHAJIAN_SERVER_DIR → serverDir；无则 null。 */
    private static Path worldDir() {
        final String levelDat = System.getenv("MCCHAJIAN_LEVEL_DAT");
        if (levelDat != null && !levelDat.isEmpty()) {
            final Path parent = Paths.get(levelDat).toAbsolutePath().getParent();
            if (parent != null) {
                return parent;
            }
        }
        try {
            final String dir = com.mcchajian.rt.playerdata.NativePlayerData.serverDir();
            if (dir != null && !dir.isEmpty()) {
                return Paths.get(dir);
            }
        } catch (final Throwable ignored) {
            // 独立 JVM：无世界目录。
        }
        return null;
    }

    private static final class TemplateSource {
        final byte[] bytes;
        final String detail;

        TemplateSource(final byte[] bytes, final String detail) {
            this.bytes = bytes;
            this.detail = detail;
        }
    }

    private static byte[] gunzipIfNeeded(final byte[] raw) throws IOException {
        if (raw.length >= 2 && (raw[0] & 0xFF) == 0x1F && (raw[1] & 0xFF) == 0x8B) {
            try (GZIPInputStream gz = new GZIPInputStream(new java.io.ByteArrayInputStream(raw))) {
                final ByteArrayOutputStream out = new ByteArrayOutputStream(raw.length * 2 + 64);
                final byte[] buf = new byte[8192];
                int n;
                while ((n = gz.read(buf)) > 0) {
                    out.write(buf, 0, n);
                }
                return out.toByteArray();
            }
        }
        return raw;
    }

    private static Path datapackTemplateFile(final Path world, final String ns, final String path) {
        final Path dp = world.resolve("datapacks");
        if (!Files.isDirectory(dp)) {
            return null;
        }
        try (java.util.stream.Stream<Path> packs = Files.list(dp)) {
            for (final Path pack : (Iterable<Path>) packs::iterator) {
                if (!Files.isDirectory(pack)) {
                    continue;
                }
                final Path a = pack.resolve("data").resolve(ns).resolve("structure")
                        .resolve(path + ".nbt");
                if (Files.isRegularFile(a)) {
                    return a;
                }
                final Path b = pack.resolve("data").resolve(ns).resolve("structures")
                        .resolve(path + ".nbt");
                if (Files.isRegularFile(b)) {
                    return b;
                }
            }
        } catch (final IOException ignored) {
            // 数据包目录不可读：当作无模板。
        }
        return null;
    }

    private static TemplateSource findTemplate(final String id) {
        final int colon = id.indexOf(':');
        final String ns = id.substring(0, colon);
        final String path = id.substring(colon + 1);
        // 1) 世界数据包
        final Path world = worldDir();
        if (world != null) {
            final Path file = datapackTemplateFile(world, ns, path);
            if (file != null) {
                try {
                    return new TemplateSource(Files.readAllBytes(file), file.toString());
                } catch (final IOException ignored) {
                    // 回退到模组 jar / 报不存在
                }
            }
        }
        // 2) 模组 jar
        final String[] ref = modIndex().get(id);
        if (ref != null) {
            try (ZipFile zf = new ZipFile(ref[0])) {
                final ZipEntry ze = zf.getEntry(ref[1]);
                if (ze != null) {
                    try (InputStream in = zf.getInputStream(ze)) {
                        final ByteArrayOutputStream out = new ByteArrayOutputStream(8192);
                        final byte[] buf = new byte[8192];
                        int n;
                        while ((n = in.read(buf)) > 0) {
                            out.write(buf, 0, n);
                        }
                        return new TemplateSource(out.toByteArray(), ref[0] + "!" + ref[1]);
                    }
                }
            } catch (final IOException ignored) {
                // 报不存在
            }
        }
        return null;
    }

    private static List<String> templateIds() {
        final java.util.TreeSet<String> ids = new java.util.TreeSet<String>(modIndex().keySet());
        final Path world = worldDir();
        if (world != null) {
            final Path dp = world.resolve("datapacks");
            if (Files.isDirectory(dp)) {
                try (java.util.stream.Stream<Path> packs = Files.list(dp)) {
                    for (final Path pack : (Iterable<Path>) packs::iterator) {
                        if (!Files.isDirectory(pack)) {
                            continue;
                        }
                        final Path data = pack.resolve("data");
                        if (!Files.isDirectory(data)) {
                            continue;
                        }
                        try (java.util.stream.Stream<Path> nss = Files.list(data)) {
                            for (final Path ns : (Iterable<Path>) nss::iterator) {
                                for (final String kind : new String[] {"structure", "structures"}) {
                                    final Path dir = ns.resolve(kind);
                                    if (!Files.isDirectory(dir)) {
                                        continue;
                                    }
                                    try (java.util.stream.Stream<Path> files = Files.walk(dir)) {
                                        for (final Path f : (Iterable<Path>) files::iterator) {
                                            if (!f.getFileName().toString().endsWith(".nbt")) {
                                                continue;
                                            }
                                            final String rel = dir.relativize(f).toString()
                                                    .replace('\\', '/');
                                            ids.add(ns.getFileName() + ":"
                                                    + rel.substring(0, rel.length() - 4));
                                        }
                                    } catch (final IOException ignored) {
                                        // 跳过不可读目录
                                    }
                                }
                            }
                        } catch (final IOException ignored) {
                            // 同上
                        }
                    }
                } catch (final IOException ignored) {
                    // 同上
                }
            }
        }
        return new ArrayList<String>(ids);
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

    private static Template parseTemplate(final String id, final byte[] raw) {
        final byte[] nbtBytes;
        try {
            nbtBytes = gunzipIfNeeded(raw);
        } catch (final IOException ex) {
            throw new IllegalArgumentException("template gzip is corrupt: " + ex.getMessage());
        }
        Nbt.Tag rootTag;
        try {
            rootTag = Nbt.fromNamedBytes(nbtBytes);
        } catch (final RuntimeException namedFailed) {
            try {
                rootTag = Nbt.fromBytes(nbtBytes);
            } catch (final RuntimeException unnamedFailed) {
                throw new IllegalArgumentException("template NBT is not parseable: "
                        + namedFailed.getMessage());
            }
        }
        if (!(rootTag instanceof Nbt.CompoundTag)) {
            throw new IllegalArgumentException("template root is not a compound");
        }
        final Nbt.CompoundTag root = (Nbt.CompoundTag) rootTag;
        final Template t = new Template();
        t.id = id;
        final Nbt.Tag size = root.get("size");
        if (size == null || listSize(size) < 3) {
            throw new IllegalArgumentException("template has no size");
        }
        t.sx = listInt(size, 0, "size");
        t.sy = listInt(size, 1, "size");
        t.sz = listInt(size, 2, "size");
        if (t.sx <= 0 || t.sy <= 0 || t.sz <= 0 || t.sx > 512 || t.sy > 512 || t.sz > 512) {
            throw new IllegalArgumentException("template size out of range: " + t.sx + "x" + t.sy
                    + "x" + t.sz);
        }
        final Nbt.Tag paletteTag = root.get("palette");
        if (!(paletteTag instanceof Nbt.ListTag)) {
            throw new IllegalArgumentException("template has no palette");
        }
        for (final Nbt.Tag pt : ((Nbt.ListTag) paletteTag).values()) {
            if (!(pt instanceof Nbt.CompoundTag)) {
                throw new IllegalArgumentException("template palette entry is not a compound");
            }
            final Nbt.CompoundTag pc = (Nbt.CompoundTag) pt;
            final String name = str(pc.get("Name"), "palette Name");
            final Map<String, String> props = new LinkedHashMap<String, String>();
            final Nbt.Tag pr = pc.get("Properties");
            if (pr instanceof Nbt.CompoundTag) {
                for (final Map.Entry<String, Nbt.Tag> e : ((Nbt.CompoundTag) pr).entries()
                        .entrySet()) {
                    if (!(e.getValue() instanceof Nbt.StringTag)) {
                        throw new IllegalArgumentException("template palette property "
                                + e.getKey() + " is not a string");
                    }
                    props.put(e.getKey(), ((Nbt.StringTag) e.getValue()).value());
                }
            }
            if (t.palette.size() >= MAX_PALETTE) {
                throw new IllegalArgumentException("template palette too large");
            }
            t.palette.add(new PaletteEntry(name, props));
        }
        final Nbt.Tag entitiesTag = root.get("entities");
        if (entitiesTag instanceof Nbt.ListTag) {
            t.entities = ((Nbt.ListTag) entitiesTag).values().size();
        }
        final Nbt.Tag blocksTag = root.get("blocks");
        if (blocksTag instanceof Nbt.ListTag) {
            for (final Nbt.Tag bt : ((Nbt.ListTag) blocksTag).values()) {
                if (!(bt instanceof Nbt.CompoundTag)) {
                    throw new IllegalArgumentException("template block entry is not a compound");
                }
                final Nbt.CompoundTag bc = (Nbt.CompoundTag) bt;
                final Nbt.Tag pos = bc.get("pos");
                if (pos == null || listSize(pos) < 3) {
                    throw new IllegalArgumentException("template block has no pos");
                }
                final int x = listInt(pos, 0, "pos");
                final int y = listInt(pos, 1, "pos");
                final int z = listInt(pos, 2, "pos");
                if (x < 0 || y < 0 || z < 0 || x >= t.sx || y >= t.sy || z >= t.sz) {
                    throw new IllegalArgumentException("template block pos outside size: "
                            + x + "," + y + "," + z);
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
                t.blocks.add(new BlockEntry(x, y, z, state, bc.get("nbt") != null));
            }
        }
        return t;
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

    private static Integer parseCoord(final CommandSender sender, final String token,
                                      final int axis) {
        if (token == null || token.isEmpty()) {
            return null;
        }
        if (token.charAt(0) == '~') {
            if (!(sender instanceof Player)) {
                return null;
            }
            final Location loc = ((Player) sender).getLocation();
            final double raw = axis == 0 ? loc.getX() : (axis == 1 ? loc.getY() : loc.getZ());
            final int base = (int) Math.floor(raw);
            if (token.length() == 1) {
                return Integer.valueOf(base);
            }
            try {
                return Integer.valueOf(base + Integer.parseInt(token.substring(1)));
            } catch (final NumberFormatException ex) {
                return null;
            }
        }
        if (token.charAt(0) == '^') {
            return null;
        }
        try {
            return Integer.valueOf(Integer.parseInt(token));
        } catch (final NumberFormatException ex) {
            return null;
        }
    }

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

    private static String rotateFacing(final String facing, final int rotation, final int mirror) {
        String f = facing;
        if (mirror == MIRROR_LEFT_RIGHT) {
            if ("north".equals(f)) {
                f = "south";
            } else if ("south".equals(f)) {
                f = "north";
            }
        } else if (mirror == MIRROR_FRONT_BACK) {
            if ("east".equals(f)) {
                f = "west";
            } else if ("west".equals(f)) {
                f = "east";
            }
        }
        switch (rotation) {
            case ROT_CW90:
                switch (f) {
                    case "north": return "east";
                    case "east": return "south";
                    case "south": return "west";
                    case "west": return "north";
                    default: return f;
                }
            case ROT_180:
                switch (f) {
                    case "north": return "south";
                    case "south": return "north";
                    case "east": return "west";
                    case "west": return "east";
                    default: return f;
                }
            case ROT_CCW90:
                switch (f) {
                    case "north": return "west";
                    case "west": return "south";
                    case "south": return "east";
                    case "east": return "north";
                    default: return f;
                }
            default:
                return f;
        }
    }

    /** 变换 palette 属性（常见属性真实变换；其它属性原样保留）。 */
    private static Map<String, String> transformProps(final Map<String, String> props,
                                                      final int rotation, final int mirror) {
        if (props.isEmpty() || (rotation == ROT_NONE && mirror == MIRROR_NONE)) {
            return props;
        }
        final Map<String, String> out = new LinkedHashMap<String, String>();
        for (final Map.Entry<String, String> e : props.entrySet()) {
            final String key = e.getKey();
            final String value = e.getValue();
            switch (key) {
                case "facing":
                    out.put(key, rotateFacing(value, rotation, mirror));
                    break;
                case "axis": {
                    if ((rotation == ROT_CW90 || rotation == ROT_CCW90) && !"y".equals(value)) {
                        out.put(key, "x".equals(value) ? "z" : "x");
                    } else {
                        out.put(key, value);
                    }
                    break;
                }
                case "rotation": {
                    int r;
                    try {
                        r = Integer.parseInt(value);
                    } catch (final NumberFormatException ex) {
                        out.put(key, value);
                        break;
                    }
                    if (mirror == MIRROR_LEFT_RIGHT) {
                        r = (8 - r) & 15;
                    } else if (mirror == MIRROR_FRONT_BACK) {
                        r = (-r) & 15;
                    }
                    if (rotation == ROT_CW90) {
                        r = (r + 4) & 15;
                    } else if (rotation == ROT_CCW90) {
                        r = (r + 12) & 15;
                    } else if (rotation == ROT_180) {
                        r = (r + 8) & 15;
                    }
                    out.put(key, Integer.toString(r));
                    break;
                }
                case "shape": {
                    // 楼梯/铁轨 shape：旋转时 facing 已转；楼梯角形状近似（左/右互换），直形不变。
                    String s = value;
                    if (mirror != MIRROR_NONE) {
                        switch (s) {
                            case "inner_left": s = "inner_right"; break;
                            case "inner_right": s = "inner_left"; break;
                            case "outer_left": s = "outer_right"; break;
                            case "outer_right": s = "outer_left"; break;
                            default: break;
                        }
                    }
                    out.put(key, s);
                    break;
                }
                default:
                    out.put(key, value);
            }
        }
        return out;
    }

    private static String paletteToken(final PaletteEntry entry, final int rotation,
                                       final int mirror) {
        final Map<String, String> props = transformProps(entry.props, rotation, mirror);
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
        String s = raw.trim().toLowerCase(Locale.ROOT);
        if (s.indexOf(':') < 0) {
            s = "minecraft:" + s;
        }
        return s.matches("[a-z0-9_.-]+:[a-z0-9_./-]+") ? s : null;
    }

    private boolean template(final CommandSender sender, final String[] args) {
        // args: [0]=template [1]=id [2..4]=pos [5]=rotation [6]=mirror [7]=integrity
        //       [8]=seed [9]=strict
        if (args.length < 2 || args.length > 10) {
            return CommandSupport.usage(sender, this);
        }
        final String norm = normalizeId(args[1]);
        if (norm == null) {
            return CommandSupport.error(sender, "There is no template with id \"" + args[1] + "\"");
        }
        int originX;
        int originY;
        int originZ;
        if (args.length >= 5) {
            final Integer x = parseCoord(sender, args[2], 0);
            final Integer y = parseCoord(sender, args[3], 1);
            final Integer z = parseCoord(sender, args[4], 2);
            if (x == null || y == null || z == null) {
                if (!(sender instanceof Player) && args[2] != null && args[2].startsWith("~")) {
                    return CommandSupport.error(sender, "Relative coordinates (~) require a player"
                            + " sender (console has no position): " + args[2]);
                }
                return CommandSupport.error(sender, "Invalid position: " + args[2] + " "
                        + args[3] + " " + args[4]);
            }
            originX = x.intValue();
            originY = y.intValue();
            originZ = z.intValue();
        } else {
            final World w = CommandSupport.world(sender);
            if (sender instanceof Player) {
                final Location loc = ((Player) sender).getLocation();
                originX = (int) Math.floor(loc.getX());
                originY = (int) Math.floor(loc.getY());
                originZ = (int) Math.floor(loc.getZ());
            } else if (w != null) {
                try {
                    final Location spawn = w.getSpawnLocation();
                    originX = (int) Math.floor(spawn.getX());
                    originY = (int) Math.floor(spawn.getY());
                    originZ = (int) Math.floor(spawn.getZ());
                } catch (final RuntimeException ex) {
                    return CommandSupport.error(sender, "A position is required (no source"
                            + " position is available for this sender).");
                }
            } else {
                return CommandSupport.error(sender, "No world is available.");
            }
        }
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
        final TemplateSource source = findTemplate(norm);
        if (source == null) {
            return CommandSupport.error(sender, "There is no template with id \"" + norm + "\"");
        }
        final Template t;
        try {
            t = parseTemplate(norm, source.bytes);
        } catch (final IllegalArgumentException ex) {
            return CommandSupport.error(sender, "Failed to load template \"" + norm + "\": "
                    + ex.getMessage());
        }
        final int[] size = transformedSize(t, rotation, mirror);
        final int maxX = originX + size[0] - 1;
        final int maxY = originY + size[1] - 1;
        final int maxZ = originZ + size[2] - 1;
        // 区块/世界范围校验（模板包围盒四角 + 每区块角落代表点）。
        final String posErr = BlockStates.positionError(world, originX, originY, originZ);
        if (posErr != null) {
            return CommandSupport.error(sender, posErr);
        }
        final int c0x = originX >> 4;
        final int c1x = maxX >> 4;
        final int c0z = originZ >> 4;
        final int c1z = maxZ >> 4;
        for (int cz = c0z; cz <= c1z; cz++) {
            for (int cx = c0x; cx <= c1x; cx++) {
                final String err = BlockStates.positionError(world, cx << 4,
                        Math.max(-64, Math.min(319, originY)), cz << 4);
                if (err != null) {
                    return CommandSupport.error(sender, err);
                }
            }
        }
        // palette 预解析（strict 时先全量校验，失败则不写任何方块）。
        final int[] resolvedStates = new int[t.palette.size()];
        final int[] stateOrigin = new int[t.palette.size()]; // 0=exact,1=base fallback,-1=invalid
        final String[] invalidPalette = new String[1];
        int paletteFallbacks = 0;
        for (int i = 0; i < t.palette.size(); i++) {
            final PaletteEntry pe = t.palette.get(i);
            final String token = paletteToken(pe, rotation, mirror);
            int state = -1;
            int origin = -1;
            try {
                final BlockStates.Resolved r = BlockStates.resolve(token);
                state = r.state;
                origin = 0;
            } catch (final BlockStates.BlockStateException exactFailed) {
                if (!pe.props.isEmpty() && !token.equals(pe.name)) {
                    try {
                        final BlockStates.Resolved r = BlockStates.resolve(pe.name);
                        state = r.state;
                        origin = 1;
                    } catch (final BlockStates.BlockStateException baseFailed) {
                        state = -1;
                    }
                }
            }
            resolvedStates[i] = state;
            stateOrigin[i] = origin;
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
        final Random rnd = integrity < 1.0f ? new Random(seed) : null;
        int placed = 0;
        int skippedUnknown = 0;
        int skippedIntegrity = 0;
        int skippedWrite = 0;
        int nbtIgnored = 0;
        for (final BlockEntry b : t.blocks) {
            final int[] local = transformPos(t, b.x, b.y, b.z, rotation, mirror);
            final int wx = originX + local[0];
            final int wy = originY + local[1];
            final int wz = originZ + local[2];
            if (rnd != null && rnd.nextFloat() > integrity) {
                skippedIntegrity++;
                continue;
            }
            final int state = resolvedStates[b.state];
            if (state < 0) {
                skippedUnknown++;
                continue;
            }
            final Block block = world.getBlockAt(wx, wy, wz);
            if (!(block instanceof McBlock)) {
                skippedWrite++;
                continue;
            }
            try {
                if (((McBlock) block).setBlockState(state, false)) {
                    placed++;
                    if (b.hasNbt) {
                        nbtIgnored++;
                    }
                } else {
                    skippedWrite++;
                }
            } catch (final RuntimeException ex) {
                skippedWrite++;
            }
        }
        if (placed == 0 && !t.blocks.isEmpty()) {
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
        if (skippedWrite > 0) {
            if (notes.length() > 0) {
                notes.append("; ");
            }
            notes.append(skippedWrite).append(" block(s) not written (world rejected the write)");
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

    @Override
    public boolean execute(final CommandSender sender, final String label, final String[] args) {
        if (args == null || args.length < 1) {
            return CommandSupport.usage(sender, this);
        }
        switch (CommandSupport.lower(args[0])) {
            case "template":
                return template(sender, args);
            case "feature":
                return CommandSupport.error(sender, "Feature placement is not implemented by this"
                        + " runtime: there is no configured-feature registry or vanilla feature"
                        + " source; only /place template is implemented (world datapacks and"
                        + " mod-jar structure templates).");
            case "jigsaw":
                return CommandSupport.error(sender, "Jigsaw placement is not implemented by this"
                        + " runtime: there is no template-pool/jigsaw registry; only /place"
                        + " template is implemented (world datapacks and mod-jar structure"
                        + " templates).");
            case "structure":
                return CommandSupport.error(sender, "Structure placement is not implemented by"
                        + " this runtime: there is no structure-start/template-pool registry;"
                        + " only /place template is implemented (world datapacks and mod-jar"
                        + " structure templates).");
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
        if (args.length == 2 && "template".equalsIgnoreCase(args[0])) {
            final String prefix = args[1] == null ? "" : args[1].toLowerCase(Locale.ROOT);
            final List<String> out = new ArrayList<String>();
            for (final String id : templateIds()) {
                if (id.startsWith(prefix)) {
                    out.add(id);
                    if (out.size() >= 60) {
                        break;
                    }
                }
            }
            return out;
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
