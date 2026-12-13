package com.mcchajian.rt.command;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

import org.bukkit.plugin.java.JavaPlugin;

import com.mcchajian.rt.permission.PluginYmlPermissions;

/**
 * task-124（v2）：从插件 jar 内 {@code plugin.yml} 的 {@code commands:} 段读取命令元数据。
 *
 * <p><b>数据源优先级（能 C++ 搬运的尽可能搬运）</b>：
 * <ol>
 *   <li><b>manifest v2 的 {@code c|} 行</b>（首选）：{@code native/src/plugin/yaml.cpp}
 *       已完整解析 {@code plugin.yml} 的嵌套 {@code commands:}，由
 *       {@code mc_plugin_build_manifest} 写进 manifest；本类直接消费，
 *       <b>Java 侧不再读/解 jar 内 YAML</b>；</li>
 *   <li><b>旧 C++ 的 manifest v1</b>（6 字段行、无 {@code c|}/{@code p|}）→ <b>回退</b>：
 *       本类用有界子集自己解 {@code plugin.yml}（不砍兼容性，打印回退日志）；</li>
 *   <li><b>没有 manifest</b>（默认 in-process 运行）→ 同样回退解析，但<b>不打印</b>
 *       （保证默认 43 行输出逐字不变）。</li>
 * </ol>
 *
 * <p>回退解析的语义与旧版一致：命令条目 {@code 缩进 name:}；属性 description / usage /
 * permission / permission-message / aliases（行内 {@code [a, b]} 或块列表 {@code - a}）；
 * 引号（单/双）会去掉；行尾 {@code # 注释} 会剥掉；未知键忽略（与 Bukkit 一致）；
 * 坏行通过插件 logger 打 WARN 并带行号。
 *
 * <p>{@link #parse(JavaPlugin)} 在 manifest 可用时还会顺带调用
 * {@link PluginYmlPermissions#register(JavaPlugin)}（插件自定义权限注册与命令同一批元数据，
 * 每个插件幂等一次）；无 manifest 的默认路径不做权限注册，保持既有行为。
 */
public final class PluginYmlCommands {

    /** 资源名：Bukkit 的插件描述文件。 */
    private static final String PLUGIN_YML = "plugin.yml";

    /** manifest 非法扩展行只告警一次。 */
    private static boolean manifestWarned;

    private PluginYmlCommands() {
    }

    /** 一条命令的元数据（对应 plugin.yml 的 commands 下的一个条目）。 */
    public static final class Spec {
        private final String name;
        private String description = "";
        private String usage = "";
        private String permission = "";
        private String permissionMessage = "";
        private final List<String> aliases = new ArrayList<>();

        Spec(final String name) {
            this.name = name;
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
            return Collections.unmodifiableList(aliases);
        }

        @Override
        public String toString() {
            return "Spec{" + name + " desc=" + description + " usage=" + usage
                    + " perm=" + permission + " aliases=" + aliases + "}";
        }
    }

    /**
     * 解析插件的 plugin.yml 命令段（优先用 C++ manifest v2 的 {@code c|} 行）。
     *
     * <p>读不到 plugin.yml（{@code getResource} 为 null / 读失败）返回空列表——
     * 调用方据此"该插件没有命令"，不抛异常打断插件加载。
     *
     * @param plugin 已注入 classloader 的插件（回退路径的 {@code getResource} 走它自己的 jar）
     * @return 命令元数据（按 plugin.yml / manifest 出现顺序）
     */
    public static List<Spec> parse(final JavaPlugin plugin) {
        if (plugin == null) {
            throw new IllegalArgumentException("PluginYmlCommands.parse: plugin 不能为 null");
        }
        final String pluginName = plugin.getName();
        final List<Spec> specs;
        if (PluginYmlManifest.available()) {
            warnManifestIssues(pluginName);
            if (PluginYmlManifest.version2()) {
                specs = fromManifestRows(PluginYmlManifest.commandsFor(pluginName));
                log("[command] plugin=" + pluginName + " source=manifest c=" + specs.size()
                        + "（C++ 已解析 plugin.yml 的 commands:，Java 不再解 YAML）");
            } else {
                specs = parsePluginYml(plugin);
                log("[command] plugin=" + pluginName
                        + " source=plugin.yml（回退：旧 manifest v1 无 c| 行）c=" + specs.size());
            }
            // 权限注册与命令同一批元数据（v2 走 p| 行；v1 走回退；每插件幂等一次）。
            PluginYmlPermissions.register(plugin);
        } else {
            // 没有 manifest（默认 in-process 运行）：保持原行为且不打印。
            specs = parsePluginYml(plugin);
        }
        return specs;
    }

