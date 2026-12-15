package com.mcchajian.rt.command.builtin;

import java.util.List;

import org.bukkit.command.CommandSender;

import com.mcchajian.rt.NativeBridge;

/**
 * {@code /stop} —— 请求宿主优雅停服。
 *
 * <p><b>真实路径</b>：{@link NativeBridge#requestShutdown()} 置位宿主主循环的停机标志；
 * 宿主随后走既有停服清理链（广播断线、玩家存档落盘、{@code worldSave} 写回脏区块、
 * 关闭监听并退出）。本命令不自行伪造"已停服"。
 *
 * <p>纯 JVM（非宿主、{@code requestShutdown} 未绑定）明确报错，不假装停服。
 *
 * <p>权限：{@code minecraft.command.stop}（默认 OP；vanilla 权限等级 4）。
 */
public final class StopCommand implements BuiltinCommand {

    @Override
    public String name() {
        return "stop";
    }

    @Override
    public String permission() {
        return "minecraft.command.stop";
    }

    @Override
    public List<String> aliases() {
        return List.of();
    }

    @Override
    public String usage() {
        return "/stop";
    }

    @Override
    public String description() {
        return "请求宿主优雅停服（真实停机标志 + 既有停服清理/存档链）";
    }

    @Override
    public boolean execute(final CommandSender sender, final String label, final String[] args) {
        if (args.length != 0) {
            return CommandSupport.usage(sender, this);
        }
        try {
            NativeBridge.requestShutdown();
        } catch (UnsatisfiedLinkError unbound) {
            return CommandSupport.error(sender, "Unable to stop the server: native requestShutdown "
                    + "is not bound (not running inside the AstriumCore host)");
        } catch (RuntimeException failed) {
            return CommandSupport.error(sender, "Unable to stop the server: " + failed.getMessage());
        }
        CommandSupport.send(sender, "Stopping the server");
        return true;
    }
}
