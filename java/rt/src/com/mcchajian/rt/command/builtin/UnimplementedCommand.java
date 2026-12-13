package com.mcchajian.rt.command.builtin;

import java.util.Collections;
import java.util.List;

import org.bukkit.command.CommandSender;

/**
 * 已知内置命令名但<b>本运行时没有执行器</b>的命令：执行时给出明确、可诊断的错误，
 * 而不是让补全出现过的命令在分发时退化成 "Unknown command"。
 *
 * <p>这不是"静默空操作"：消息里带命令名、权限名与缺失原因，便于定位缺哪个子系统。
 * 设计原则（与全仓"不伪造"铁律一致）：没有真实数据源就明确报错，绝不返回
 * 看起来合理的假结果（例如假 seed、假天气、假白名单）。
 *
 * <p>手写真实实现（命令执行子系统 P1-13）。
 */
public final class UnimplementedCommand implements BuiltinCommand {

    private final String name;
    private final String permission;
    private final String reason;

    /**
     * @param name 命令名
     * @param permission 权限名（真实权限表里的名字）
     * @param reason 缺失原因（写清"缺什么数据源"，不是笼统占位）
     */
    public UnimplementedCommand(final String name, final String permission, final String reason) {
        this.name = name;
        this.permission = permission;
        this.reason = reason;
    }

    @Override
    public String name() {
        return name;
    }

    @Override
    public String permission() {
        return permission;
    }

    @Override
    public List<String> aliases() {
        return Collections.emptyList();
    }

    @Override
    public boolean execute(final CommandSender sender, final String label, final String[] args) {
        CommandSupport.send(sender, "Command '/" + name + "' is registered in this runtime"
                + " (permission " + permission + ") but has no executor yet: " + reason
                + "（不伪造命令结果）");
        return true;
    }

    @Override
    public String usage() {
        return "/" + name;
    }

    @Override
    public String description() {
        return "已知内置命令（无执行器）";
    }
}
