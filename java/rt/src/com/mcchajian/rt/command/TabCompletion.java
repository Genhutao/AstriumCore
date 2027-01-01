package com.mcchajian.rt.command;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

import org.bukkit.Server;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.SimpleCommandMap;

/**
 * Tab 补全核心（命令名 + 参数），供 {@link CommandRegistry}（扁平候选，Bukkit 语义）
 * 与 {@link CommandSuggestions}（774 网络包，需要 start/length）共用。
 *
 * <p><b>与 Bukkit 语义的对齐</b>：
 * <ul>
 *   <li><b>命令名阶段</b>（命令行还没有空格）：候选 = 命令表里的裸名、别名
 *       <b>与 {@code prefix:label} 命名空间键</b>（两者都是可输入的命令名：
 *       {@code /gamemode} 与 {@code /minecraft:gamemode} 等价）+ 权限表里的内置
 *       命令名，按输入前缀大小写不敏感过滤、去重、排序、截断上限；大小写不影响
 *       匹配。命名空间键必须给：真实 Paper/Bukkit 抓包对 {@code "/"} 返回 207 条
 *       = 裸名 102 + 命名空间 105（{@code minecraft:} 89 + {@code bukkit:/paper:/
 *       spigot:} 16），漏掉就是 88 条；</li>
 *   <li><b>参数阶段</b>（已有空格）：标签先查命令表 → 命中则委托该命令的
 *       {@code tabComplete}（{@link org.bukkit.command.PluginCommand} 会转给插件的
 *       {@code TabCompleter}）；查不到再看是不是权限表里的内置命令名（用静态参数表）；
 *       两者都不是 = <b>未知命令</b>（{@link Result#known} = false）；</li>
 *   <li><b>null vs 空 list</b>：未知命令 → 未知（上层返回 null，Bukkit 语义）；
 *       已知命令但没有候选 → 空 list（明确的"没有建议"）；</li>
 *   <li><b>结果后处理</b>：命令/插件返回的候选统一按最后一段前缀过滤
 *       （客户端会用建议替换该段），大小写不敏感去重，排序，截断到
 *       {@link #DEFAULT_LIMIT} 条；</li>
 *   <li><b>start/length</b>：相对<b>收到的原始文本</b>（可能带前导 {@code /}），
 *       指向正在补全的最后一段 token —— 与 vanilla
 *       {@code ClientboundCommandSuggestionsPacket(id, start, length, suggestions)}
 *       的语义一致（paper-1.21.11 的 {@code ServerGamePacketListenerImpl}
 *       在解析前只 skip 前导 '/'，因此偏移相对原始字符串）。</li>
 * </ul>
 *
 * <p>线程安全：无状态（只读命令表/权限表的并发结构 + 调用方传入的 sender）。
 */
final class TabCompletion {

    /**
     * 一次补全最多返回的候选数（vanilla Paper 侧上限 1000）。
     *
     * <p>上限必须与 Paper 同量级：{@code "/"} 的命令名阶段真实返回
     * 102（裸名）+ 105（{@code prefix:label}）= 207 条；旧的 100 条上限会把
     * 命名空间键全部截掉（Paper 不截）。1000 仍远低于 native 侧 1 MiB payload 硬顶。
     */
    static final int DEFAULT_LIMIT = 1000;

    /** 候选排序：先按小写字典序，再按原文（同小写时大小写敏感次序稳定）。 */
    static final Comparator<String> NAME_ORDER =
            Comparator.comparing((String value) -> value.toLowerCase(Locale.ENGLISH))
                    .thenComparing(Comparator.naturalOrder());

    private TabCompletion() {
    }

    /** 一次补全的结果。 */
    static final class Result {
        /** 建议替换区间起点（相对原始输入文本，含前导 '/' 的偏移）。 */
        final int start;
        /** 建议替换区间长度（正在补全的 token 长度；末尾空格时为 0）。 */
        final int length;
        /** 是否是可以识别的命令（命令表或内置命令名）；false = 未知命令。 */
        final boolean known;
        /** 已去重/排序/限长的候选（不可变）。 */
        final List<String> candidates;

        Result(final int start, final int length, final boolean known,
               final List<String> candidates) {
            this.start = start;
            this.length = length;
            this.known = known;
            this.candidates = candidates;
        }
    }

