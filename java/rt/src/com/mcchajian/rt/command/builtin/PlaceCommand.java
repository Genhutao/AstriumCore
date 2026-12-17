package com.mcchajian.rt.command.builtin;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ThreadLocalRandom;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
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
                + "|jigsaw <pool> <target> <max_depth> [pos]|structure <id> [pos]"
                + "|feature <id> [pos]>";
    }

    @Override
    public String description() {
        return "结构放置（template：数据包+模组 jar 模板；jigsaw/structure：模组 jar 模板池与"
                + "拼图结构 JSON 真实装配；feature 明确未实现）";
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
                final Nbt.Tag nbtTag = bc.get("nbt");
                final Nbt.CompoundTag blockNbt =
                        (nbtTag instanceof Nbt.CompoundTag) ? (Nbt.CompoundTag) nbtTag : null;
                t.blocks.add(new BlockEntry(x, y, z, state, blockNbt));
            }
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
                    if (b.nbt != null) {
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

    // ---------------------------------------------------------------- 世界生成 JSON 索引

    /** mod jar worldgen JSON 索引：kind|id -> {jar, entry}（template_pool / structure）。 */
    private static Map<String, String[]> modWorldgenIndex;

    private static synchronized Map<String, String[]> modWorldgen() {
        if (modWorldgenIndex != null) {
            return modWorldgenIndex;
        }
        final Map<String, String[]> out = new TreeMap<String, String[]>();
        try {
            for (final Path jar : ModLoader.loadedJarPaths()) {
                if (jar == null || !Files.isRegularFile(jar)) {
                    continue;
                }
                try (ZipFile zf = new ZipFile(jar.toFile())) {
                    final java.util.Enumeration<? extends ZipEntry> en = zf.entries();
                    while (en.hasMoreElements()) {
                        final ZipEntry ze = en.nextElement();
                        final String n = ze.getName();
                        if (ze.isDirectory() || !n.endsWith(".json") || !n.startsWith("data/")) {
                            continue;
                        }
                        final String rest = n.substring("data/".length());
                        final int slash = rest.indexOf('/');
                        if (slash <= 0) {
                            continue;
                        }
                        final String ns = rest.substring(0, slash);
                        final String tail = rest.substring(slash + 1);
                        String kind = null;
                        String path = null;
                        if (tail.startsWith("worldgen/template_pool/")) {
                            kind = "template_pool";
                            path = tail.substring("worldgen/template_pool/".length());
                        } else if (tail.startsWith("worldgen/structure/")) {
                            kind = "structure";
                            path = tail.substring("worldgen/structure/".length());
                        }
                        if (kind == null || path.length() <= 5) {
                            continue;
                        }
                        final String key = kind + "|" + ns + ":"
                                + path.substring(0, path.length() - 5);
                        if (!out.containsKey(key)) {
                            out.put(key, new String[] {jar.toString(), n});
                        }
                    }
                } catch (final IOException ignored) {
                    // 单个 jar 不可读：跳过
                }
            }
        } catch (final RuntimeException ignored) {
            // 独立 JVM 无模组
        }
        modWorldgenIndex = Collections.unmodifiableMap(out);
        return modWorldgenIndex;
    }

    private static Path datapackWorldgenFile(final Path world, final String ns, final String kind,
                                             final String path) {
        final Path dp = world.resolve("datapacks");
        if (!Files.isDirectory(dp)) {
            return null;
        }
        try (java.util.stream.Stream<Path> packs = Files.list(dp)) {
            for (final Path pack : (Iterable<Path>) packs::iterator) {
                if (!Files.isDirectory(pack)) {
                    continue;
                }
                final Path f = pack.resolve("data").resolve(ns).resolve("worldgen").resolve(kind)
                        .resolve(path + ".json");
                if (Files.isRegularFile(f)) {
                    return f;
                }
            }
        } catch (final IOException ignored) {
            // 数据包目录不可读
        }
        return null;
    }

    /** 读取 worldgen JSON 文本（世界数据包 + 已加载模组 jar）；不存在返回 null。 */
    private static String findWorldgenJson(final String kind, final String id) {
        final int colon = id.indexOf(':');
        if (colon <= 0) {
            return null;
        }
        final String ns = id.substring(0, colon);
        final String path = id.substring(colon + 1);
        final Path world = worldDir();
        if (world != null) {
            final Path file = datapackWorldgenFile(world, ns, kind, path);
            if (file != null) {
                try {
                    return Files.readString(file, StandardCharsets.UTF_8);
                } catch (final IOException ignored) {
                    // 回退模组 jar
                }
            }
        }
        final String[] ref = modWorldgen().get(kind + "|" + id);
        if (ref != null) {
            try (ZipFile zf = new ZipFile(ref[0])) {
                final ZipEntry ze = zf.getEntry(ref[1]);
                if (ze != null) {
                    try (InputStream in = zf.getInputStream(ze)) {
                        return new String(in.readAllBytes(), StandardCharsets.UTF_8);
                    }
                }
            } catch (final IOException ignored) {
                // 报不存在
            }
        }
        return null;
    }

    /** kind（template_pool / structure）的全部 id（数据包 + 模组 jar），供补全。 */
    private static List<String> worldgenIds(final String kind) {
        final java.util.TreeSet<String> ids = new java.util.TreeSet<String>();
        for (final Map.Entry<String, String[]> e : modWorldgen().entrySet()) {
            if (e.getKey().startsWith(kind + "|")) {
                ids.add(e.getKey().substring(kind.length() + 1));
            }
        }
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
                            for (final Path nsDir : (Iterable<Path>) nss::iterator) {
                                final Path root = nsDir.resolve("worldgen").resolve(kind);
                                if (!Files.isDirectory(root)) {
                                    continue;
                                }
                                try (java.util.stream.Stream<Path> files = Files.walk(root)) {
                                    for (final Path f : (Iterable<Path>) files::iterator) {
                                        if (!f.getFileName().toString().endsWith(".json")) {
                                            continue;
                                        }
                                        final String rel = root.relativize(f).toString()
                                                .replace('\\', '/');
                                        ids.add(nsDir.getFileName() + ":"
                                                + rel.substring(0, rel.length() - 5));
                                    }
                                } catch (final IOException ignored) {
                                    // 跳过
                                }
                            }
                        } catch (final IOException ignored) {
                            // 跳过
                        }
                    }
                } catch (final IOException ignored) {
                    // 跳过
                }
            }
        }
        return new ArrayList<String>(ids);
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

    private static Pool loadPool(final String id) {
        final String text = findWorldgenJson("template_pool", id);
        if (text == null) {
            return null;
        }
        try {
            final JsonObject root = JsonParser.parseString(text).getAsJsonObject();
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
                    if (eo.has("weight") && eo.get("weight").isJsonPrimitive()) {
                        weight = eo.get("weight").getAsInt();
                    }
                    if (weight <= 0) {
                        continue;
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
                    p.elements.add(pe);
                }
            }
            return p;
        } catch (final RuntimeException ex) {
            return null;
        }
    }

    /** 池 + fallback 链（最多 8 层）；只有可用（single_pool_element 且带 location）元素才算非空。 */
    private static Pool resolvePool(final String rawId) {
        String id = normalizeId(rawId);
        if (id == null) {
            return null;
        }
        final Set<String> seen = new HashSet<String>();
        for (int depth = 0; depth < 8; depth++) {
            if (id == null || "minecraft:empty".equals(id) || !seen.add(id)) {
                return null;
            }
            final Pool p = loadPool(id);
            if (p == null) {
                return null;
            }
            for (final PoolElement e : p.elements) {
                if (supportedElement(e) && e.location != null && !e.location.isEmpty()) {
                    return p;
                }
            }
            id = normalizeId(p.fallback);
        }
        return null;
    }

    /** 加权候选表（权重重复，上限 32 份/元素、总数 64，防异常权重爆炸）。 */
    private static List<PoolElement> weightedCandidates(final Pool pool, final int maxCount) {
        final List<PoolElement> out = new ArrayList<PoolElement>();
        for (final PoolElement e : pool.elements) {
            if (!supportedElement(e) || e.location == null || e.location.isEmpty()) {
                continue;
            }
            final int reps = Math.min(Math.max(e.weight, 1), 32);
            for (int i = 0; i < reps && out.size() < maxCount; i++) {
                out.add(e);
            }
        }
        return out;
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

    private static String piecePositionError(final World world, final int ox, final int oy,
                                             final int oz, final int sx, final int sy,
                                             final int sz) {
        String err = BlockStates.positionError(world, ox, oy, oz);
        if (err != null) {
            return err;
        }
        err = BlockStates.positionError(world, ox + sx - 1, oy + sy - 1, oz + sz - 1);
        if (err != null) {
            return err;
        }
        final int c0x = ox >> 4;
        final int c1x = (ox + sx - 1) >> 4;
        final int c0z = oz >> 4;
        final int c1z = (oz + sz - 1) >> 4;
        for (int cz = c0z; cz <= c1z; cz++) {
            for (int cx = c0x; cx <= c1x; cx++) {
                final String e2 = BlockStates.positionError(world, cx << 4,
                        Math.max(-64, Math.min(319, oy)), cz << 4);
                if (e2 != null) {
                    return e2;
                }
            }
        }
        return null;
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
        String error; // null=ok; no-pool / no-start / failed
        int pieces;
        int blocks;
        int skippedOutside;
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

    /**
     * 放置一个拼图片：实体块真实写入；空气 cell 跳过（不挖空）；jigsaw 块按其 NBT final_state
     * 替换（默认 air → 跳过；非 air 如 gold_block/ladder 写入）。返回写入是否无异常。
     */
    private static boolean placePiece(final World world, final Template t, final int ox,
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
            final Block block = world.getBlockAt(wx, wy, wz);
            if (!(block instanceof McBlock)) {
                continue;
            }
            try {
                if (((McBlock) block).setBlockState(state, false)) {
                    a.blocks++;
                }
            } catch (final RuntimeException ignored) {
                // 单个方块写入被拒绝：跳过（继续其余方块）
            }
        }
        if (a.notes.size() < 12) {
            a.notes.add(label + "@" + ox + "," + oy + "," + oz + " rot=" + rotationName(rot));
        }
        return true;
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
        final TemplateSource src = findTemplate(loc);
        if (src == null) {
            a.skippedUnsupported++;
            return null;
        }
        try {
            return parseTemplate(loc, src.bytes);
        } catch (final IllegalArgumentException ex) {
            a.skippedUnsupported++;
            return null;
        }
    }

    /**
     * 拼图装配核心。返回 {@link Assembly}：error=null 成功；no-pool（池不存在）；no-start
     * （start 模板里没有名为 target 的 jigsaw）；failed。start 旋转固定 none（确定性；原版随机），
     * 子片旋转取首个满足 canAttach 的朝向；子片 bbox 必须完全在已装载区域；上限 48 片 / 20000 块。
     */
    private static Assembly assemble(final World world, final String poolId, final String target,
                                     final int maxDepth, final int givenX, final int givenY,
                                     final int givenZ) {
        final Assembly a = new Assembly();
        final Pool startPool = resolvePool(poolId);
        if (startPool == null) {
            a.error = (findWorldgenJson("template_pool", poolId) == null) ? "no-pool" : "failed";
            return a;
        }
        final java.util.Random rnd = ThreadLocalRandom.current();
        final List<PoolElement> startCands = weightedCandidates(startPool, 64);
        Collections.shuffle(startCands, rnd);
        Template startTpl = null;
        PoolElement startEl = null;
        for (final PoolElement e : startCands) {
            final Template t = loadElementTemplate(e, a);
            if (t != null) {
                startTpl = t;
                startEl = e;
                break;
            }
        }
        if (startTpl == null) {
            a.error = "failed";
            return a;
        }
        int ox = givenX;
        int oy = givenY;
        int oz = givenZ;
        if (target != null && !"minecraft:empty".equals(target)) {
            Jigsaw anchor = null;
            for (final Jigsaw j : startTpl.jigsaws) {
                if (target.equals(j.name)) {
                    anchor = j;
                    break;
                }
            }
            if (anchor == null) {
                a.error = "no-start";
                return a;
            }
            // start 旋转 none：锚点 jigsaw 世界坐标 = origin + local；令其等于命令 pos。
            ox -= anchor.x;
            oy -= anchor.y;
            oz -= anchor.z;
        }
        final int[] ssize = transformedSize(startTpl, ROT_NONE, MIRROR_NONE);
        final String startErr = piecePositionError(world, ox, oy, oz, ssize[0], ssize[1], ssize[2]);
        if (startErr != null) {
            a.error = "failed";
            a.skippedOutside++;
            return a;
        }
        placePiece(world, startTpl, ox, oy, oz, ROT_NONE, a,
                startEl.location != null ? startEl.location : startTpl.id);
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
                final Pool childPool = resolvePool(pj.pool);
                if (childPool == null) {
                    a.skippedUnsupported++;
                    continue;
                }
                final List<PoolElement> cands = weightedCandidates(childPool, 64);
                Collections.shuffle(cands, rnd);
                boolean attached = false;
                final int[] frontVec = dirVec(pFront);
                for (final PoolElement ce : cands) {
                    if (a.pieces >= MAX_PIECES || a.blocks >= MAX_ASSEMBLY_BLOCKS) {
                        a.capped = true;
                        break;
                    }
                    final Template childTpl = loadElementTemplate(ce, a);
                    if (childTpl == null) {
                        continue;
                    }
                    if (a.blocks + countSolidBlocks(childTpl) > MAX_ASSEMBLY_BLOCKS) {
                        a.capped = true;
                        continue;
                    }
                    for (final int crot : new int[] {ROT_NONE, ROT_CW90, ROT_180, ROT_CCW90}) {
                        Jigsaw match = null;
                        int[] matchLocal = null;
                        for (final Jigsaw cj : childTpl.jigsaws) {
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
                        if (piecePositionError(world, cox, coy, coz, csize[0], csize[1],
                                csize[2]) != null) {
                            a.skippedOutside++;
                            continue;
                        }
                        placePiece(world, childTpl, cox, coy, coz, crot, a,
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
        a.error = null;
        return a;
    }

    private static String assemblyNote(final Assembly a) {
        final StringBuilder sb = new StringBuilder();
        sb.append("(pieces=").append(a.pieces).append(", blocks=").append(a.blocks);
        if (a.skippedOutside > 0) {
            sb.append(", skipped_outside=").append(a.skippedOutside);
        }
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
     * 解析可选 pos（3 token，相对 ~ 仅玩家）；省略时用玩家所在方块 / 世界出生点；控制台省略且无
     * 世界抛 {@link IllegalArgumentException}（消息即回执）。args.length 必须等于 index 或 index+3。
     */
    private static int[] resolvePos(final CommandSender sender, final String[] args,
                                    final int index) {
        if (args.length == index) {
            if (sender instanceof Player) {
                final Location loc = ((Player) sender).getLocation();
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
        final Integer x = parseCoord(sender, args[index], 0);
        final Integer y = parseCoord(sender, args[index + 1], 1);
        final Integer z = parseCoord(sender, args[index + 2], 2);
        if (x == null || y == null || z == null) {
            if (!(sender instanceof Player) && args[index] != null && args[index].startsWith("~")) {
                throw new IllegalArgumentException("Relative coordinates (~) require a player"
                        + " sender (console has no position): " + args[index]);
            }
            throw new IllegalArgumentException("Invalid position: " + args[index] + " "
                    + args[index + 1] + " " + args[index + 2]);
        }
        return new int[] {x.intValue(), y.intValue(), z.intValue()};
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
        final Assembly a = assemble(world, poolId, target, depth.intValue(), pos[0], pos[1],
                pos[2]);
        if ("no-pool".equals(a.error)) {
            return CommandSupport.error(sender, "There is no template pool with type \""
                    + poolId + "\"");
        }
        if (a.error != null) {
            String extra = "";
            if ("no-start".equals(a.error)) {
                extra = " (no starting jigsaw named \"" + target + "\" in the start element)";
            } else if (a.skippedOutside > 0) {
                extra = " (start piece is outside loaded chunks / world bounds)";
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
        final String text = findWorldgenJson("structure", id);
        if (text == null) {
            return CommandSupport.error(sender, "There is no structure with type \"" + id + "\"");
        }
        final JsonObject root;
        try {
            root = JsonParser.parseString(text).getAsJsonObject();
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
        if (poolId == null || findWorldgenJson("template_pool", poolId) == null) {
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
        final Assembly a = assemble(world, poolId, startName, size, pos[0], pos[1], pos[2]);
        if (a.error != null) {
            return CommandSupport.error(sender, "Failed to place structure");
        }
        CommandSupport.send(sender, "Generated structure \"" + id + "\" at " + pos[0] + ", "
                + pos[1] + ", " + pos[2]);
        CommandSupport.send(sender, assemblyNote(a));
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
                        + " source; /place template (datapacks + mod-jar templates), /place"
                        + " jigsaw (mod-jar template pools) and /place structure (jigsaw"
                        + " structure JSON) are implemented.");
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
                || "structure".equalsIgnoreCase(args[0])
                || "jigsaw".equalsIgnoreCase(args[0]))) {
            final String prefix = args[1] == null ? "" : args[1].toLowerCase(Locale.ROOT);
            final List<String> ids;
            if ("structure".equalsIgnoreCase(args[0])) {
                ids = worldgenIds("structure");
            } else if ("jigsaw".equalsIgnoreCase(args[0])) {
                ids = worldgenIds("template_pool");
            } else {
                ids = templateIds();
            }
            final List<String> out = new ArrayList<String>();
            for (final String id : ids) {
                if (id.startsWith(prefix)) {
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
