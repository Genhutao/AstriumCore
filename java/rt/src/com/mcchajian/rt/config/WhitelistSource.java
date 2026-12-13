package com.mcchajian.rt.config;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * 白名单数据源：读取服务器的 {@code whitelist.json}（vanilla / Bukkit 的真实格式）。
 *
 * <p>格式：{@code [{"uuid":"069a79f4-...","name":"Alice"}, ...]}；其余字段
 * （vanilla 目前没有，但 Paper 可能追加）被忽略；空数组 = "当前白名单为空"（真实状态，
 * <b>不是</b> "未配置"）。
 *
 * <h2>路径解析（优先级从高到低）</h2>
 * <ol>
 *   <li>系统属性 {@code -Dmcchajian.whitelist.json=<path>}；</li>
 *   <li>环境变量 {@code MCCHAJIAN_WHITELIST_JSON=<path>}（宿主从
 *       {@code server.properties} 同目录派生并发布）；</li>
 *   <li>默认 {@code <工作目录>/whitelist.json}（vanilla 服务器布局）。</li>
 * </ol>
 *
 * <h2>三种状态（必须可区分，禁止把"未配置"当成"空白名单"）</h2>
 * <ul>
 *   <li>{@link Status#LOADED}：文件存在且解析成功（条目数可为 0）；</li>
 *   <li>{@link Status#UNCONFIGURED}：路径未显式配置且默认文件不存在，或显式路径下
 *       文件不存在；{@link Snapshot#reason()} 说明具体原因；</li>
 *   <li><b>解析失败</b>：抛 {@link WhitelistException}（带 {@code 路径:行:列}），
 *       <b>绝不</b>返回空列表冒充"没有白名单"。JSON 严格校验：根必须是数组、
 *       每项必须是对象、{@code uuid}/{@code name} 必填且为字符串、重复 uuid/name
 *       视为歧义明确报错，不允许尾随垃圾数据。</li>
 * </ul>
 *
 * <p>线程模型：快照不可变 + volatile 缓存；{@link #get()} 无锁读取，
 * {@link #reload()} 原子换入新快照（{@code /whitelist reload} 语义）。
 */
public final class WhitelistSource {

    /** 显式指定 whitelist.json 路径的系统属性名。 */
    public static final String PROP_PATH = "mcchajian.whitelist.json";
    /** 显式指定 whitelist.json 路径的环境变量。 */
    public static final String ENV_PATH = "MCCHAJIAN_WHITELIST_JSON";
    /** 默认文件名（vanilla 服务器布局：工作目录下）。 */
    public static final String DEFAULT_FILE = "whitelist.json";

    /** 白名单数据源状态。 */
    public enum Status {
        /** 已加载真实 whitelist.json（条目数可为 0）。 */
        LOADED,
        /** 未配置/文件不存在：没有数据源（不是"空白名单"）。 */
        UNCONFIGURED
    }

    /** 一条白名单记录（不可变）。 */
    public static final class Entry {
        private final UUID uuid;
        private final String name;

        public Entry(final UUID uuid, final String name) {
            if (uuid == null || name == null) {
                throw new IllegalArgumentException("uuid/name 不能为 null");
            }
            this.uuid = uuid;
            this.name = name;
        }

        public UUID getUuid() {
            return uuid;
        }

        public String getName() {
            return name;
        }

        /** 规范连字符小写 UUID 字符串（与 vanilla whitelist.json 的 uuid 字段同形）。 */
        public String getUuidString() {
            return uuid.toString();
        }

        @Override
        public boolean equals(final Object other) {
            if (this == other) {
                return true;
            }
            if (!(other instanceof Entry)) {
                return false;
            }
            final Entry e = (Entry) other;
            return uuid.equals(e.uuid) && name.equals(e.name);
        }

        @Override
        public int hashCode() {
            return 31 * uuid.hashCode() + name.hashCode();
        }

        @Override
        public String toString() {
            return "WhitelistEntry{name=" + name + ", uuid=" + uuid + "}";
        }
    }

    /** whitelist.json 解析/加载失败（明确错误信息含 路径:行:列，绝不静默降级）。 */
    public static final class WhitelistException extends IllegalStateException {
        private static final long serialVersionUID = 1L;

        public WhitelistException(final String message) {
            super(message);
        }

        public WhitelistException(final String message, final Throwable cause) {
            super(message, cause);
        }
    }

    private static volatile Snapshot cached;

    private WhitelistSource() {
    }

    /** 进程级快照（首次调用读取文件；之后无锁读）。 */
    public static Snapshot get() {
        Snapshot snapshot = cached;
        if (snapshot == null) {
            synchronized (WhitelistSource.class) {
                snapshot = cached;
                if (snapshot == null) {
                    snapshot = load();
                    cached = snapshot;
                }
            }
        }
        return snapshot;
    }

    /** 重新读盘并原子换入（{@code reloadWhitelist()} / {@code /whitelist reload}）。 */
    public static Snapshot reload() {
        final Snapshot snapshot = load();
        synchronized (WhitelistSource.class) {
            cached = snapshot;
        }
        return snapshot;
    }

    private static Snapshot load() {
        final boolean explicitProp = nonBlank(System.getProperty(PROP_PATH));
        final boolean explicitEnv = nonBlank(System.getenv(ENV_PATH));
        final Path path;
        if (explicitProp) {
            path = Paths.get(System.getProperty(PROP_PATH).trim()).toAbsolutePath();
        } else if (explicitEnv) {
            path = Paths.get(System.getenv(ENV_PATH).trim()).toAbsolutePath();
        } else {
            path = Paths.get(DEFAULT_FILE).toAbsolutePath();
        }
        final boolean explicit = explicitProp || explicitEnv;

        if (!Files.exists(path)) {
            return Snapshot.unconfigured(path, explicit
                    ? "显式指定的 whitelist.json 不存在（未配置）"
                    : "whitelist.json 未配置：未设置 -D" + PROP_PATH + " / " + ENV_PATH
                            + "，且默认文件不存在");
        }
        if (Files.isDirectory(path)) {
            throw new WhitelistException("whitelist.json 路径是目录而不是文件: " + path);
        }
        final String text;
        try {
            final byte[] bytes = Files.readAllBytes(path);
            final CharsetDecoder decoder = StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT);
            final CharBuffer decoded = decoder.decode(ByteBuffer.wrap(bytes));
            text = decoded.toString();
        } catch (final CharacterCodingException ex) {
            throw new WhitelistException(path + ": 不是合法 UTF-8（" + ex + "）", ex);
        } catch (final IOException ex) {
            throw new WhitelistException("读取 whitelist.json 失败: " + path + "（" + ex + "）", ex);
        }

        final List<Entry> entries = new Parser(text, path.toString()).parseDocument();
        final Map<UUID, Entry> byUuid = new LinkedHashMap<>();
        final Map<String, Entry> byName = new LinkedHashMap<>();
        for (final Entry entry : entries) {
            final Entry prevUuid = byUuid.put(entry.getUuid(), entry);
            if (prevUuid != null) {
                throw new WhitelistException(path + ": uuid 重复: " + entry.getUuid()
                        + "（名字 " + prevUuid.getName() + " / " + entry.getName() + "）");
            }
            final Entry prevName = byName.put(entry.getName().toLowerCase(Locale.ROOT), entry);
            if (prevName != null) {
                throw new WhitelistException(path + ": name 重复（忽略大小写）: \""
                        + entry.getName() + "\"");
            }
        }
        return Snapshot.loaded(path, entries, byUuid, byName);
    }

    private static boolean nonBlank(final String value) {
        return value != null && !value.trim().isEmpty();
    }

    // ---------------------------------------------------------------- 快照
    /** 不可变白名单快照。 */
    public static final class Snapshot {
        private final Status status;
        private final Path path;
        private final String reason;
        private final List<Entry> entries;
        private final Map<UUID, Entry> byUuid;
        private final Map<String, Entry> byName;

        private Snapshot(final Status status, final Path path, final String reason,
                         final List<Entry> entries, final Map<UUID, Entry> byUuid,
                         final Map<String, Entry> byName) {
            this.status = status;
            this.path = path;
            this.reason = reason;
            this.entries = Collections.unmodifiableList(entries);
            this.byUuid = byUuid;
            this.byName = byName;
        }

        private static Snapshot loaded(final Path path, final List<Entry> entries,
                                       final Map<UUID, Entry> byUuid,
                                       final Map<String, Entry> byName) {
            return new Snapshot(Status.LOADED, path, null, entries, byUuid, byName);
        }

        private static Snapshot unconfigured(final Path path, final String reason) {
            return new Snapshot(Status.UNCONFIGURED, path, reason, new ArrayList<Entry>(),
                    new HashMap<UUID, Entry>(), new HashMap<String, Entry>());
        }

        public Status status() {
            return status;
        }

        public boolean isLoaded() {
            return status == Status.LOADED;
        }

        /** 解析/尝试的路径（未配置时也返回尝试路径，便于运维定位）。 */
        public Path path() {
            return path;
        }

        /** 未配置原因（{@link Status#LOADED} 时 null）。 */
        public String reason() {
            return reason;
        }

        /** 白名单条目（只读；未配置时为空）。 */
        public List<Entry> entries() {
            return entries;
        }

        public int size() {
            return entries.size();
        }

        public Entry byUuid(final UUID uuid) {
            return (uuid == null) ? null : byUuid.get(uuid);
        }

        public Entry byName(final String name) {
            return (name == null) ? null : byName.get(name.toLowerCase(Locale.ROOT));
        }

        public boolean containsUuid(final UUID uuid) {
            return uuid != null && byUuid.containsKey(uuid);
        }

        public boolean containsName(final String name) {
            return name != null && byName.containsKey(name.toLowerCase(Locale.ROOT));
        }

        @Override
        public String toString() {
            return "Whitelist{status=" + status + ", path=" + path + ", size=" + entries.size()
                    + (reason == null ? "" : ", reason=" + reason) + "}";
        }
    }

    // ---------------------------------------------------------------- JSON（严格子集）
    /**
     * whitelist.json 专用严格 JSON 读取器（根数组 + 对象内 string 字段）。
     *
     * <p>只实现白名单需要的形态，但**校验是完整的 JSON 语法**：字符串转义 / 数字 /
     * true/false/null / 嵌套对象数组都按规范跳过或解析，任何非法输入报
     * {@code 路径:行:列}。不复用 OpsJsonSource 的私有解析器（同包私有，跨包不可见；
     * 抽公共解析器需改 permission 写域外代码）——两处都是小型严格解析器，语义独立。
     */
    private static final class Parser {
        private static final int MAX_DEPTH = 64;
        private final String text;
        private final String path;
        private int pos;

        Parser(final String text, final String path) {
            this.text = text;
            this.path = path;
        }

        List<Entry> parseDocument() {
            final List<Entry> entries = new ArrayList<>();
            skipWhitespace();
            if (peek() != '[') {
                throw error("根节点必须是数组 '['");
            }
            ++pos;
            skipWhitespace();
            if (peek() == ']') {
                ++pos;
            } else {
                for (;;) {
                    skipWhitespace();
                    entries.add(parseEntry());
                    skipWhitespace();
                    final char sep = next("数组元素后缺少 ',' 或 ']'");
                    if (sep == ']') {
                        break;
                    }
                    if (sep != ',') {
                        throw error("数组元素之间必须是 ','（实际 '" + sep + "'）");
                    }
                }
            }
            skipWhitespace();
            if (pos < text.length()) {
                throw error("根数组之后存在多余内容");
            }
            return entries;
        }

        private Entry parseEntry() {
            if (peek() != '{') {
                throw error("白名单条目必须是对象 '{'");
            }
            final int objectPos = pos;
            ++pos;
            String uuid = null;
            String name = null;
            skipWhitespace();
            if (peek() == '}') {
                ++pos;
                throw errorAt(objectPos, "白名单条目不能是空对象（缺 uuid/name）");
            }
            for (;;) {
                skipWhitespace();
                final String field = parseString("字段名");
                skipWhitespace();
                if (next("字段名后缺少 ':'") != ':') {
                    --pos;
                    throw error("字段名后必须是 ':'");
                }
                skipWhitespace();
                if ("uuid".equals(field)) {
                    if (uuid != null) {
                        throw error("条目内 uuid 字段重复");
                    }
                    uuid = parseString("uuid 值");
                } else if ("name".equals(field)) {
                    if (name != null) {
                        throw error("条目内 name 字段重复");
                    }
                    name = parseString("name 值");
                } else {
                    skipValue(0);
                }
                skipWhitespace();
                final char sep = next("对象字段后缺少 ',' 或 '}'");
                if (sep == '}') {
                    break;
                }
                if (sep != ',') {
                    throw error("对象字段之间必须是 ','（实际 '" + sep + "'）");
                }
            }
            if (uuid == null) {
                throw error("白名单条目缺 uuid");
            }
            if (name == null) {
                throw error("白名单条目缺 name");
            }
            final UUID parsedUuid = parseUuid(uuid);
            if (parsedUuid == null) {
                throw error("非法 uuid: \"" + uuid + "\"（需要 8-4-4-4-12 或 32 位十六进制）");
            }
            if (name.isEmpty()) {
                throw error("name 不能为空字符串");
            }
            for (int i = 0; i < name.length(); ++i) {
                if (name.charAt(i) < 0x20) {
                    throw error("name 含控制字符");
                }
            }
            return new Entry(parsedUuid, name);
        }

        private void skipValue(final int depth) {
            if (depth > MAX_DEPTH) {
                throw error("JSON 嵌套过深（> " + MAX_DEPTH + "）");
            }
            final char c = peek();
            if (c == '"') {
                parseString("字符串值");
                return;
            }
            if (c == '{') {
                ++pos;
                skipWhitespace();
                if (peek() == '}') {
                    ++pos;
                    return;
                }
                for (;;) {
                    skipWhitespace();
                    parseString("嵌套对象字段名");
                    skipWhitespace();
                    if (next("嵌套对象字段名后缺少 ':'") != ':') {
                        --pos;
                        throw error("嵌套对象字段名后必须是 ':'");
                    }
                    skipWhitespace();
                    skipValue(depth + 1);
                    skipWhitespace();
                    final char sep = next("嵌套对象字段后缺少 ',' 或 '}'");
                    if (sep == '}') {
                        return;
                    }
                    if (sep != ',') {
                        throw error("嵌套对象字段之间必须是 ','");
                    }
                }
            }
            if (c == '[') {
                ++pos;
                skipWhitespace();
                if (peek() == ']') {
                    ++pos;
                    return;
                }
                for (;;) {
                    skipWhitespace();
                    skipValue(depth + 1);
                    skipWhitespace();
                    final char sep = next("数组元素后缺少 ',' 或 ']'");
                    if (sep == ']') {
                        return;
                    }
                    if (sep != ',') {
                        throw error("嵌套数组元素之间必须是 ','");
                    }
                }
            }
            // true / false / null / number
            if (consumeLiteral("true") || consumeLiteral("false") || consumeLiteral("null")) {
                return;
            }
            skipNumber();
        }

        private void skipNumber() {
            final int start = pos;
            if (peek() == '-') {
                ++pos;
            }
            if (peek() == '0') {
                ++pos;
            } else if (peek() >= '1' && peek() <= '9') {
                while (isDigit(peek())) {
                    ++pos;
                }
            } else {
                pos = start;
                throw error("非法 JSON 值（期望字符串/数字/true/false/null）");
            }
            if (peek() == '.') {
                ++pos;
                if (!isDigit(peek())) {
                    throw error("数字小数部分缺数字");
                }
                while (isDigit(peek())) {
                    ++pos;
                }
            }
            if (peek() == 'e' || peek() == 'E') {
                ++pos;
                if (peek() == '+' || peek() == '-') {
                    ++pos;
                }
                if (!isDigit(peek())) {
                    throw error("数字指数部分缺数字");
                }
                while (isDigit(peek())) {
                    ++pos;
                }
            }
        }

        private boolean consumeLiteral(final String literal) {
            if (text.startsWith(literal, pos)) {
                pos += literal.length();
                return true;
            }
            return false;
        }

        private String parseString(final String what) {
            if (peek() != '"') {
                throw error(what + " 必须以 '\"' 开始");
            }
            ++pos;
            final StringBuilder sb = new StringBuilder();
            for (;;) {
                if (pos >= text.length()) {
                    throw error("字符串未闭合（缺 '\"'）");
                }
                final char c = text.charAt(pos++);
                if (c == '"') {
                    return sb.toString();
                }
                if (c == '\\') {
                    if (pos >= text.length()) {
                        throw error("转义序列不完整");
                    }
                    final char esc = text.charAt(pos++);
                    switch (esc) {
                        case '"':
                            sb.append('"');
                            break;
                        case '\\':
                            sb.append('\\');
                            break;
                        case '/':
                            sb.append('/');
                            break;
                        case 'b':
                            sb.append('\b');
                            break;
                        case 'f':
                            sb.append('\f');
                            break;
                        case 'n':
                            sb.append('\n');
                            break;
                        case 'r':
                            sb.append('\r');
                            break;
                        case 't':
                            sb.append('\t');
                            break;
                        case 'u': {
                            if (pos + 4 > text.length()) {
                                throw error("\\u 转义缺 4 位十六进制");
                            }
                            int value = 0;
                            for (int i = 0; i < 4; ++i) {
                                final int digit = Character.digit(text.charAt(pos + i), 16);
                                if (digit < 0) {
                                    throw error("\\u 转义含非十六进制字符");
                                }
                                value = (value << 4) | digit;
                            }
                            pos += 4;
                            sb.append((char) value);
                            break;
                        }
                        default:
                            --pos;
                            throw error("非法转义 \\" + esc);
                    }
                    continue;
                }
                if (c < 0x20) {
                    --pos;
                    throw error("字符串含未转义控制字符 0x" + Integer.toHexString(c));
                }
                sb.append(c);
            }
        }

        private void skipWhitespace() {
            while (pos < text.length()) {
                final char c = text.charAt(pos);
                if (c == ' ' || c == '\t' || c == '\n' || c == '\r') {
                    ++pos;
                } else {
                    return;
                }
            }
        }

        private char peek() {
            return (pos < text.length()) ? text.charAt(pos) : '\0';
        }

        private char next(final String message) {
            if (pos >= text.length()) {
                throw error("文件意外结束：" + message);
            }
            return text.charAt(pos++);
        }

        private static boolean isDigit(final char c) {
            return c >= '0' && c <= '9';
        }

        private WhitelistException error(final String message) {
            return errorAt(pos, message);
        }

        private WhitelistException errorAt(final int at, final String message) {
            int line = 1;
            int column = 1;
            final int limit = Math.min(at, text.length());
            for (int i = 0; i < limit; ++i) {
                if (text.charAt(i) == '\n') {
                    ++line;
                    column = 1;
                } else {
                    ++column;
                }
            }
            return new WhitelistException(path + ":" + line + ":" + column + ": " + message);
        }
    }

    /**
     * 解析 UUID：接受规范 8-4-4-4-12（大小写均可）或 32 位十六进制；
     * 其余（含 Java {@code UUID.fromString} 容忍的缩短形式）明确返回 null。
     */
    static UUID parseUuid(final String raw) {
        if (raw == null) {
            return null;
        }
        final StringBuilder hex = new StringBuilder(32);
        for (int i = 0; i < raw.length(); ++i) {
            final char c = raw.charAt(i);
            if (c == '-') {
                continue;
            }
            if (Character.digit(c, 16) < 0) {
                return null;
            }
            hex.append(c);
        }
        if (hex.length() != 32) {
            return null;
        }
        if (raw.length() != 32 && raw.length() != 36) {
            return null;
        }
        if (raw.length() == 36 && (raw.charAt(8) != '-' || raw.charAt(13) != '-'
                || raw.charAt(18) != '-' || raw.charAt(23) != '-')) {
            return null;
        }
        final String canonical = hex.substring(0, 8) + "-" + hex.substring(8, 12) + "-"
                + hex.substring(12, 16) + "-" + hex.substring(16, 20) + "-"
                + hex.substring(20, 32);
        try {
            return UUID.fromString(canonical);
        } catch (final IllegalArgumentException ex) {
            return null;
        }
    }
}
