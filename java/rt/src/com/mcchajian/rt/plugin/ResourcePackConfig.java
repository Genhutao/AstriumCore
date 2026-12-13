package com.mcchajian.rt.plugin;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.gson.GsonComponentSerializer;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;

import org.bukkit.packs.ResourcePack;

/**
 * <b>server.properties 资源包读取端（只读 4 个键）</b> + {@link ResourcePack} 实现。
 *
 * <h2>为什么这个解析在 Java 侧（边界说明，不重复 C++ 的既有解析）</h2>
 * <p>{@code server.properties} 的主解析器是 C++（{@code native/src/world/serverprops.cpp}），
 * 宿主把已校验字段经 env 发布给 {@code com.mcchajian.rt.config.ServerProperties}。但
 * C++ 解析器<b>根本没有 resource-pack 系列键</b>（grep 零命中），且 {@code native/**}
 * 不在本任务写域 —— 若照搬"只读 env"会得到永远为空的假值。故这里只读这 4 个键：
 * <pre>
 *   resource-pack=            (url；空 = 未配置)
 *   resource-pack-sha1=       (SHA-1 hex；vanilla 不做 40 字符强校验，原样透传)
 *   resource-pack-prompt=     (JSON 文本组件（1.20.3+）或 § legacy 纯文本)
 *   require-resource-pack=    (true|false)
 * </pre>
 * 不做任何其它键的解析、不写文件、不实现第二套 properties 语义（值按
 * {@code '='} 第一次出现切分 + 去键前后空白 + 值去 CR；与 vanilla
 * {@code Properties.load} 在"无转义/无续行"的常见子集上一致；遇到反斜杠转义的
 * 极端值按字面处理并在诊断里注明）。
 *
 * <h2>语义（逐条对齐 CraftServer / CraftResourcePack 反汇编）</h2>
 * <ul>
 *   <li>{@code getResourcePack()} = url（未配置 = ""）；</li>
 *   <li>{@code getResourcePackHash()} = hash 的 {@code toUpperCase(ROOT)}（未配置 = ""）；</li>
 *   <li>{@code getResourcePackPrompt()} = prompt 组件 → {@code §} legacy 文本（未配置 = ""）；</li>
 *   <li>{@code isResourcePackRequired()} = require-resource-pack；</li>
 *   <li>{@code getServerResourcePack()} = 未配置 url → {@code null}；否则一个真实
 *       {@link ResourcePack}（id 由 url+hash 稳定派生：{@code UUID.nameUUIDFromBytes}，
 *       本进程内重复调用同值；不伪造随机 id）。</li>
 * </ul>
 *
 * <p><b>进程内覆盖</b>：{@code McServer.setResourcePack(...)}（1.21.11 的 paper-api 已删除
 * 该接口方法，本运行时作为具体方法提供）会设置覆盖快照并向在线玩家推送；覆盖
 * <b>不写回 server.properties</b>（与 Bukkit setter 的"运行期生效、重启丢失"一致）。
 *
 * <p><b>线程</b>：快照 volatile；{@link #get()} 首次懒加载（一次文件读 + 一行诊断），
 * 之后纯字段读取；{@link #reload()} 重新读盘（{@code Server.reload()} 调用）。
 */
public final class ResourcePackConfig {

    /** 宿主发布的 server.properties 路径（与 {@code ServerProperties.ENV_PATH} 同一契约）。 */
    public static final String ENV_SERVER_PROPS = "MCCHAJIAN_SERVER_PROPS";

    public static final String KEY_URL = "resource-pack";
    public static final String KEY_HASH = "resource-pack-sha1";
    public static final String KEY_PROMPT = "resource-pack-prompt";
    public static final String KEY_REQUIRED = "require-resource-pack";

    private static volatile Snapshot cached;

    private ResourcePackConfig() {
    }

