package com.mcchajian.rt.permission;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * OP 数据源：读写服务器的 {@code ops.json}（Bukkit/vanilla 的真实管理员名单）。
 *
 * <p><b>这不是"编造权限"</b>：{@link org.bukkit.permissions.PermissibleBase#isOp()} 最终就是查这里，
 * {@code PermissionDefault.OP}/{@code NOT_OP} 的判定因此有真实来源。
 *
 * <h2>路径解析（优先级从高到低）</h2>
 * <ol>
 *   <li>系统属性 {@code -Dmcchajian.ops.json=<path>}；</li>
 *   <li>环境变量 {@code MCCHAJIAN_OPS_JSON=<path>}；</li>
 *   <li>默认 {@code <工作目录>/ops.json}（vanilla 服务器布局）。</li>
 * </ol>
 *
 * <h2>三种状态（必须可区分，禁止把"未配置"当成"没有人是 OP"）</h2>
 * <ul>
 *   <li>{@link Status#LOADED}：文件存在且解析成功；空数组 = 真实的"当前没有 OP"；</li>
 *   <li>{@link Status#UNCONFIGURED}：未配置路径，或显式路径/默认路径下文件不存在；
 *       首次查询时打印一行明确的 {@code [perm]} 日志，{@link #isOp} 返回 {@code false}
 *       （无数据源时"没有 OP"是安全默认，但日志已说明"未配置"）；<b>写操作会创建文件</b>
 *       （vanilla {@code op} 在文件缺失时同样是新建）；</li>
 *   <li><b>解析失败</b>：抛 {@link OpsJsonException}，<b>绝不</b>返回空列表冒充"没有 OP"。</li>
 * </ul>
 *
 * <h2>格式（P2-06 写回）</h2>
 * <pre>
 * [{"uuid":"069a79f4-...","name":"Alice","level":4,"bypassesPlayerLimit":false}]
 * </pre>
 * level 取值 0–4；vanilla 语义 {@code level > 0} 才是 OP（{@code level=0} 的条目不是 OP）。
 * 支持带/不带连字符的 UUID。重复的 UUID/name 视为歧义，明确报错。
 *
 * <h2>写回语义（读→改→写，绝不丢字段）</h2>
 * <ul>
 *   <li><b>原子写</b>：同目录 {@code <file>.tmp} → {@code FileChannel.force(true)} →
 *       {@code Files.move(ATOMIC_MOVE|REPLACE_EXISTING)}；正常路径不留 {@code .tmp}；</li>
 *   <li><b>保留未知字段</b>：解析时把每个条目的<b>全部字段原文</b>按出现顺序留在
 *       {@link Entry#rawFields()}，写回时未知字段逐字节原样输出（嵌套对象/数组也不丢）；
 *       已知字段（uuid/name/level/bypassesPlayerLimit）用当前真实值重新序列化；</li>
 *   <li><b>并发安全</b>：写路径按文件绝对路径加 {@link java.util.concurrent.locks.ReentrantLock}
 *       （跨实例互斥）；读路径无锁——全部走不可变 {@link Snapshot} 的 volatile 发布，
 *       因此 {@code hasPermission}/{@code isOp} 热路径不取锁；</li>
 *   <li><b>写前重读</b>：持锁后先重新解析磁盘内容（外部进程可能在两次操作之间改了文件），
 *       再改目标条目再写回——避免把别人的未知字段/其它 OP 覆盖掉；</li>
 *   <li><b>写失败不假装成功</b>：IO 失败抛 {@link OpsJsonException}，内存快照保持旧值，
 *       查询结果与磁盘仍然一致。</li>
 * </ul>
 *
 * <p>手写真实实现（P<em>权限系统</em> / L-P2-06）。
 */
public final class OpsJsonSource {

    /** 显式指定 ops.json 路径的环境变量。 */
    public static final String ENV_PATH = "MCCHAJIAN_OPS_JSON";
    /** 显式指定 ops.json 路径的系统属性名。 */
    public static final String PROP_PATH = "mcchajian.ops.json";
    /** 默认文件名（vanilla 服务器布局：工作目录下）。 */
    public static final String DEFAULT_FILE = "ops.json";

    /** 写回临时文件后缀（同目录 + 原子 rename）。 */
    public static final String TMP_SUFFIX = ".tmp";

    /** OP 数据源状态。 */
    public enum Status {
        /** 已加载真实 ops.json（条目数可为 0）。 */
        LOADED,
        /** 未配置/文件不存在：没有数据源（不是"没有 OP"）。 */
        UNCONFIGURED
    }

    /** 一条 OP 记录（不可变）。 */
    public static final class Entry {
        private final UUID uuid;
        private final String name;
        private final int level;
        private final boolean bypassesPlayerLimit;
        /** 该条目全部字段的原文（按文件中的出现顺序；已知字段的值由 typed 值重新生成）。 */
        private final Map<String, String> rawFields;

        public Entry(final UUID uuid, final String name, final int level,
                     final boolean bypassesPlayerLimit) {
            this(uuid, name, level, bypassesPlayerLimit, Collections.<String, String>emptyMap());
        }

        Entry(final UUID uuid, final String name, final int level,
              final boolean bypassesPlayerLimit, final Map<String, String> rawFields) {
            this.uuid = uuid;
            this.name = name;
            this.level = level;
            this.bypassesPlayerLimit = bypassesPlayerLimit;
            this.rawFields = rawFields;
        }

        /** 新建一条待写回条目（字段顺序固定：uuid/name/level/bypassesPlayerLimit）。 */
        static Entry created(final UUID uuid, final String name, final int level,
                             final boolean bypassesPlayerLimit) {
            final Map<String, String> raw = new LinkedHashMap<>();
            raw.put("uuid", "");
            raw.put("name", "");
            raw.put("level", "");
            raw.put("bypassesPlayerLimit", "");
            return new Entry(uuid, name, level, bypassesPlayerLimit, raw);
        }

        /** 同一条目的 level 更新（保留未知字段与原始字段顺序）。 */
        Entry withLevel(final int newLevel) {
            return new Entry(uuid, name, newLevel, bypassesPlayerLimit, rawFields);
        }

        public UUID getUuid() {
            return uuid;
        }

        public String getName() {
            return name;
        }

        /** OP 等级（0–4；{@code > 0} 视为 OP）。 */
        public int getLevel() {
            return level;
        }

        public boolean bypassesPlayerLimit() {
            return bypassesPlayerLimit;
        }

        /** vanilla 语义：{@code level > 0} 才是 OP。 */
        public boolean isOp() {
            return level > 0;
        }

        /**
         * 全部字段原文（只读、按文件出现顺序）。键 = 原字段名；值 = 原始 JSON 文本
         * （已知字段的值仅作占位，写回时以 typed 值为准）。
         *
         * @return 字段名 → 原文（未知字段在写回时逐字节保留）
         */
        public Map<String, String> rawFields() {
            return rawFields;
        }

        @Override
        public String toString() {
            return "OpsEntry{name=" + name + ", uuid=" + uuid + ", level=" + level
                    + ", bypassesPlayerLimit=" + bypassesPlayerLimit + "}";
        }
    }

    /** ops.json 解析/加载/写回失败（明确错误，绝不降级为空列表）。 */
    public static final class OpsJsonException extends IllegalStateException {
        private static final long serialVersionUID = 1L;

        public OpsJsonException(final String message) {
            super(message);
        }

        public OpsJsonException(final String message, final Throwable cause) {
            super(message, cause);
        }
    }

    /** 不可变读快照（volatile 发布，读路径零锁）。 */
    private static final class Snapshot {
        final Status status;
        final String detail;
        final List<Entry> entries;
        final Map<UUID, Entry> byUuid;
        final Map<String, Entry> byName;

        Snapshot(final Status status, final String detail, final List<Entry> entries) {
            this.status = status;
            this.detail = detail;
            this.entries = Collections.unmodifiableList(entries);
            final Map<UUID, Entry> uuidIndex = new HashMap<>(entries.size() * 2 + 4);
            final Map<String, Entry> nameIndex = new HashMap<>(entries.size() * 2 + 4);
            for (final Entry entry : entries) {
                uuidIndex.put(entry.uuid, entry);
                nameIndex.put(entry.name.toLowerCase(Locale.ROOT), entry);
            }
            this.byUuid = uuidIndex;
            this.byName = nameIndex;
        }
    }

    /** 跨实例写互斥锁表（按规范化绝对路径）。 */
    private static final Map<Path, Object> WRITE_LOCKS = new ConcurrentHashMap<>();

    private final Path path;
    /** 是否允许写回磁盘（{@code fromText}/{@code unconfigured(detail)} = false）。 */
    private final boolean writable;
    private volatile Snapshot snapshot;

    private OpsJsonSource(final Path path, final boolean writable,
                          final Status status, final String detail, final List<Entry> entries) {
        this.path = path;
        this.writable = writable;
        this.snapshot = new Snapshot(status, detail, entries);
    }

    // ------------------------------------------------------------------
    // 加载
    // ------------------------------------------------------------------

    /**
     * 按"系统属性 → 环境变量 → 默认 ./ops.json"解析路径并加载。
     *
     * <p>文件不存在 → {@link Status#UNCONFIGURED}（含明确 detail）；解析失败 → 抛异常。
     */
    public static OpsJsonSource loadFromConfiguration() {
        final String prop = System.getProperty(PROP_PATH);
        final String env = System.getenv(ENV_PATH);
        if (prop != null && !prop.trim().isEmpty()) {
            return load(Paths.get(prop.trim()), "系统属性 -D" + PROP_PATH);
        }
        if (env != null && !env.trim().isEmpty()) {
            return load(Paths.get(env.trim()), "环境变量 " + ENV_PATH);
        }
        return load(Paths.get(DEFAULT_FILE), "默认路径 <工作目录>/" + DEFAULT_FILE);
    }

    /**
     * 从指定路径加载（可写回）。
     *
     * @param file    ops.json 路径
     * @param source  该路径来自哪里（用于日志/错误定位）
     * @throws OpsJsonException 文件存在但内容非法
     */
    public static OpsJsonSource load(final Path file, final String source) {
        if (file == null) {
            throw new IllegalArgumentException("ops.json 路径不能为 null");
        }
        final Path absolute = file.toAbsolutePath().normalize();
        if (!Files.exists(absolute)) {
            final String detail = "OP 数据源未配置：" + source + " 指向的 " + absolute
                    + " 不存在（isOp() 安全返回 false；首次 op 写操作会创建该文件）";
            log(detail);
            return new OpsJsonSource(absolute, true, Status.UNCONFIGURED, detail,
                    new ArrayList<Entry>());
        }
        if (Files.isDirectory(absolute)) {
            throw new OpsJsonException("ops.json 路径是目录而不是文件: " + absolute);
        }
        final List<Entry> parsed = readEntries(absolute);
        log("OP 数据源已加载：" + absolute + " entries=" + parsed.size());
        return new OpsJsonSource(absolute, true, Status.LOADED, "已加载", parsed);
    }

    /** 用一段 JSON 文本构造（测试/诊断用；<b>不可写回</b>：无文件路径，写入明确抛 UOE）。 */
    public static OpsJsonSource fromText(final String json, final String pathLabel) {
        final List<Entry> parsed = parse(json, Paths.get(pathLabel == null ? "<text>" : pathLabel));
        return new OpsJsonSource(null, false, Status.LOADED, "已加载（文本）", parsed);
    }

    /** 未配置数据源（测试/降级路径显式构造；<b>不可写回</b>）。 */
    public static OpsJsonSource unconfigured(final String detail) {
        return new OpsJsonSource(null, false, Status.UNCONFIGURED, detail,
                new ArrayList<Entry>());
    }

    // ------------------------------------------------------------------
    // 查询
    // ------------------------------------------------------------------

    /** 数据源状态。 */
    public Status getStatus() {
        return snapshot.status;
    }

    /** 是否已从真实 ops.json 加载（或写回后文件已存在）。 */
    public boolean isConfigured() {
        return snapshot.status == Status.LOADED;
    }

    /** 数据源文件路径；不可写回的文本源为 null。 */
    public Path getPath() {
        return path;
    }

    /** 状态说明（未配置时写明缺什么）。 */
    public String getDetail() {
        return snapshot.detail;
    }

    /** 全部 OP 条目（只读快照视图）。 */
    public List<Entry> getEntries() {
        return snapshot.entries;
    }

    /** 条目数。 */
    public int size() {
        return snapshot.entries.size();
    }

    /**
     * 是否为 OP：优先按 UUID 命中，未命中再按名字（不区分大小写）。
     *
     * @param name 玩家名（可 null）
     * @param uuid 玩家 UUID（可 null）
     * @return {@code true} 表示命中且 {@code level > 0}
     */
    public boolean isOp(final String name, final UUID uuid) {
        final Entry entry = find(name, uuid);
        return entry != null && entry.isOp();
    }

    /**
     * 查找 OP 条目。
     *
     * @return 命中条目；未命中或未配置返回 {@code null}
     */
    // The operator can normalize its immutable name once. Always read the
    // current snapshot, including when a previously unknown user is promoted.
    boolean isOpCanonical(final String canonicalName, final UUID uuid) {
        final Entry entry = lookup(canonicalName, uuid, true);
        return entry != null && entry.isOp();
    }

    public Entry find(final String name, final UUID uuid) {
        return lookup(name, uuid, false);
    }

    private Entry lookup(final String name, final UUID uuid, final boolean canonical) {
        final Snapshot data = snapshot;
        if (uuid != null) {
            final Entry byId = data.byUuid.get(uuid);
            if (byId != null) {
                return byId;
            }
        }
        if (name != null) {
            return data.byName.get(canonical ? name : name.toLowerCase(Locale.ROOT));
        }
        return null;
    }

    // ------------------------------------------------------------------
    // 写（持久化：原子写 + 保未知字段 + mutex）
    // ------------------------------------------------------------------

    /**
     * 设置 OP 状态并持久化到 {@code ops.json}。
     *
     * <p>真实 Bukkit 语义：{@code true} = 加入管理员名单（level 4，若条目已存在则升级且
     * 保留原有未知字段）；{@code false} = 从名单移除（不存在则无操作、不写文件）。
     *
     * @param name  玩家名（非 null 且非空）
     * @param uuid  玩家 UUID（可 null；null 时按名字查/以离线 UUID 新建）
     * @param value true=设为 OP，false=移除
     * @throws OpsJsonException           读写失败
     * @throws UnsupportedOperationException 本数据源无文件路径（{@code fromText}/{@code unconfigured}）
     */
    public void setOp(final String name, final UUID uuid, final boolean value) {
        if (name == null || name.trim().isEmpty()) {
            throw new IllegalArgumentException("setOp 需要玩家名");
        }
        if (!mutate(name.trim(), uuid, value)) {
            return; // 无变化：不写盘（deop 一个本来不是 OP 的人 = no-op）
        }
    }

    /** {@link #setOp} 的语义化别名：加入管理员名单（level 4）。 */
    public void addOp(final String name, final UUID uuid) {
        setOp(name, uuid, true);
    }

    /** {@link #setOp} 的语义化别名：从管理员名单移除。 */
    public void removeOp(final String name, final UUID uuid) {
        setOp(name, uuid, false);
    }

    /**
     * 持锁执行"写前重读 → 修改 → 序列化 → 原子写 → 发布快照"。
     *
     * @return 是否发生了实际变化（false = 未写盘）
     */
    private boolean mutate(final String name, final UUID uuid, final boolean value) {
        final Path file = this.path;
        if (!writable || file == null) {
            throw new UnsupportedOperationException(
                    "not implemented: ops.json 写回（当前 OpsJsonSource 无文件路径："
                            + "fromText/unconfigured 源按契约拒绝假装持久化）");
        }
        final Object lock = WRITE_LOCKS.computeIfAbsent(file, k -> new Object());
        synchronized (lock) {
            // 写前重读：外部进程可能已修改文件；基于磁盘真实内容做读→改→写。
            final Snapshot base = Files.exists(file)
                    ? new Snapshot(Status.LOADED, "已加载", readEntries(file))
                    : new Snapshot(Status.UNCONFIGURED, snapshot.detail, new ArrayList<Entry>());
            final Entry existing = findIn(base, name, uuid);
            final List<Entry> next = new ArrayList<>(base.entries);
            boolean changed = false;
            if (value) {
                if (existing != null) {
                    if (existing.level != 4) {
                        next.set(indexOf(next, existing), existing.withLevel(4));
                        changed = true;
                    }
                    // 已是 level 4：vanilla op 对"已 OP 的人"不改文件（避免无意义写盘）
                } else {
                    final UUID id = (uuid != null) ? uuid : UUID.nameUUIDFromBytes(
                            ("OfflinePlayer:" + name).getBytes(StandardCharsets.UTF_8));
                    next.add(Entry.created(id, name, 4, false));
                    changed = true;
                }
            } else {
                if (existing == null) {
                    return false;
                }
                next.remove(indexOf(next, existing));
                changed = true;
            }
            if (!changed) {
                return false;
            }
            final String text = serialize(next);
            try {
                writeAtomic(file, text);
            } catch (final IOException ex) {
                throw new OpsJsonException("写回 ops.json 失败: " + file + "（" + ex + "）", ex);
            }
            final String detail = (base.status == Status.LOADED)
                    ? "已加载" : "已加载（首次写回创建文件）";
            snapshot = new Snapshot(Status.LOADED, detail, next);
            log("ops.json 写回：" + file + " name=" + name + " op=" + value
                    + " entries=" + next.size());
            return true;
        }
    }

    private static int indexOf(final List<Entry> entries, final Entry target) {
        for (int i = 0; i < entries.size(); i++) {
            if (entries.get(i) == target) {
                return i;
            }
        }
        throw new IllegalStateException("快照内部不一致：目标条目不在列表中");
    }

    private static Entry findIn(final Snapshot data, final String name, final UUID uuid) {
        if (uuid != null) {
            final Entry byId = data.byUuid.get(uuid);
            if (byId != null) {
                return byId;
            }
        }
        return data.byName.get(name.toLowerCase(Locale.ROOT));
    }

    // ------------------------------------------------------------------
    // 原子写
    // ------------------------------------------------------------------

    /**
     * 原子写文件：同目录 {@code <name>.tmp} → force → rename。
     *
     * <p>正常路径不残留 {@code .tmp}；失败路径也尽力删除临时文件。rename 优先
     * {@code ATOMIC_MOVE}，文件系统不支持时回退 {@code REPLACE_EXISTING}
     * （Windows NTFS 两者都支持原子替换）。
     */
    static void writeAtomic(final Path target, final String text) throws IOException {
        final Path parent = target.toAbsolutePath().normalize().getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        final Path tmp = target.resolveSibling(target.getFileName() + TMP_SUFFIX);
        try {
            final byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
            try (FileChannel channel = FileChannel.open(tmp, StandardOpenOption.CREATE,
                    StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING)) {
                final ByteBuffer buffer = ByteBuffer.wrap(bytes);
                while (buffer.hasRemaining()) {
                    channel.write(buffer);
                }
                channel.force(true); // 落盘后才 rename，避免 rename 后内容还在缓存
            }
            try {
                Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE,
                        StandardCopyOption.REPLACE_EXISTING);
            } catch (final AtomicMoveNotSupportedException notAtomic) {
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            try {
                Files.deleteIfExists(tmp);
            } catch (final IOException ignored) {
                // 删除失败不覆盖原始异常；正常成功路径下 tmp 已被 move 掉。
            }
        }
    }

    // ------------------------------------------------------------------
    // 序列化（读→改→写：未知字段逐字节保留）
    // ------------------------------------------------------------------

    private static final String[] KNOWN_FIELDS = {
            "uuid", "name", "level", "bypassesPlayerLimit"
    };

    /**
     * 把条目列表序列化为 ops.json 文本（vanilla 风格 2 空格缩进 + LF 结尾）。
     *
     * <p>每个条目按 {@link Entry#rawFields()} 的原始字段顺序输出：未知字段写回其原文
     * （嵌套对象/数组/字符串转义原样保留），已知字段用当前 typed 值重新生成。
     * 新建条目字段顺序固定为 uuid/name/level/bypassesPlayerLimit。
     */
    static String serialize(final List<Entry> entries) {
        final StringBuilder out = new StringBuilder(64 + entries.size() * 160);
        if (entries.isEmpty()) {
            out.append("[]\n");
            return out.toString();
        }
        out.append("[\n");
        for (int i = 0; i < entries.size(); i++) {
            final Entry entry = entries.get(i);
            out.append("  {\n");
            boolean first = true;
            for (final Map.Entry<String, String> field : entry.rawFields().entrySet()) {
                if (!first) {
                    out.append(",\n");
                }
                first = false;
                out.append("    ");
                appendJsonString(out, field.getKey());
                out.append(": ");
                appendFieldValue(out, field.getKey(), entry, field.getValue());
            }
            // 已知字段若不在原始字段表中（理论上只有"手写构造 Entry"才会发生）补齐。
            for (final String known : KNOWN_FIELDS) {
                if (entry.rawFields().containsKey(known)) {
                    continue;
                }
                if (!first) {
                    out.append(",\n");
                }
                first = false;
                out.append("    ");
                appendJsonString(out, known);
                out.append(": ");
                appendFieldValue(out, known, entry, "");
            }
            out.append('\n');
            out.append("  }");
            out.append((i + 1 < entries.size()) ? ",\n" : "\n");
        }
        out.append("]\n");
        return out.toString();
    }

    private static void appendFieldValue(final StringBuilder out, final String key,
                                         final Entry entry, final String raw) {
        switch (key) {
            case "uuid":
                appendJsonString(out, entry.uuid.toString());
                return;
            case "name":
                appendJsonString(out, entry.name);
                return;
            case "level":
                out.append(entry.level);
                return;
            case "bypassesPlayerLimit":
                out.append(entry.bypassesPlayerLimit);
                return;
            default:
                // 未知字段：原样输出 JSON 文本（保持嵌套/转义，不做二次加工）。
                out.append(raw);
        }
    }

    /** JSON 字符串转义（控制字符 → \\uXXXX；非 ASCII 原样 UTF-8 输出）。 */
    private static void appendJsonString(final StringBuilder out, final String value) {
        out.append('"');
        for (int i = 0; i < value.length(); i++) {
            final char ch = value.charAt(i);
            switch (ch) {
                case '"': out.append("\\\""); break;
                case '\\': out.append("\\\\"); break;
                case '\n': out.append("\\n"); break;
                case '\r': out.append("\\r"); break;
                case '\t': out.append("\\t"); break;
                case '\b': out.append("\\b"); break;
                case '\f': out.append("\\f"); break;
                default:
                    if (ch < 0x20) {
                        out.append("\\u");
                        out.append(String.format(Locale.ROOT, "%04x", Integer.valueOf(ch)));
                    } else {
                        out.append(ch);
                    }
            }
        }
        out.append('"');
    }

    // ------------------------------------------------------------------
    // JSON 解析（严格子集：数组 + 对象 + 字符串/整数/布尔；未知字段保留原文）
    // ------------------------------------------------------------------

    private static List<Entry> readEntries(final Path file) {
        final String text;
        try {
            text = new String(Files.readAllBytes(file), StandardCharsets.UTF_8);
        } catch (final IOException ex) {
            throw new OpsJsonException("读取 ops.json 失败: " + file + "（" + ex + "）", ex);
        }
        return parse(text, file);
    }

    private static List<Entry> parse(final String text, final Path pathLabel) {
        final Parser parser = new Parser(text, pathLabel);
        return parser.parseRoot();
    }

    private static final class Parser {
        private final String text;
        private final Path pathLabel;
        private int pos;

        Parser(final String text, final Path pathLabel) {
            this.text = (text == null) ? "" : text;
            this.pathLabel = pathLabel;
        }

        List<Entry> parseRoot() {
            final List<Entry> result = new ArrayList<>();
            skipWhitespace();
            expect('[', "顶层必须是 JSON 数组");
            skipWhitespace();
            if (peek() == ']') {
                pos++;
            } else {
                while (true) {
                    skipWhitespace();
                    result.add(parseEntry());
                    skipWhitespace();
                    final char ch = next("数组元素后需要 ',' 或 ']'");
                    if (ch == ']') {
                        break;
                    }
                    if (ch != ',') {
                        throw error("数组元素后应为 ',' 或 ']'，实际为 '" + ch + "'");
                    }
                }
            }
            skipWhitespace();
            if (pos < text.length()) {
                throw error("JSON 数组结束后存在多余内容: '" + text.substring(pos) + "'");
            }
            checkDuplicates(result);
            return result;
        }

        private Entry parseEntry() {
            expect('{', "OP 条目必须是 JSON 对象");
            UUID uuid = null;
            String name = null;
            Integer level = null;
            boolean bypass = false;
            final Map<String, String> rawFields = new LinkedHashMap<>();
            skipWhitespace();
            if (peek() == '}') {
                pos++;
            } else {
                while (true) {
                    skipWhitespace();
                    final String key = parseString("条目字段名");
                    skipWhitespace();
                    expect(':', "字段名后必须是 ':'");
                    skipWhitespace();
                    final int valueStart = pos;
                    switch (key) {
                        case "uuid":
                            uuid = parseUuid();
                            break;
                        case "name":
                            name = parseString("name 字段值");
                            break;
                        case "level":
                            level = Integer.valueOf(parseInteger());
                            break;
                        case "bypassesPlayerLimit":
                            bypass = parseBoolean();
                            break;
                        default:
                            skipValue();
                            break;
                    }
                    // 字段原文（未知字段写回时逐字节保留；已知字段仅用于保持字段顺序）
                    rawFields.put(key, text.substring(valueStart, pos));
                    skipWhitespace();
                    final char ch = next("对象字段后需要 ',' 或 '}'");
                    if (ch == '}') {
                        break;
                    }
                    if (ch != ',') {
                        throw error("对象字段后应为 ',' 或 '}'，实际为 '" + ch + "'");
                    }
                }
            }
            if (uuid == null) {
                throw error("OP 条目缺 uuid 字段");
            }
            if (name == null || name.isEmpty()) {
                throw error("OP 条目缺 name 字段（uuid=" + uuid + "）");
            }
            if (level == null) {
                throw error("OP 条目缺 level 字段（name=" + name + "）；不猜测等级");
            }
            if (level.intValue() < 0 || level.intValue() > 4) {
                throw error("OP 条目 level 超出 0..4（name=" + name + ", level=" + level + "）");
            }
            return new Entry(uuid, name, level.intValue(), bypass, rawFields);
        }

        private UUID parseUuid() {
            final String raw = parseString("uuid 字段值").trim();
            final String normalized;
            if (raw.length() == 32) {
                normalized = raw.substring(0, 8) + "-" + raw.substring(8, 12) + "-"
                        + raw.substring(12, 16) + "-" + raw.substring(16, 20) + "-"
                        + raw.substring(20);
            } else {
                normalized = raw;
            }
            try {
                return UUID.fromString(normalized);
            } catch (final IllegalArgumentException ex) {
                throw error("uuid 非法: '" + raw + "'");
            }
        }

        private static void checkDuplicates(final List<Entry> entries) {
            final Map<UUID, Entry> seenUuid = new LinkedHashMap<>();
            final Map<String, Entry> seenName = new LinkedHashMap<>();
            for (final Entry entry : entries) {
                final Entry prevUuid = seenUuid.put(entry.uuid, entry);
                if (prevUuid != null) {
                    throw new OpsJsonException("ops.json 含重复 uuid: " + entry.uuid
                            + "（" + prevUuid.name + " / " + entry.name + "）");
                }
                final String lname = entry.name.toLowerCase(Locale.ROOT);
                final Entry prevName = seenName.put(lname, entry);
                if (prevName != null) {
                    throw new OpsJsonException("ops.json 含重复 name: " + entry.name);
                }
            }
        }

        // ---- 基础 token ----

        private void skipWhitespace() {
            while (pos < text.length()) {
                final char ch = text.charAt(pos);
                if (ch == ' ' || ch == '\t' || ch == '\r' || ch == '\n') {
                    pos++;
                } else {
                    return;
                }
            }
        }

        private char peek() {
            if (pos >= text.length()) {
                throw error("意外的文件结束");
            }
            return text.charAt(pos);
        }

        private char next(final String what) {
            if (pos >= text.length()) {
                throw error("意外的文件结束（" + what + "）");
            }
            return text.charAt(pos++);
        }

        private void expect(final char expected, final String what) {
            final char ch = next(what);
            if (ch != expected) {
                throw error(what + "：期望 '" + expected + "'，实际为 '" + ch + "'");
            }
        }

        private String parseString(final String what) {
            expect('"', what);
            final StringBuilder sb = new StringBuilder();
            while (true) {
                final char ch = next(what);
                if (ch == '"') {
                    return sb.toString();
                }
                if (ch == '\\') {
                    final char esc = next("字符串转义");
                    switch (esc) {
                        case '"': sb.append('"'); break;
                        case '\\': sb.append('\\'); break;
                        case '/': sb.append('/'); break;
                        case 'b': sb.append('\b'); break;
                        case 'f': sb.append('\f'); break;
                        case 'n': sb.append('\n'); break;
                        case 'r': sb.append('\r'); break;
                        case 't': sb.append('\t'); break;
                        case 'u':
                            if (pos + 4 > text.length()) {
                                throw error("\\u 转义不完整");
                            }
                            final String hex = text.substring(pos, pos + 4);
                            pos += 4;
                            try {
                                sb.append((char) Integer.parseInt(hex, 16));
                            } catch (final NumberFormatException ex) {
                                throw error("\\u 转义非法: " + hex);
                            }
                            break;
                        default:
                            throw error("未知字符串转义: \\" + esc);
                    }
                } else {
                    sb.append(ch);
                }
            }
        }

        private int parseInteger() {
            final int start = pos;
            if (pos < text.length() && (text.charAt(pos) == '-' || text.charAt(pos) == '+')) {
                pos++;
            }
            while (pos < text.length() && Character.isDigit(text.charAt(pos))) {
                pos++;
            }
            if (start == pos) {
                throw error("期望整数");
            }
            final String raw = text.substring(start, pos);
            try {
                return Integer.parseInt(raw);
            } catch (final NumberFormatException ex) {
                throw error("整数非法: " + raw);
            }
        }

        private boolean parseBoolean() {
            if (text.startsWith("true", pos)) {
                pos += 4;
                return true;
            }
            if (text.startsWith("false", pos)) {
                pos += 5;
                return false;
            }
            throw error("期望布尔值 true/false");
        }

        private void skipValue() {
            skipWhitespace();
            final char ch = peek();
            if (ch == '"') {
                parseString("未知字段值");
            } else if (ch == '{' || ch == '[') {
                skipComposite(ch);
            } else if (ch == 't' || ch == 'f') {
                parseBoolean();
            } else if (ch == 'n') {
                if (!text.startsWith("null", pos)) {
                    throw error("期望 null");
                }
                pos += 4;
            } else {
                parseInteger();
            }
        }

        private void skipComposite(final char open) {
            final char close = (open == '{') ? '}' : ']';
            int depth = 0;
            while (pos < text.length()) {
                final char ch = text.charAt(pos++);
                if (ch == '"') {
                    // 跳过字符串（含转义）
                    while (pos < text.length()) {
                        final char c = text.charAt(pos++);
                        if (c == '\\') {
                            pos++;
                        } else if (c == '"') {
                            break;
                        }
                    }
                } else if (ch == open) {
                    depth++;
                } else if (ch == close) {
                    depth--;
                    if (depth == 0) {
                        return;
                    }
                } else if (ch == '{' || ch == '[') {
                    // 嵌套其它括号类型：回退一格再递归跳过（递归负责消费自己的开括号，
                    // 否则 depth 从 0 开始会把第一个闭括号算成 -1 → 误判未闭合）。
                    pos--;
                    skipComposite(ch);
                }
            }
            throw error("未闭合的 JSON 复合值");
        }

        private OpsJsonException error(final String message) {
            int line = 1;
            int column = 1;
            final int limit = Math.min(pos, text.length());
            for (int i = 0; i < limit; i++) {
                if (text.charAt(i) == '\n') {
                    line++;
                    column = 1;
                } else {
                    column++;
                }
            }
            return new OpsJsonException("ops.json 解析失败（" + pathLabel + " 行 " + line
                    + " 列 " + column + "）：" + message);
        }
    }

    // ------------------------------------------------------------------
    // 日志
    // ------------------------------------------------------------------

    private static void log(final String message) {
        // 诊断行写入 stdout（宿主日志对 stdout/stderr 合并采集），前缀固定便于断言。
        System.out.println("[perm] " + message);
    }
}
