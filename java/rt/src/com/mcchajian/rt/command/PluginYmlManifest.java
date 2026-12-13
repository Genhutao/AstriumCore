package com.mcchajian.rt.command;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.mcchajian.rt.plugin.PluginLoader;

/**
 * task-124（v2）：<b>C++ manifest 里 {@code c|}/{@code p|} 扩展行的读取器</b>。
 *
 * <p>背景（<b>能 C++ 搬运的尽可能搬运</b>铁律）：{@code native/src/plugin/yaml.cpp} 现在
 * 完整解析 {@code plugin.yml} 的嵌套 map（{@code commands:} / {@code permissions:}），
 * 由 {@code mc_plugin_build_manifest}（native/src/plugin/discovery.h）序列化成 manifest v2：
 * <pre>
 * c|pluginName|cmdName|description|usage|permission|permission-message|aliases(逗号分隔)
 * p|pluginName|permName|default|description|children(逗号分隔；子权限 false 写 name=false)
 * </pre>
 * 本类只做<b>行级</b>解析（不重复建 {@code PluginManifest} 模型，避免与
 * {@link com.mcchajian.rt.plugin.PluginManifest} 抢写）；Java 侧因此<b>不再自己解
 * jar 内 YAML</b>。
 *
 * <p>向后兼容（硬要求）：
 * <ul>
 *   <li>没有 manifest（默认 in-process 运行）→ {@link #available()} = false，调用方走原路径；</li>
 *   <li>旧 C++ 的 v1 manifest（6 字段行、无 c|/p|）→ {@link #version2()} = false，
 *       调用方<b>回退</b>自己解 plugin.yml（不砍旧行为）；</li>
 *   <li>未知行类型 / 非法 c|、p| 行：<b>跳过并计数</b>（{@link #unknownRowCount()} /
 *       {@link #malformedRowCount()}），绝不抛异常打断插件加载。</li>
 * </ul>
 *
 * <p>manifest 文本来源与 {@code PluginLoader} 完全一致（{@code -Dmcchajian.plugin.manifest}
 * → {@code -D...manifest.file} → 环境变量 {@code MCCHAJIAN_PLUGIN_MANIFEST}），
 * 直接复用 {@link PluginLoader#resolveManifestText()}，不重复实现。
 */
public final class PluginYmlManifest {

    /** manifest 头注释（v2 才有）。 */
    private static final String HEADER_V2 = "# astrium-plugin-manifest v2";

    /** 一条命令元数据（对应 manifest 的 c| 行）。 */
    public static final class CommandRow {
        private final String pluginName;
        private final String name;
        private final String description;
        private final String usage;
        private final String permission;
        private final String permissionMessage;
        private final List<String> aliases;

        CommandRow(final String pluginName, final String name, final String description,
                   final String usage, final String permission,
                   final String permissionMessage, final List<String> aliases) {
            this.pluginName = pluginName;
            this.name = name;
            this.description = description;
            this.usage = usage;
            this.permission = permission;
            this.permissionMessage = permissionMessage;
            this.aliases = aliases;
        }

        public String pluginName() {
            return pluginName;
        }

        public String name() {
            return name;
        }

        public String description() {
            return description;
        }

        public String usage() {
            return usage;
        }

        public String permission() {
            return permission;
        }

        public String permissionMessage() {
            return permissionMessage;
        }

        public List<String> aliases() {
            return aliases;
        }

        @Override
        public String toString() {
            return "c|" + pluginName + "|" + name + " aliases=" + aliases;
        }
    }

    /** 一条权限元数据（对应 manifest 的 p| 行）。 */
    public static final class PermissionRow {
        private final String pluginName;
        private final String name;
        private final String defaultValue;
        private final String description;
        private final Map<String, Boolean> children;

        PermissionRow(final String pluginName, final String name, final String defaultValue,
                      final String description, final Map<String, Boolean> children) {
            this.pluginName = pluginName;
            this.name = name;
            this.defaultValue = defaultValue;
            this.description = description;
            this.children = children;
        }

