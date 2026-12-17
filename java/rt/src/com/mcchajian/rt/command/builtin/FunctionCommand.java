package com.mcchajian.rt.command.builtin;

import java.util.List;

import org.bukkit.command.CommandSender;

import com.mcchajian.rt.command.CommandFunctions;

/**
 * {@code /function <name>} —— 执行数据包/模组 jar 中的 {@code .mcfunction} 函数。
 *
 * <p>真实执行：{@link CommandFunctions} 逐行经命令分发器执行（见该类注释的数据源与语义）。
 * 顶层调用回复 {@code Executed function <id> (<commands> commands, <nested> nested function
 * calls)}；函数返回时回复 {@code Function <id> returned <value|fail> (...)}。嵌套调用（函数内
 * 再执行 {@code function}）不产生额外聊天回复。宏参数未实现，带额外参数会明确报错。
 *
 * <p>权限：{@code minecraft.command.function}（默认 OP）。
 */
public final class FunctionCommand implements BuiltinCommand {

    @Override
    public String name() {
        return "function";
    }

    @Override
    public String permission() {
        return "minecraft.command.function";
    }

    @Override
    public List<String> aliases() {
        return List.of();
    }

    @Override
    public String usage() {
        return "/function <name>";
    }

    @Override
    public String description() {
        return "执行数据包/模组中的 mcfunction 函数";
    }

    @Override
    public boolean execute(final CommandSender sender, final String label, final String[] args) {
        if (args == null || args.length == 0) {
            return CommandSupport.usage(sender, this);
        }
        if (args.length > 1) {
            return CommandSupport.error(sender, "Function arguments are not supported:"
                    + " mcfunction macro arguments are not implemented; use /function <name>"
                    + " without arguments.");
        }
        final boolean nested = CommandFunctions.inFunction();
        try {
            final CommandFunctions.Result result = CommandFunctions.callFromCommand(sender, args[0]);
            if (nested) {
                // 嵌套 function 调用：不发送聊天回复（与 vanilla 一致），返回值由调用方处理。
                return true;
            }
            if (result.returned()) {
                final String value = result.failed() ? "fail" : String.valueOf(result.value());
                CommandSupport.send(sender, "Function " + result.id() + " returned " + value
                        + " (" + result.commands() + " commands, " + result.nested()
                        + " nested function calls)");
            } else {
                CommandSupport.send(sender, "Executed function " + result.id() + " ("
                        + result.commands() + " commands, " + result.nested()
                        + " nested function calls)");
            }
            return true;
        } catch (IllegalArgumentException ex) {
            return CommandSupport.error(sender, ex.getMessage() == null
                    ? "Unknown function: " + args[0] : ex.getMessage());
        } catch (IllegalStateException ex) {
            return CommandSupport.error(sender, ex.getMessage() == null
                    ? "Function execution failed: " + args[0] : ex.getMessage());
        }
    }

    @Override
    public List<String> tabComplete(final CommandSender sender, final String[] args) {
        if (args == null || args.length != 1) {
            return List.of();
        }
        return CommandFunctions.listDatapackFunctions(args[0]);
    }
}