    // ---------------------------------------------------------------- manifest v2

    private static List<Spec> fromManifestRows(
            final List<PluginYmlManifest.CommandRow> rows) {
        if (rows.isEmpty()) {
            return Collections.emptyList();
        }
        final List<Spec> specs = new ArrayList<>(rows.size());
        for (final PluginYmlManifest.CommandRow row : rows) {
            final Spec spec = new Spec(row.name());
            spec.description = row.description();
            spec.usage = row.usage();
            spec.permission = row.permission();
            spec.permissionMessage = row.permissionMessage();
            for (final String alias : row.aliases()) {
                if (!alias.isEmpty()) {
                    spec.aliases.add(alias);
                }
            }
            specs.add(spec);
        }
        return Collections.unmodifiableList(specs);
    }

    private static void warnManifestIssues(final String pluginName) {
        if (manifestWarned) {
            return;
        }
        final int malformed = PluginYmlManifest.malformedRowCount();
        final int unknown = PluginYmlManifest.unknownRowCount();
        if (malformed == 0 && unknown == 0) {
            return;
        }
        manifestWarned = true;
        log("[command] WARN manifest 扩展行异常: malformed=" + malformed + " unknown="
                + unknown + "（已跳过；插件=" + pluginName + "）");
    }

    // ------------------------------------- 旧 C++ v1 回退：有界解析 plugin.yml

    private static List<Spec> parsePluginYml(final JavaPlugin plugin) {
        final InputStream in = plugin.getResource(PLUGIN_YML);
        if (in == null) {
            return Collections.emptyList();
        }
        final List<String> lines;
        try (InputStream stream = in) {
            lines = readLines(stream);
        } catch (IOException ex) {
            plugin.getLogger().warning("[command] 读取 plugin.yml 失败，命令未注册: "
                    + ex.getMessage());
            return Collections.emptyList();
        }
        return parseLines(plugin, lines);
    }

