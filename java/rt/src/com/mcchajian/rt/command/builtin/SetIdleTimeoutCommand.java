package com.mcchajian.rt.command.builtin;

import java.util.List;
import java.util.Locale;

import org.bukkit.command.CommandSender;

import com.mcchajian.rt.NativeBridge;

/**
 * {@code /setidletimeout <minutes>} —— 设置玩家空闲踢出阈值（分钟；0 = 关闭）。
 *
 * <p><b>真实实现</b>：阈值写入 native 连接层（{@code NativeBridge.setIdleTimeoutMinutes} →
 * {@code mc::net::set_idle_timeout_minutes}）。连接线程每 ≤200ms 检查一次：若玩家在阈值时间内没有
 * 任何"玩家动作"入站包（移动/交互/命令/聊天/容器操作等；keepalive/pong/ping/chunk-batch-received/
 * client-information/client-tick-end/command-suggestion/custom-payload/accept-teleportation 等后台包
 * 不算动作），先发 {@code Disconnect(0x20)}（reason 文本 = 原版 en_us
 * {@code "You have been idle for too long!"}）再关闭连接；退服清理（玩家数据写回等）照常执行。
 *
 * <p>文案对齐原版 en_us：{@code 0} → {@code The player idle timeout is now disabled}；
 * {@code N} → {@code The player idle timeout is now N minute(s)}。参数范围 0..100000（越界/非整数明确报错）。
 * 独立 JVM 无 native 绑定时报 "Idle timeout control is unavailable ... not bound"，不伪造状态。
 *
 * <p>权限：{@code minecraft.command.setidletimeout}（默认 OP；vanilla 权限等级 3）。
 */
public final class SetIdleTimeoutCommand implements BuiltinCommand {

    private static final int MAX_MINUTES = 100000;

    @Override
    public String name() {
        return "setidletimeout";
    }

    @Override
    public String permission() {
        return "minecraft.command.setidletimeout";
    }

    @Override
    public List<String> aliases() {
        return List.of();
    }

    @Override
    public String usage() {
        return "/setidletimeout <minutes>";
    }

    @Override
    public String description() {
        return "设置玩家空闲踢出阈值（分钟；0 = 关闭）";
    }

    @Override
    public boolean execute(final CommandSender sender, final String label, final String[] args) {
        if (args == null || args.length != 1) {
            return CommandSupport.usage(sender, this);
        }
        final Integer parsed = CommandSupport.parseInt(args[0]);
        if (parsed == null || parsed.intValue() < 0 || parsed.intValue() > MAX_MINUTES) {
            return CommandSupport.error(sender, "Invalid minutes: " + args[0]
                    + " (expected 0.." + MAX_MINUTES + "; 0 disables the idle timeout)");
        }
        final int minutes = parsed.intValue();
        try {
            NativeBridge.setIdleTimeoutMinutes(minutes);
        } catch (LinkageError | RuntimeException ex) {
            return CommandSupport.error(sender, "Idle timeout control is unavailable:"
                    + " NativeBridge.setIdleTimeoutMinutes is not bound (" + ex
                    + "); not faking idle timeout.");
        }
        final String key = args[0].toLowerCase(Locale.ROOT);
        if (minutes == 0) {
            CommandSupport.send(sender, "The player idle timeout is now disabled");
        } else {
            CommandSupport.send(sender, "The player idle timeout is now " + minutes + " minute(s)");
        }
        return true;
    }

    @Override
    public List<String> tabComplete(final CommandSender sender, final String[] args) {
        if (args == null || args.length != 1) {
            return List.of();
        }
        return List.of("0", "1", "5", "15", "30");
    }
}
