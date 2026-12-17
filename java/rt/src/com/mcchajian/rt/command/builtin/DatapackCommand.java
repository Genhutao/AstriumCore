package com.mcchajian.rt.command.builtin;

import java.util.List;
import java.util.Locale;

import org.bukkit.command.CommandSender;

import com.mcchajian.rt.command.CommandFunctions;

/**
 * {@code /datapack <list [available|enabled]|enable <name> [first|last|before <name>|after <name>]|disable <name>>}
 * —— 世界数据包运行期管理（真实影响函数/标签查找）。
 *
 * <p><b>真实语义（诚实范围）</b>：本运行时的数据包内容消费方是命令函数与函数标签引擎
 * （{@link CommandFunctions}）。启用/禁用会立即刷新函数/标签查找与 {@code #minecraft:load}/
 * {@code #minecraft:tick} 列表（禁用包里的函数立刻变 Unknown、标签停止执行；重新启用后恢复）。
 * 包描述取自 {@code pack.mcmeta}。管理状态仅存在于当前进程（不写回 {@code level.dat} 的
 * {@code DataPacks}，重启后恢复为全部启用）；模组 jar 内的函数/标签始终可用，不受数据包
 * 启停影响；压缩包（zip）形式的数据包不支持。
 *
 * <p>权限：{@code minecraft.command.datapack}（默认 OP）。
 */
public final class DatapackCommand implements BuiltinCommand {

    @Override
    public String name() {
        return "datapack";
    }

    @Override
    public String permission() {
        return "minecraft.command.datapack";
    }

    @Override
    public List<String> aliases() {
        return List.of();
    }

    @Override
    public String usage() {
        return "/datapack <list [available|enabled]|enable <name> [first|last|before <name>|after <name>]|disable <name>>";
    }

    @Override
    public String description() {
        return "世界数据包运行期管理（真实影响函数/标签查找）";
    }

    @Override
    public boolean execute(final CommandSender sender, final String label, final String[] args) {
        if (args == null || args.length == 0) {
            return list(sender, "enabled");
        }
        final String action = args[0].toLowerCase(Locale.ROOT);
        switch (action) {
            case "list": {
                if (args.length > 2) {
                    return CommandSupport.usage(sender, this);
                }
                final String mode = args.length == 2 ? args[1].toLowerCase(Locale.ROOT) : "enabled";
                if (!mode.equals("enabled") && !mode.equals("available")) {
                    return CommandSupport.error(sender, "Invalid list mode: " + args[1]
                            + " (expected available or enabled).");
                }
                return list(sender, mode);
            }
            case "enable":
                return enable(sender, args);
            case "disable":
                return disable(sender, args);
            default:
                return CommandSupport.error(sender, "Unknown datapack action: " + args[0]
                        + " (expected list, enable, or disable).");
        }
    }

    private boolean list(final CommandSender sender, final String mode) {
        final List<CommandFunctions.DatapackEntry> entries = CommandFunctions.datapackEntries();
        final StringBuilder shown = new StringBuilder();
        int count = 0;
        for (final CommandFunctions.DatapackEntry entry : entries) {
            final boolean want = mode.equals("enabled") ? entry.enabled : !entry.enabled;
            if (!want) {
                continue;
            }
            if (count > 0) {
                shown.append(", ");
            }
            shown.append(entry.name).append(" (\"").append(entry.description).append("\")");
            count++;
        }
        if (mode.equals("enabled")) {
            if (count == 0) {
                CommandSupport.send(sender, "No data packs are enabled (world datapacks: none enabled;"
                        + " mod jar functions/tags are always consulted).");
            } else {
                CommandSupport.send(sender, "Enabled data packs (" + count + "): " + shown);
            }
        } else {
            if (count == 0) {
                CommandSupport.send(sender, "No disabled data packs are available.");
            } else {
                CommandSupport.send(sender, "Available (disabled) data packs (" + count + "): " + shown);
            }
        }
        return true;
    }

    private boolean enable(final CommandSender sender, final String[] args) {
        if (args.length < 2 || args.length > 4) {
            return CommandSupport.usage(sender, this);
        }
        final String name = args[1];
        String position = "last";
        if (args.length == 3) {
            position = args[2].toLowerCase(Locale.ROOT);
        } else if (args.length == 4) {
            final String dir = args[2].toLowerCase(Locale.ROOT);
            if (!dir.equals("before") && !dir.equals("after")) {
                return CommandSupport.error(sender, "Invalid datapack position: " + args[2]
                        + " (expected first, last, before <pack>, or after <pack>).");
            }
            position = dir + ":" + args[3];
        }
        final String result = CommandFunctions.enableDatapack(name, position);
        switch (result) {
            case "ok":
                CommandSupport.send(sender, "Enabled data pack " + name + " (position: " + position
                        + "; function/tag lookup reloaded; in-memory only, not persisted to level.dat)");
                return true;
            case "already_enabled":
                return CommandSupport.error(sender, "Data pack " + name + " is already enabled.");
            case "unknown":
                return CommandSupport.error(sender, "Unknown data pack: " + name);
            case "unknown_anchor":
                return CommandSupport.error(sender, "Unknown data pack anchor: "
                        + position.substring(position.indexOf(':') + 1));
            case "disabled_anchor":
                return CommandSupport.error(sender, "Data pack anchor "
                        + position.substring(position.indexOf(':') + 1) + " is disabled.");
            case "invalid_position":
                return CommandSupport.error(sender, "Invalid datapack position: " + position
                        + " (expected first, last, before <pack>, or after <pack>).");
            default:
                return CommandSupport.error(sender, "Failed to enable data pack " + name + ": " + result);
        }
    }

    private boolean disable(final CommandSender sender, final String[] args) {
        if (args.length != 2) {
            return CommandSupport.usage(sender, this);
        }
        final String name = args[1];
        final String result = CommandFunctions.disableDatapack(name);
        switch (result) {
            case "ok":
                CommandSupport.send(sender, "Disabled data pack " + name
                        + " (function/tag lookup reloaded; in-memory only, not persisted to level.dat)");
                return true;
            case "already_disabled":
                return CommandSupport.error(sender, "Data pack " + name + " is already disabled.");
            case "unknown":
                return CommandSupport.error(sender, "Unknown data pack: " + name);
            default:
                return CommandSupport.error(sender, "Failed to disable data pack " + name + ": " + result);
        }
    }

    @Override
    public List<String> tabComplete(final CommandSender sender, final String[] args) {
        if (args == null || args.length == 0) {
            return List.of("list", "enable", "disable");
        }
        if (args.length == 1) {
            return List.of("list", "enable", "disable");
        }
        final String first = args[0].toLowerCase(Locale.ROOT);
        if (args.length == 2) {
            final List<String> names = new java.util.ArrayList<String>();
            for (final CommandFunctions.DatapackEntry entry : CommandFunctions.datapackEntries()) {
                if (first.equals("disable") ? entry.enabled
                        : (first.equals("enable") ? !entry.enabled : true)) {
                    names.add(entry.name);
                }
            }
            return names;
        }
        if (args.length == 3 && first.equals("enable")) {
            return List.of("first", "last", "before", "after");
        }
        return List.of();
    }
}
