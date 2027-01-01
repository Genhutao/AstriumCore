package com.mcchajian.rt.command.builtin;

import java.util.ArrayList;
import java.util.List;

import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;

/**
 * 把 {@link BuiltinCommand} 适配成真实 {@link Command}，从而进入
 * {@link org.bukkit.command.SimpleCommandMap} 的同一张命令表（与插件命令共用
 * 查找/分发/补全路径，Bukkit 语义一致）。
 *
 * <p><b>权限</b>：统一在本类检查（{@link CommandSender#hasPermission(String)}），
 * 无权限发送 {@link CommandSupport#PERMISSION_DENIED} 并返回 {@code true}
 * （命令已被"处理"——只是被拒绝，符合 Bukkit {@code Command#execute} 语义）。
 *
 * <p>手写真实实现（命令执行子系统 P1-13）。
 */
public final class BuiltinCommandAdapter extends Command {

    /** 被适配的真实执行器。 */
    private final BuiltinCommand builtin;

    /**
     * @param builtin 真实执行器（不能为 null）
     */
    public BuiltinCommandAdapter(final BuiltinCommand builtin) {
        super(builtin.name(), builtin.description(), builtin.usage(),
                new ArrayList<>(builtin.aliases()));
        this.builtin = builtin;
        // 权限字段真实写入：/help 的权限过滤、Command#testPermission、插件 introspection 都读它。
        setPermission(builtin.permission());
    }

    /** 被适配的执行器（运行时扩展：/help 读 usage/description 用）。 */
    public BuiltinCommand builtin() {
        return builtin;
    }

    @Override
    public boolean execute(final CommandSender sender, final String commandLabel,
                           final String[] args) {
        if (sender == null) {
            throw new IllegalArgumentException("BuiltinCommandAdapter.execute: sender 不能为 null");
        }
        if (!sender.hasPermission(builtin.permission())) {
            com.mcchajian.rt.command.CommandResults.fail();
            sender.sendMessage(CommandSupport.PERMISSION_DENIED);
            return true;
        }
        return builtin.execute(sender, commandLabel, args == null ? new String[0] : joinSelectors(args));
    }

    // SimpleCommandMap uses Bukkit's ordinary whitespace-delimited arguments.
    // Reassemble bracketed selector tokens for built-ins only. Keep the fast path
    // allocation-free and leave broken or oversized selectors to the real parser.
    static String[] joinSelectors(String[] args) {
        ArrayList<String> result = null;
        int from = 0;
        for (int i = 0; i + 1 < args.length; i++) {
            String start = args[i];
            if (start == null || start.length() < 3 || start.charAt(0) != '@'
                    || start.charAt(2) != '[' || "aprsen".indexOf(start.charAt(1)) < 0
                    || start.endsWith("]") && start.indexOf('[', 3) < 0
                    && start.indexOf('"') < 0 && start.indexOf('\'') < 0) continue;
            int end = i, length = start.length(), lists = 0;
            char quote = 0;
            boolean closed = false;
            scan: while (end < args.length && length <= 8192) {
                String part = args[end];
                for (int j = end == i ? 3 : 0; j < part.length(); j++) {
                    char next = part.charAt(j);
                    if (quote != 0) {
                        if (next == '\\') j++;
                        else if (next == quote) quote = 0;
                    } else if (next == '"' || next == '\'') {
                        quote = next;
                    } else if (next == '[') {
                        if (++lists > 32) break scan;
                    } else if (next == ']') {
                        if (lists > 0) {
                            lists--;
                        } else {
                            closed = j == part.length() - 1;
                            break scan;
                        }
                    }
                }
                if (++end < args.length) {
                    if (args[end] == null) break;
                    length += 1 + args[end].length();
                }
            }
            if (!closed || end == i) continue;
            if (result == null) result = new ArrayList<>(args.length - 1);
            for (; from < i; from++) result.add(args[from]);
            StringBuilder joined = new StringBuilder(length).append(start);
            for (int j = i + 1; j <= end; j++) joined.append(' ').append(args[j]);
            result.add(joined.toString());
            from = end + 1;
            i = end;
        }
        if (result == null) return args;
        for (; from < args.length; from++) result.add(args[from]);
        return result.toArray(String[]::new);
    }

    @Override
    public List<String> tabComplete(final CommandSender sender, final String alias,
                                    final String[] args) {
        return builtin.tabComplete(sender, args == null ? new String[0] : args);
    }

    @Override
    public String toString() {
        return "BuiltinCommand{" + builtin.name() + "}";
    }
}