        public String pluginName() {
            return pluginName;
        }

        public String name() {
            return name;
        }

        /** 规范化 default 文本："true"/"false"/"op"/"not op"，空串 = plugin.yml 未写。 */
        public String defaultValue() {
            return defaultValue;
        }

        public String description() {
            return description;
        }

        /** 子权限 → 是否继承（Bukkit children 语义；顺序 = manifest 顺序）。 */
        public Map<String, Boolean> children() {
            return children;
        }

        @Override
        public String toString() {
            return "p|" + pluginName + "|" + name + " default=" + defaultValue
                    + " children=" + children.keySet();
        }
    }

    /** 解析后的 manifest 快照（进程内只解析一次）。 */
    private static final class Snapshot {
        final boolean available;
        final boolean version2;
        final Map<String, List<CommandRow>> commands;
        final Map<String, List<PermissionRow>> permissions;
        final int metadataRows;
        final int malformedRows;
        final int unknownRows;

        Snapshot(final boolean available, final boolean version2,
                 final Map<String, List<CommandRow>> commands,
                 final Map<String, List<PermissionRow>> permissions, final int metadataRows,
                 final int malformedRows, final int unknownRows) {
            this.available = available;
            this.version2 = version2;
            this.commands = commands;
            this.permissions = permissions;
            this.metadataRows = metadataRows;
            this.malformedRows = malformedRows;
            this.unknownRows = unknownRows;
        }
    }

    private static final Object LOCK = new Object();
    private static volatile Snapshot snapshot;

    private PluginYmlManifest() {
    }

    /** manifest v2 扩展行是否可用（false = 无 manifest / 旧 C++ v1，调用方走回退）。 */
    public static boolean version2() {
        return load().version2;
    }

    /** 是否拿到 manifest 文本（false = 默认 in-process 运行，调用方保持原静默路径）。 */
    public static boolean available() {
        return load().available;
    }

    /** 某插件的命令元数据（manifest 中无该插件 → 空列表）。 */
    public static List<CommandRow> commandsFor(final String pluginName) {
        if (pluginName == null) {
            return Collections.emptyList();
        }
        final List<CommandRow> rows = load().commands.get(pluginName.trim());
        return rows == null ? Collections.emptyList() : rows;
    }

    /** 某插件的权限元数据（manifest 中无该插件 → 空列表）。 */
    public static List<PermissionRow> permissionsFor(final String pluginName) {
        if (pluginName == null) {
            return Collections.emptyList();
        }
        final List<PermissionRow> rows = load().permissions.get(pluginName.trim());
        return rows == null ? Collections.emptyList() : rows;
    }

    /** c| + p| 行总数（诊断/门禁用）。 */
    public static int metadataRowCount() {
        return load().metadataRows;
    }

    /** 字段数不对/必填为空的 c|、p| 行数（应恒为 0；非 0 说明 C++ 写坏了）。 */
    public static int malformedRowCount() {
        return load().malformedRows;
    }

    /** 既不是 6 字段条目行、也不是 !/c/p 前缀的未知行数（向后兼容：跳过并计数）。 */
    public static int unknownRowCount() {
        return load().unknownRows;
    }

    /** 重置缓存（仅单测/热重载调试用；生产 manifest 在 JVM 启动前固定）。 */
    public static void reset() {
        synchronized (LOCK) {
            snapshot = null;
        }
    }

    // ---------------------------------------------------------------- 解析

    private static Snapshot load() {
        Snapshot local = snapshot;
        if (local != null) {
            return local;
        }
        synchronized (LOCK) {
            local = snapshot;
            if (local == null) {
                local = parse();
                snapshot = local;
            }
            return local;
        }
    }

