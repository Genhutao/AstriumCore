package com.mcchajian.rt.command.builtin;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;

import com.mcchajian.rt.command.CommandRegistry;

/**
 * {@code /help [command]} —— 列出当前发送者<b>有权限使用</b>的命令，或查看某命令的
 * usage/描述。
 *
 * <p>数据源：进程命令表（{@link CommandRegistry#commandMap()}，内置命令与插件命令同表）
 * + 每个命令的真实 {@code testPermissionSilent(sender)}。因此列表不是硬编码的：
 * 插件注册的命令、内置命令、别名都在同一份真实数据里。
 *
 * <p>权限：{@code minecraft.command.help}（vanilla 默认所有人可用）。
 */
public final class HelpCommand implements BuiltinCommand {

    /** 每行最多列出的命令数（可读性；不改变"列出全部"的语义）。 */
    private static final int PER_LINE = 6;

    @Override
    public String name() {
        return "help";
    }

    @Override
    public String permission() {
        return "minecraft.command.help";
    }

    @Override
    public List<String> aliases() {
        return List.of("?");
    }

    @Override
    public String usage() {
        return "/help [command]";
    }

    @Override
    public String description() {
        return "列出可用命令或查看命令用法";
    }

    @Override
    public boolean execute(final CommandSender sender, final String label, final String[] args) {
        if (args.length > 1) {
            return CommandSupport.usage(sender, this);
        }
        if (args.length == 1) {
            return describe(sender, args[0]);
        }
        return listAll(sender);
    }

    /** {@code /help <command>}：只显示该命令自身的 usage/描述（权限过滤同列表）。 */
    private static boolean describe(final CommandSender sender, final String name) {
        final Command command = CommandRegistry.commandMap().getCommand(name);
        if (command == null) {
            return CommandSupport.error(sender, "Unknown command: " + name);
        }
        if (!command.testPermissionSilent(sender)) {
            CommandSupport.send(sender, CommandSupport.PERMISSION_DENIED);
            return true;
        }
        final String commandName = command.getName();
        CommandSupport.send(sender, "Command: /" + commandName);
        final String description = command.getDescription();
        if (description != null && !description.isEmpty()) {
            CommandSupport.send(sender, "Description: " + description);
        }
        final String usage = command.getUsage();
        CommandSupport.send(sender, "Usage: "
                + (usage == null || usage.isEmpty() ? "/" + commandName : usage));
        return true;
    }

    /** {@code /help}：按权限过滤的命令名列表（排序、去重、分行）。 */
    private static boolean listAll(final CommandSender sender) {
        final Set<String> available = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        for (final Command command : CommandRegistry.commandMap().getCommands()) {
            if (command == null || command.getName() == null || command.getName().isEmpty()) {
                continue;
            }
            if (command.testPermissionSilent(sender)) {
                available.add(command.getName());
            }
        }
        if (available.isEmpty()) {
            CommandSupport.send(sender, "No commands are available to you.");
            return true;
        }
        CommandSupport.send(sender, "Available commands (" + available.size() + "):");
        final List<String> names = new ArrayList<>(available);
        for (int start = 0; start < names.size(); start += PER_LINE) {
            final int end = Math.min(start + PER_LINE, names.size());
            CommandSupport.send(sender, "  " + String.join(", ", names.subList(start, end)));
        }
        return true;
    }

    @Override
    public List<String> tabComplete(final CommandSender sender, final String[] args) {
        if (args.length != 1) {
            return List.of();
        }
        final List<String> names = new ArrayList<>();
        for (final Command command : CommandRegistry.commandMap().getCommands()) {
            if (command != null && command.getName() != null
                    && command.testPermissionSilent(sender)) {
                names.add(command.getName());
            }
        }
        return names;
    }
}
