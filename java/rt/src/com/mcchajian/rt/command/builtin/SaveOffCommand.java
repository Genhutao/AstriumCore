package com.mcchajian.rt.command.builtin;

import java.util.List;

import org.bukkit.command.CommandSender;

/**
 * {@code /save-off} —— 关闭自动保存开关（记录真实进程内状态 {@link AutoSaveState}）。
 *
 * <p><b>诚实边界</b>：宿主没有周期自动保存调度器，因此没有"后台自动落盘"可切换；
 * 本命令只把开关状态置为 off 并如实说明；不影响手动 {@code /save-all}
 * （{@code /save-all} 仍真实写回脏区块）。不伪造"已停止落盘"。
 *
 * <p>权限：{@code minecraft.command.save-off}（默认 OP）。
 */
public final class SaveOffCommand implements BuiltinCommand {

    @Override
    public String name() {
        return "save-off";
    }

    @Override
    public String permission() {
        return "minecraft.command.save-off";
    }

    @Override
    public List<String> aliases() {
        return List.of();
    }

    @Override
    public String usage() {
        return "/save-off";
    }

    @Override
    public String description() {
        return "关闭自动保存开关（记录进程内状态；宿主无周期自动存档调度）";
    }

    @Override
    public boolean execute(final CommandSender sender, final String label, final String[] args) {
        if (args != null && args.length > 0) {
            return CommandSupport.usage(sender, this);
        }
        final boolean previous = AutoSaveState.setEnabled(false);
        if (!previous) {
            CommandSupport.send(sender, "Automatic saving is already turned off.");
        } else {
            CommandSupport.send(sender, "Automatic saving is now turned off.");
        }
        CommandSupport.send(sender, "Note: this runtime has no periodic autosave scheduler;"
                + " the flag is recorded in memory only and /save-all still writes dirty chunks"
                + " when invoked manually.");
        return true;
    }

    @Override
    public List<String> tabComplete(final CommandSender sender, final String[] args) {
        return List.of();
    }
}
