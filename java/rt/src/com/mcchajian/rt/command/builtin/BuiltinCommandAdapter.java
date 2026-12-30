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
        return builtin.execute(sender, commandLabel, args == null ? new String[0] : args);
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
