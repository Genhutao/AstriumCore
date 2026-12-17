package com.mcchajian.rt.command.builtin;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;

import org.bukkit.command.CommandSender;

import com.mcchajian.rt.command.CommandFunctions;
import com.mcchajian.rt.command.CommandRegistry;

/**
 * {@code /return <value>|fail|run <command>} —— 在函数内提前返回并设置返回值。
 *
 * <p>语义（真实）：只在函数调用栈内可用（否则明确报错）；{@code return <int>} 终止当前最内层
 * 函数并返回该值；{@code return fail} 以失败终止；{@code return run <command>} 先执行命令
 * （{@code function <name>} 透传子函数返回值，其它命令按成功=1/失败=0），再以该结果返回并终止
 * 当前函数。{@code /return} 自身不发送聊天消息；由 {@code /function} 的顶层回复报告结果。
 *
 * <p>权限：{@code minecraft.command.return}（默认 OP）。
 */
public final class ReturnCommand implements BuiltinCommand {

    @Override
    public String name() {
        return "return";
    }

    @Override
    public String permission() {
        return "minecraft.command.return";
    }

    @Override
    public List<String> aliases() {
        return List.of();
    }

    @Override
    public String usage() {
        return "/return <value>|fail|run <command>";
    }

    @Override
    public String description() {
        return "在函数内提前返回（值 / fail / run 命令）";
    }

    @Override
    public boolean execute(final CommandSender sender, final String label, final String[] args) {
        if (args == null || args.length == 0) {
            return CommandSupport.usage(sender, this);
        }
        if (!CommandFunctions.inFunction()) {
            return CommandSupport.error(sender,
                    "You can only use /return inside a function.");
        }
        final String action = args[0].toLowerCase(Locale.ROOT);
        if ("fail".equals(action)) {
            if (args.length != 1) {
                return CommandSupport.usage(sender, this);
            }
            CommandFunctions.returnFromFunction(true, null);
            return true;
        }
        if ("run".equals(action)) {
            if (args.length < 2) {
                return CommandSupport.error(sender, "Usage: /return run <command>");
            }
            String command = String.join(" ", Arrays.copyOfRange(args, 1, args.length)).trim();
            if (command.startsWith("/")) {
                command = command.substring(1);
            }
            if (command.regionMatches(true, 0, "function ", 0, 9)) {
                final String childId = command.substring(9).trim();
                try {
                    final CommandFunctions.Result child =
                            CommandFunctions.callFromCommand(sender, childId);
                    final Integer value = child.failed() ? null
                            : (child.value() != null ? child.value() : Integer.valueOf(1));
                    CommandFunctions.returnFromFunction(child.failed(), value);
                    return true;
                } catch (IllegalArgumentException | IllegalStateException ex) {
                    return CommandSupport.error(sender, "Failed to run /return run "
                            + command + ": " + (ex.getMessage() == null ? ex : ex.getMessage()));
                }
            }
            final boolean ok;
            try {
                ok = CommandRegistry.dispatch(sender, command);
            } catch (RuntimeException ex) {
                return CommandSupport.error(sender, "Failed to run /return run " + command
                        + ": " + ex);
            }
            CommandFunctions.returnFromFunction(false, Integer.valueOf(ok ? 1 : 0));
            return true;
        }
        final Integer value = CommandSupport.parseInt(args[0]);
        if (value == null) {
            return CommandSupport.error(sender, "Invalid return value: " + args[0]
                    + " (expected an integer, 'fail', or 'run <command>').");
        }
        if (args.length > 1) {
            return CommandSupport.usage(sender, this);
        }
        CommandFunctions.returnFromFunction(false, value);
        return true;
    }

    @Override
    public List<String> tabComplete(final CommandSender sender, final String[] args) {
        if (args == null || args.length != 1) {
            return List.of();
        }
        return List.of("fail", "run");
    }
}