    private static List<String> readLines(final InputStream in) throws IOException {
        final List<String> lines = new ArrayList<>();
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(in, StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                lines.add(line);
            }
        }
        return lines;
    }

    private static List<Spec> parseLines(final JavaPlugin plugin, final List<String> lines) {
        final List<Spec> specs = new ArrayList<>();
        boolean inCommands = false;
        int commandIndent = -1;
        Spec current = null;
        boolean aliasesBlock = false;
        boolean sawContent = false;
        boolean warnedFormat = false;

        for (int i = 0; i < lines.size(); i++) {
            final String raw = lines.get(i);
            final int indent = indentOf(raw);
            if (indent < 0) {
                if (inCommands) {
                    plugin.getLogger().warning("[command] plugin.yml 第 " + (i + 1)
                            + " 行缩进含 TAB（YAML 不允许），该行跳过: " + raw);
                }
                continue;
            }
            final String content = stripComment(raw).trim();
            if (content.isEmpty()) {
                continue; // 空行 / 整行注释
            }
            if (!inCommands) {
                if (indent == 0 && "commands:".equals(content)) {
                    inCommands = true;
                    commandIndent = -1;
                }
                continue;
            }
            if (indent == 0) {
                break; // 下一个顶层键（如 permissions:）
            }
            sawContent = true;
            if (commandIndent < 0) {
                commandIndent = indent;
            }
            if (indent <= commandIndent) {
                // 新命令条目：必须是 "name:"（冒号结尾），不支持流式 map
                if (!content.endsWith(":")) {
                    if (!warnedFormat) {
                        warnedFormat = true;
                        plugin.getLogger().warning("[command] plugin.yml 第 " + (i + 1)
                                + " 行不是命令条目（期望 'name:'，不支持流式 map），已跳过: "
                                + content);
                    }
                    current = null;
                    aliasesBlock = false;
                    continue;
                }
                final String name = unquote(content.substring(0, content.length() - 1));
                if (name.isEmpty()) {
                    plugin.getLogger().warning("[command] plugin.yml 第 " + (i + 1)
                            + " 行命令名为空，已跳过");
                    current = null;
                    aliasesBlock = false;
                    continue;
                }
                current = new Spec(name);
                specs.add(current);
                aliasesBlock = false;
                continue;
            }
            if (current == null) {
                continue;
            }
            if (aliasesBlock && content.startsWith("-")
                    && (content.length() == 1 || Character.isWhitespace(content.charAt(1)))) {
                final String alias = unquote(content.substring(1).trim());
                if (!alias.isEmpty()) {
                    current.aliases.add(alias);
                }
                continue;
            }
            aliasesBlock = false;
            final int colon = content.indexOf(':');
            if (colon < 0) {
                plugin.getLogger().warning("[command] plugin.yml 第 " + (i + 1)
                        + " 行不是键值对，已跳过: " + content);
                continue;
            }
            final String key = content.substring(0, colon).trim().toLowerCase(Locale.ENGLISH);
            final String value = content.substring(colon + 1).trim();
            switch (key) {
                case "description":
                    current.description = unquote(value);
                    break;
                case "usage":
                    current.usage = unquote(value);
                    break;
                case "permission":
                    current.permission = unquote(value);
                    break;
                case "permission-message":
                    current.permissionMessage = unquote(value);
                    break;
                case "aliases":
                    if (value.isEmpty()) {
                        aliasesBlock = true;
                    } else {
                        parseInlineList(value, current.aliases);
                    }
                    break;
                default:
                    // 未知键（Bukkit 也忽略）；aliases 之外的嵌套块不支持 → 不建命令、不报错
                    break;
            }
        }

        if (inCommands && specs.isEmpty() && sawContent) {
            plugin.getLogger().warning("[command] plugin.yml 的 commands 段有内容但未解析出任何命令"
                    + "（不支持流式 map / 多行标量？）插件=" + plugin.getName());
        }
        return specs;
    }

    // ---------------------------------------------------------------- 文本工具

    /** 前导空格数；含 TAB 的缩进返回 -1（YAML 不允许 tab 缩进）。 */
    private static int indentOf(final String raw) {
        int n = 0;
        while (n < raw.length() && raw.charAt(n) == ' ') {
            n++;
        }
        if (n < raw.length() && raw.charAt(n) == '\t') {
            return -1;
        }
        return n;
    }

    /** 剥掉行尾注释（引号内的 # 不算注释；# 前必须是行首或空白）。 */
    private static String stripComment(final String line) {
        boolean single = false;
        boolean dbl = false;
        for (int i = 0; i < line.length(); i++) {
            final char c = line.charAt(i);
            if (c == '\'' && !dbl) {
                single = !single;
            } else if (c == '"' && !single) {
                dbl = !dbl;
            } else if (c == '#' && !single && !dbl
                    && (i == 0 || Character.isWhitespace(line.charAt(i - 1)))) {
                return line.substring(0, i);
            }
        }
        return line;
    }

    /** 去掉成对引号并还原转义（与 Bukkit plugin.yml 的常见写法一致）。 */
    private static String unquote(final String value) {
        if (value == null) {
            return "";
        }
        final String v = value.trim();
        if (v.length() >= 2) {
            final char first = v.charAt(0);
            final char last = v.charAt(v.length() - 1);
            if (first == '\'' && last == '\'') {
                return v.substring(1, v.length() - 1).replace("''", "'");
            }
            if (first == '"' && last == '"') {
                return v.substring(1, v.length() - 1)
                        .replace("\\\"", "\"").replace("\\\\", "\\")
                        .replace("\\n", "\n").replace("\\r", "\r").replace("\\t", "\t");
            }
        }
        return v;
    }

    /** 解析 {@code [a, b]} 或 {@code a, b} 形式的别名列表。 */
    private static void parseInlineList(final String value, final List<String> out) {
        String v = value.trim();
        if (v.startsWith("[") && v.endsWith("]")) {
            v = v.substring(1, v.length() - 1);
        }
        if (v.isEmpty()) {
            return;
        }
        for (final String part : v.split(",")) {
            final String item = unquote(part.trim());
            if (!item.isEmpty()) {
                out.add(item);
            }
        }
    }

    private static void log(final String line) {
        System.out.println(line);
    }
}