    /**
     * 计算一次补全。
     *
     * @param sender 发送者（用于插件补全器的权限过滤；不能为 null）
     * @param text 原始输入文本（可带前导 '/'；null 视作空串）
     * @param explicitArgs 调用方已切好的参数（null = 从 text 现切）；仅在参数阶段生效
     * @param map 命令表（null = 只用内置命令数据，不查插件命令）
     * @return 结果（永不为 null）
     */
    static Result complete(final CommandSender sender, final String text,
                           final String[] explicitArgs, final SimpleCommandMap map) {
        if (sender == null) {
            throw new IllegalArgumentException("TabCompletion.complete: sender 不能为 null");
        }
        final String raw = (text == null) ? "" : text;
        final boolean slash = raw.startsWith("/");
        final int base = slash ? 1 : 0;
        final String line = raw.substring(base);
        final Server server = (map != null) ? map.server() : org.bukkit.Bukkit.getServer();

        final int spaceIndex = line.indexOf(' ');
        if (spaceIndex < 0) {
            // ---------------- 命令名阶段：整个 line 是命令名前缀 ----------------
            // P0 安全（tab_complete 泄露 OP 命令名）：候选必须与 NetworkCommandTree 的
            // declare_commands 树<b>同源</b>——同一份「按 sender 权限裁剪」视图
            // （usableBy = Command#testPermissionSilent = SimpleCommandMap#dispatch 的判定），
            // 绝不再直接遍历 getKnownCommands() 全表。
            if (map != null) {
                final var view = NetworkCommandTree.usableView(sender, map);
                final List<String> matches = line.isEmpty() ? view.names : view.matching(line);
                final List<String> visible = view.containsAdvancement
                        ? currentAdvancementPermission(matches, sender, map, line) : matches;
                // Preserve the full root view. Only non-empty prefixes use the suggestion limit.
                return new Result(base, line.length(), true, !line.isEmpty() && visible.size() > DEFAULT_LIMIT
                        ? visible.subList(0, DEFAULT_LIMIT) : visible);
            }
            final List<String> names = allowedBuiltinNames(sender, server);
            return new Result(base, line.length(), true, line.isEmpty()
                    ? names : finish(names, line, DEFAULT_LIMIT, false));
        }

        final String label = line.substring(0, spaceIndex);
        final String rest = line.substring(spaceIndex + 1);
        final int lastSpace = line.lastIndexOf(' ');
        final int tokenStart = base + lastSpace + 1;
        final int tokenLength = line.length() - (lastSpace + 1);
        final String token = line.substring(lastSpace + 1);

        final String[] args = (explicitArgs != null) ? explicitArgs : splitArgs(rest);
        final Command command = (map != null) ? map.getCommand(label) : null;
        final boolean known;
        final List<String> provided;
        if (command != null) {
            // 同源权限过滤：无权限的命令在 Paper 裁剪后的 dispatcher 里根本不存在，
            // getCompletionSuggestions 返回空 —— 本实现同样不补全、不暴露参数候选。
            if (!NetworkCommandTree.usableBy(command, sender)) {
                return new Result(tokenStart, tokenLength, false,
                        java.util.Collections.<String>emptyList());
            }
            known = true;
            provided = command.tabComplete(sender, label.toLowerCase(Locale.ENGLISH), args);
        } else {
            final List<String> builtinNames = BuiltinCommands.nameView(server);
            final boolean builtin = containsIgnoreCase(builtinNames, label)
                    && NetworkCommandTree.permittedBuiltin(
                            sender, label.toLowerCase(Locale.ENGLISH));
            known = builtin;
            provided = builtin ? BuiltinCommands.tabComplete(label, args) : null;
        }
        final List<String> candidates = (provided == null)
                ? java.util.Collections.<String>emptyList()
                : finish(provided, token, DEFAULT_LIMIT, args.length == 4 && NetworkCommandTree.isAdvancement(command));
        return new Result(tokenStart, tokenLength, known, candidates);
    }