    /**
     * 配置快照（不可变）。
     */
    public static final class Snapshot {
        /** 是否读到 server.properties（false = 宿主未以 --server-properties 启动）。 */
        public final boolean configured;
        /** server.properties 路径（诊断用；null = 未配置）。 */
        public final String path;
        /** {@code resource-pack} 原值（空串 = 未配置）。 */
        public final String url;
        /** {@code resource-pack-sha1} 原值（空串 = 未配置）。 */
        public final String hash;
        /** {@code resource-pack-prompt} 解析后的组件（null = 未配置/空）。 */
        public final Component prompt;
        /** {@code require-resource-pack}。 */
        public final boolean required;

        Snapshot(final boolean configured, final String path, final String url,
                 final String hash, final Component prompt, final boolean required) {
            this.configured = configured;
            this.path = path;
            this.url = url;
            this.hash = hash;
            this.prompt = prompt;
            this.required = required;
        }

        /** 是否配置了资源包（url 非空）。 */
        public boolean hasUrl() {
            return !url.isEmpty();
        }

        /** prompt → {@code §} legacy 文本（CraftChatMessage.fromComponent 同款形态）。 */
        public String promptLegacy() {
            return (prompt == null) ? "" : LegacyComponentSerializer.legacySection().serialize(prompt);
        }

        /** prompt → 纯文本（诊断/断言用）。 */
        public String promptPlain() {
            return (prompt == null) ? "" : PlainTextComponentSerializer.plainText().serialize(prompt);
        }

        /** 稳定 id（url+hash 派生；未配置 url 时返回 null）。 */
        public UUID id() {
            if (!hasUrl()) {
                return null;
            }
            return UUID.nameUUIDFromBytes((url + '\u0000' + hash)
                    .getBytes(StandardCharsets.UTF_8));
        }
    }

    // ------------------------------------------------------------------ 读取

    /** 进程级快照（首次调用读盘；之后纯字段读取）。 */
    public static Snapshot get() {
        Snapshot snapshot = cached;
        if (snapshot == null) {
            synchronized (ResourcePackConfig.class) {
                snapshot = cached;
                if (snapshot == null) {
                    snapshot = load();
                    cached = snapshot;
                }
            }
        }
        return snapshot;
    }

    /** 重新读 server.properties（不改变进程内覆盖；供 Server.reload/reloadData 调用）。 */
    public static void reload() {
        synchronized (ResourcePackConfig.class) {
            cached = load();
        }
    }

    private static Snapshot load() {
        final String path = System.getenv(ENV_SERVER_PROPS);
        if (path == null || path.isEmpty()) {
            return new Snapshot(false, null, "", "", null, false);
        }
        final Path file = Paths.get(path);
        final List<String> lines;
        try {
            lines = Files.readAllLines(file, StandardCharsets.UTF_8);
        } catch (IOException ex) {
            // 不静默：明确一条诊断（默认运行（无 --server-properties）不会走到这里）。
            System.out.println("[respack] WARN 读取 server.properties 失败: " + path + ": "
                    + ex.getClass().getSimpleName() + ": " + ex.getMessage());
            return new Snapshot(false, path, "", "", null, false);
        }
        String url = "";
        String hash = "";
        String promptRaw = "";
        boolean required = false;
        boolean sawAny = false;
        for (final String rawLine : lines) {
            String line = rawLine;
            if (!line.isEmpty() && line.charAt(line.length() - 1) == '\r') {
                line = line.substring(0, line.length() - 1);
            }
            line = line.trim();
            if (line.isEmpty() || line.charAt(0) == '#' || line.charAt(0) == '!') {
                continue;
            }
            final int eq = line.indexOf('=');
            if (eq <= 0) {
                continue;
            }
            final String key = line.substring(0, eq).trim();
            final String value = line.substring(eq + 1).trim();
            switch (key) {
                case KEY_URL:
                    url = value;
                    sawAny = true;
                    break;
                case KEY_HASH:
                    hash = value;
                    sawAny = true;
                    break;
                case KEY_PROMPT:
                    promptRaw = value;
                    sawAny = true;
                    break;
                case KEY_REQUIRED:
                    required = parseBool(value);
                    sawAny = true;
                    break;
                default:
                    break;
            }
        }
        final Component prompt = parsePrompt(promptRaw);
        return new Snapshot(true, path, url, hash, prompt, required);
    }

