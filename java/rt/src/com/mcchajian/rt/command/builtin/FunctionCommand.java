package com.mcchajian.rt.command.builtin;

import java.util.Arrays;
import java.util.List;

import org.bukkit.command.CommandSender;

import com.mcchajian.rt.command.CommandFunctions;
import com.mcchajian.rt.command.CommandResults;
import com.mcchajian.rt.command.Snbt;
import com.mcchajian.rt.inventory.Nbt;

/**
 * {@code /function <name>} —— 执行数据包/模组 jar 中的 {@code .mcfunction} 函数。
 *
 * <p>真实执行：{@link CommandFunctions} 逐行经命令分发器执行（见该类注释的数据源与语义）。
 * 顶层调用回复 {@code Executed function <id> (<commands> commands, <nested> nested function
 * calls)}；函数返回时回复 {@code Function <id> returned <value|fail> (...)}。嵌套调用（函数内
 * 再执行 {@code function}）不产生额外聊天回复。可以直接传复合 SNBT，或用 with 指向单个复合标签。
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
        return "/function <name> [<arguments>|with <storage|entity|block> <target> [path]]";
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
        final boolean nested = CommandFunctions.inFunction();
        try {
            final Nbt.CompoundTag arguments;
            if (args.length == 1) {
                arguments = null;
            } else if ("with".equalsIgnoreCase(args[1])) {
                arguments = DataCommand.functionArguments(sender, Arrays.copyOfRange(args, 1, args.length));
            } else if (args[1].startsWith("{")) {
                arguments = Snbt.parseCompound(String.join(" ", Arrays.copyOfRange(args, 1, args.length)));
            } else {
                return CommandSupport.error(sender, "Expected function arguments as a compound tag or 'with'");
            }
            final CommandFunctions.Result result = CommandFunctions.callFromCommand(sender, args[0], arguments);
            if (result.failed()) {
                CommandResults.fail();
            } else if (result.returned() && result.value() != null) {
                CommandResults.report(result.value());
            }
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
        if (args == null || args.length == 0) return List.of();
        if (args.length == 1) return CommandFunctions.listDatapackFunctions(args[0]);
        if (args.length == 2) return List.of("with", "{");
        if (!"with".equalsIgnoreCase(args[1])) return List.of();
        if (args.length == 3) return List.of("block", "entity", "storage");
        if (args.length == 4 && "entity".equalsIgnoreCase(args[2])) return List.of("@s", "@p", "@r");
        if (args.length <= 6 && "block".equalsIgnoreCase(args[2])) return List.of("~");
        return List.of();
    }
}