    private static List<String> currentAdvancementPermission(final List<String> names, final CommandSender sender,
                                                              final SimpleCommandMap map, final String prefix) {
        // A cached root view must respect a revoked advancement permission immediately.
        if (map == null || (!"advancement".regionMatches(true, 0, prefix, 0, prefix.length())
                && !"minecraft:advancement".regionMatches(true, 0, prefix, 0, prefix.length()))) {
            return names;
        }
        final Command advancement = map.getCommand("minecraft:advancement");
        if (!NetworkCommandTree.isAdvancement(advancement) || NetworkCommandTree.usableBy(advancement, sender)) {
            return names;
        }
        final boolean sameBareCommand = map.getCommand("advancement") == advancement;
        if (!names.contains("minecraft:advancement") && !(sameBareCommand && names.contains("advancement"))) {
            return names;
        }
        return names.stream().filter(name -> !name.equals("minecraft:advancement")
                && !(sameBareCommand && name.equals("advancement"))).toList();
    }

    /** 输入文本里"最后一段 token"的区间（失败兜底/空建议也用同一套偏移语义）。 */
    static int[] range(final String text) {
        final String raw = (text == null) ? "" : text;
        final int base = raw.startsWith("/") ? 1 : 0;
        final String line = raw.substring(base);
        final int lastSpace = line.lastIndexOf(' ');
        if (lastSpace < 0) {
            return new int[] {base, line.length()};
        }
        return new int[] {base + lastSpace + 1, line.length() - (lastSpace + 1)};
    }

    /** 参数切分：保留尾部空 token（"cmd " → {@code [""]}），与补全器约定一致。 */
    private static String[] splitArgs(final String rest) {
        if (rest.isEmpty()) {
            return new String[] {""};
        }
        return rest.split("\\s+", -1);
    }

    /**
     * 无命令表时的内置命令名候选（真实权限表反推 + 同一权限判定）。
     *
     * <p>与 {@link NetworkCommandTree#permittedBuiltin} 同源：无权限的内置命令名不会
     * 出现在候选里（P0：补全绝不泄露 sender 用不了的命令名）。
     *
     * @param sender 权限视角（不能为 null）
     * @param server 服务器（null → Bukkit 当前服务器）
     * @return 有序、去重、不可变的候选（可能为空）
     */
    private static List<String> allowedBuiltinNames(final CommandSender sender,
                                                    final Server server) {
        final List<String> known = BuiltinCommands.nameView(server);
        final List<String> out = new ArrayList<>(known.size());
        for (final String name : known) {
            if (NetworkCommandTree.permittedBuiltin(sender, name)) {
                out.add(name);
            }
        }
        out.sort(NAME_ORDER);
        return java.util.Collections.unmodifiableList(out);
    }

    private static boolean containsIgnoreCase(final List<String> names, final String value) {
        if (value == null) {
            return false;
        }
        for (final String name : names) {
            if (name.equalsIgnoreCase(value)) {
                return true;
            }
        }
        return false;
    }

    /** 过滤（最后一段前缀，大小写不敏感）→ 去重 → 排序 → 截断。 */
    private static List<String> finish(final List<String> candidates, final String token,
                                       final int limit, final boolean resourceKey) {
        final List<String> distinct = BuiltinCommands.distinct(candidates);
        final String prefix = (token == null) ? "" : token.toLowerCase(Locale.ENGLISH);
        final List<String> filtered = new ArrayList<>(distinct.size());
        for (final String candidate : distinct) {
            if (candidate.isEmpty()) {
                continue;
            }
            final String lower = candidate.toLowerCase(Locale.ENGLISH);
            if (resourceKey ? !matchesResource(prefix, lower) : !lower.startsWith(prefix)) {
                continue;
            }
            filtered.add(candidate);
        }
        filtered.sort(NAME_ORDER);
        if (filtered.size() <= limit) {
            return java.util.Collections.unmodifiableList(filtered);
        }
        return java.util.Collections.unmodifiableList(new ArrayList<>(filtered.subList(0, limit)));
    }

    private static boolean matchesResource(final String prefix, final String id) {
        final int colon = id.indexOf(':');
        if (prefix.indexOf(':') >= 0 || colon < 0) {
            return matchesWordPrefix(prefix, id);
        }
        return matchesWordPrefix(prefix, id.substring(0, colon))
                || matchesWordPrefix(prefix, id.substring(colon + 1));
    }

    private static boolean matchesWordPrefix(final String prefix, final String text) {
        int start = 0;
        do {
            if (text.startsWith(prefix, start)) {
                return true;
            }
            start = text.indexOf('_', start) + 1;
        } while (start > 0);
        return false;
    }
}