    private static boolean parseBool(final String value) {
        final String v = value.trim().toLowerCase(Locale.ROOT);
        return v.equals("true") || v.equals("1") || v.equals("yes") || v.equals("on");
    }

    /**
     * prompt 解析：{@code {} / "} 开头按 1.20.3+ 的 JSON 文本组件处理；否则按 § legacy
     * 纯文本（老版本 server.properties 形态）。解析失败<b>不吞</b>：打一条诊断并退化为
     * 字面文本（保持可用，不伪造样式）。
     */
    private static Component parsePrompt(final String raw) {
        if (raw == null || raw.isEmpty()) {
            return null;
        }
        final char first = raw.charAt(0);
        if (first == '{' || first == '[' || first == '"') {
            try {
                return GsonComponentSerializer.gson().deserialize(raw);
            } catch (RuntimeException ex) {
                System.out.println("[respack] WARN resource-pack-prompt 不是合法 JSON 组件，"
                        + "按字面文本处理: " + ex.getClass().getSimpleName() + ": "
                        + ex.getMessage());
                return Component.text(raw);
            }
        }
        return LegacyComponentSerializer.legacySection().deserialize(raw);
    }

    // ------------------------------------------------------------------ 进程内覆盖

    private static volatile Snapshot overridden;

    /**
     * 进程内覆盖（{@code McServer.setResourcePack(...)} 用；不写回文件）。
     *
     * @param url      资源包地址（null → 清除覆盖）
     * @param hash     SHA-1 hex（null → 空）
     * @param prompt   提示组件（null → 无 prompt）
     * @param required 是否强制
     */
    public static void setOverride(final String url, final String hash, final Component prompt,
                                   final boolean required) {
        if (url == null || url.isEmpty()) {
            overridden = null;
            return;
        }
        overridden = new Snapshot(true, get().path, url, (hash == null) ? "" : hash, prompt,
                required);
    }

    /** 当前生效快照（覆盖优先）。 */
    public static Snapshot effective() {
        final Snapshot o = overridden;
        return (o != null) ? o : get();
    }

    /** 清除进程内覆盖（自测用）。 */
    public static void clearOverride() {
        overridden = null;
    }

    // ------------------------------------------------------------------ ResourcePack 实现

    /** {@code Server.getServerResourcePack()} 的真实实现（未配置返回 null）。 */
    public static ResourcePack serverResourcePack() {
        final Snapshot snapshot = effective();
        if (!snapshot.hasUrl()) {
            return null;
        }
        return new ConfigResourcePack(snapshot);
    }

    /** 由配置快照派生、不可变的 {@link ResourcePack} 实现（等价 CraftResourcePack）。 */
    public static final class ConfigResourcePack implements ResourcePack {

        private final UUID id;
        private final String url;
        private final String hash;
        private final String prompt;
        private final boolean required;

        ConfigResourcePack(final Snapshot snapshot) {
            this.id = snapshot.id();
            this.url = snapshot.url;
            this.hash = snapshot.hash;
            this.prompt = snapshot.promptLegacy();
            this.required = snapshot.required;
        }

        @Override
        public UUID getId() {
            return id;
        }

        @Override
        public String getUrl() {
            return url;
        }

        @Override
        public String getHash() {
            return hash;
        }

        @Override
        public String getPrompt() {
            return prompt;
        }

        @Override
        public boolean isRequired() {
            return required;
        }

        @Override
        public String toString() {
            return "ResourcePack{id=" + id + ", url=" + url + ", hash=" + hash
                    + ", required=" + required + ", prompt=" + prompt + "}";
        }
    }
}