    private static Snapshot parse() {
        final String text = PluginLoader.resolveManifestText();
        if (text == null || text.isEmpty()) {
            return new Snapshot(false, false, Collections.emptyMap(),
                    Collections.emptyMap(), 0, 0, 0);
        }
        boolean version2 = false;
        int metadataRows = 0;
        int malformedRows = 0;
        int unknownRows = 0;
        final Map<String, List<CommandRow>> commands = new LinkedHashMap<>();
        final Map<String, List<PermissionRow>> permissions = new LinkedHashMap<>();

        final String[] lines = text.split("\\n", -1);
        for (final String rawLine : lines) {
            final String line = rawLine.endsWith("\r")
                    ? rawLine.substring(0, rawLine.length() - 1) : rawLine;
            final String trimmed = line.trim();
            if (trimmed.isEmpty()) {
                continue;
            }
            if (trimmed.charAt(0) == '#') {
                if (trimmed.startsWith(HEADER_V2)) {
                    version2 = true;
                }
                continue;
            }
            if (trimmed.startsWith("c|")) {
                ++metadataRows;
                final String[] parts = trimmed.split("\\|", -1);
                if (parts.length != 8) {
                    ++malformedRows;
                    continue;
                }
                final String pluginName = decodeField(parts[1]);
                final String name = decodeField(parts[2]);
                if (pluginName.isEmpty() || name.isEmpty()) {
                    ++malformedRows;
                    continue;
                }
                final List<String> aliases = splitList(parts[7]);
                List<CommandRow> rows = commands.get(pluginName);
                if (rows == null) {
                    rows = new ArrayList<>();
                    commands.put(pluginName, rows);
                }
                if (indexOfCommand(rows, name) >= 0) {
                    // 同一插件名可能有多个 jar（如 target/original-*.jar 副本）：
                    // 与 PluginLoader 的"同名插件只加载第一个"一致，取第一次出现。
                    continue;
                }
                rows.add(new CommandRow(pluginName, name, decodeField(parts[3]),
                        decodeField(parts[4]), decodeField(parts[5]), decodeField(parts[6]),
                        aliases));
                continue;
            }
            if (trimmed.startsWith("p|")) {
                ++metadataRows;
                final String[] parts = trimmed.split("\\|", -1);
                if (parts.length != 6) {
                    ++malformedRows;
                    continue;
                }
                final String pluginName = decodeField(parts[1]);
                final String name = decodeField(parts[2]);
                if (pluginName.isEmpty() || name.isEmpty()) {
                    ++malformedRows;
                    continue;
                }
                final Map<String, Boolean> children = parseChildren(parts[5]);
                List<PermissionRow> rows = permissions.get(pluginName);
                if (rows == null) {
                    rows = new ArrayList<>();
                    permissions.put(pluginName, rows);
                }
                if (indexOfPermission(rows, name) >= 0) {
                    continue; // 同名插件多 jar 副本：取第一次出现（与 PluginLoader 一致）
                }
                rows.add(new PermissionRow(pluginName, name, decodeField(parts[3]),
                        decodeField(parts[4]), children));
                continue;
            }
            if (trimmed.startsWith("!|")) {
                continue; // 失败行：PluginManifest 已消费
            }
            if (trimmed.split("\\|", -1).length == 6) {
                continue; // 既有 6 字段条目行：PluginManifest 已消费
            }
            ++unknownRows; // 未知行类型：跳过但计数（不抛异常）
        }
        // 旧 C++ v1 manifest：无 c|/p| 行 -> 不算 v2（调用方回退解 YAML）。
        if (!version2 && metadataRows > 0) {
            version2 = true; // 自定义 manifest（单测 -D 文本）可能没写头，但有扩展行
        }
        // 返回给调用方前统一包成只读视图（解析期间需要可变 List 才能追加）。
        final Map<String, List<CommandRow>> roCommands = new LinkedHashMap<>();
        for (final Map.Entry<String, List<CommandRow>> e : commands.entrySet()) {
            roCommands.put(e.getKey(), Collections.unmodifiableList(e.getValue()));
        }
        final Map<String, List<PermissionRow>> roPermissions = new LinkedHashMap<>();
        for (final Map.Entry<String, List<PermissionRow>> e : permissions.entrySet()) {
            roPermissions.put(e.getKey(), Collections.unmodifiableList(e.getValue()));
        }
        return new Snapshot(true, version2, Collections.unmodifiableMap(roCommands),
                Collections.unmodifiableMap(roPermissions), metadataRows, malformedRows,
                unknownRows);
    }

