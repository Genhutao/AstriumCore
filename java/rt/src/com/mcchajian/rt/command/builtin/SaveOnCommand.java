package com.mcchajian.rt.command.builtin;

import java.util.List;

import org.bukkit.command.CommandSender;

/**
 * {@code /save-on} —— 打开自动保存开关（记录真实进程内状态 {@link AutoSaveState}）。
 *
 * <p><b>诚实边界</b>：宿主没有周期自动保存调度器，因此没有"后台自动落盘"可切换；
 * 本命令只把开关状态置为 on 并如实说明不会调度保存、不会写 server.properties。
 * 手动落盘用 {@code /save-all}（真实 {@code NativeBridge.worldSave()}）。
 *
 * <p>权限：{@code minecraft.command.save-on}（默认 OP）。
 */
public final class SaveOnCommand implements BuiltinCommand {

    @Override
    public String name() {
        return "save-on";
    }

    @Override
    public String permission() {
        return "minecraft.command.save-on";
    }

    @Override
    public List<String> aliases() {
        return List.of();
    }

    @Override
    public String usage() {
        return "/save-on";
    }

    @Override
    public String description() {
        return "打开自动保存开关（记录进程内状态；宿主无周期自动存档调度）";
    }

    @Override
    public boolean execute(final CommandSender sender, final String label, final String[] args) {
        if (args != null && args.length > 0) {
            return CommandSupport.usage(sender, this);
        }
        final boolean previous = AutoSaveState.setEnabled(true);
        if (previous) {
            CommandSupport.send(sender, "Automatic saving is already turned on.");
        } else {
            CommandSupport.send(sender, "Automatic saving is now turned on.");
        }
        CommandSupport.send(sender, "Note: this runtime has no periodic autosave scheduler;"
                + " the flag is recorded in memory only and does not schedule or persist saves."
                + " Use /save-all to write dirty chunks.");
        return true;
    }

    @Override
    public List<String> tabComplete(final CommandSender sender, final String[] args) {
        return List.of();
    }
}