    /** 该插件已收集的命令行里是否已有同名命令（多 jar 副本去重用）。 */
    private static int indexOfCommand(final List<CommandRow> rows, final String name) {
        for (int i = 0; i < rows.size(); i++) {
            if (rows.get(i).name().equals(name)) {
                return i;
            }
        }
        return -1;
    }

    /** 该插件已收集的权限行里是否已有同名权限。 */
    private static int indexOfPermission(final List<PermissionRow> rows, final String name) {
        for (int i = 0; i < rows.size(); i++) {
            if (rows.get(i).name().equals(name)) {
                return i;
            }
        }
        return -1;
    }

    /**
     * 解码 c|/p| 字段的 %XX 转义并还原 UTF-8。
     *
     * <p>为什么需要：manifest 经 Windows 环境变量交给 JVM，{@code _putenv_s} 按 ANSI
     * 代码页转换会破坏 UTF-8 字节（中文描述甚至会把后面的 '|' 吃掉）。所以 C++ 侧
     * {@code meta_field()} 把非 ASCII 字节与 '%' 写成 %XX，本方法还原。
     */
    private static String decodeField(final String raw) {
        final String s = raw == null ? "" : raw.trim();
        if (s.indexOf('%') < 0) {
            return s;
        }
        final java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream(s.length());
        for (int i = 0; i < s.length(); i++) {
            final char c = s.charAt(i);
            if (c == '%' && i + 2 < s.length()) {
                final int hi = Character.digit(s.charAt(i + 1), 16);
                final int lo = Character.digit(s.charAt(i + 2), 16);
                if (hi >= 0 && lo >= 0) {
                    out.write((hi << 4) | lo);
                    i += 2;
                    continue;
                }
            }
            final byte[] utf8 = String.valueOf(c).getBytes(java.nio.charset.StandardCharsets.UTF_8);
            out.write(utf8, 0, utf8.length);
        }
        return new String(out.toByteArray(), java.nio.charset.StandardCharsets.UTF_8);
    }

    /** 逗号分隔列表（空串 → 空列表；去空白；丢弃空项）。 */
    private static List<String> splitList(final String field) {
        final String v = field == null ? "" : field.trim();
        if (v.isEmpty()) {
            return Collections.emptyList();
        }
        final List<String> out = new ArrayList<>();
        for (final String part : v.split(",", -1)) {
            // 逐项解码：字段里的 ',' 在 C++ 侧写成 %2C，解码后才还原成内容逗号。
            final String item = decodeField(part);
            if (!item.isEmpty()) {
                out.add(item);
            }
        }
        return Collections.unmodifiableList(out);
    }

    /** children 字段：`name`（继承 true）或 `name=false`（不继承）。 */
    private static Map<String, Boolean> parseChildren(final String field) {
        final String v = field == null ? "" : field.trim();
        if (v.isEmpty()) {
            return Collections.emptyMap();
        }
        final Map<String, Boolean> out = new LinkedHashMap<>();
        for (final String part : v.split(",", -1)) {
            final String item = part.trim();
            if (item.isEmpty()) {
                continue;
            }
            final int eq = item.lastIndexOf('=');
            if (eq > 0 && eq < item.length() - 1) {
                final String name = decodeField(item.substring(0, eq));
                final String flag = decodeField(item.substring(eq + 1)).trim();
                if (!name.isEmpty()) {
                    out.put(name, Boolean.valueOf(!"false".equalsIgnoreCase(flag)));
                }
            } else {
                final String name = decodeField(item);
                if (!name.isEmpty()) {
                    out.put(name, Boolean.TRUE);
                }
            }
        }
        return Collections.unmodifiableMap(out);
    }
}
