package com.mcchajian.rt.command.builtin;

import java.util.List;

import org.bukkit.World;
import org.bukkit.command.CommandSender;

/** 按执行维度校验位置、派发放置事件并提交单格变更。 */
public final class SetBlockCommand extends BlockEditCommand {

    private static final List<String> MODES = List.of("replace", "destroy", "keep");

    @Override
    public String name() {
        return "setblock";
    }

    @Override
    public String permission() {
        return "minecraft.command.setblock";
    }

    @Override
    public List<String> aliases() {
        return List.of();
    }

    @Override
    public String usage() {
        return "/setblock <x> <y> <z> <block>[state] [replace|destroy|keep]";
    }

    @Override
    public String description() {
        return "在指定坐标写入真实方块（支持方块状态属性）";
    }

    @Override
    boolean run(CommandSender sender, String[] args, int dimension) {
        if (args.length < 4 || args.length > 5) return CommandSupport.usage(sender, this);
        final int[] pos = CommandBlocks.positions(sender, args, 1);
        final String mode = args.length == 5 ? CommandSupport.lower(args[4]) : "replace";
        if (!MODES.contains(mode)) {
            return CommandSupport.error(sender, "Unknown setblock mode: " + args[4]
                    + " (expected replace|destroy|keep)");
        }
        final World world = CommandBlocks.world(sender);
        final BlockStates.Resolved block = BlockStates.resolve(args[3]);
        final CommandBlocks.Region target = new CommandBlocks.Box(
                dimension, pos[0], pos[1], pos[2], 1, 1, 1).read();
        if ("keep".equals(mode) && !BlockStates.isAir(target.state(0))) {
            return CommandSupport.error(sender, "Could not set the block");
        }
        final boolean destroy = "destroy".equals(mode);
        final CommandBlocks.Plan plan = new CommandBlocks.Plan(dimension, 1);
        plan.add(target, 0, block.state, null);
        plan.commit(sender, world, destroy);
        CommandSupport.send(sender, "Changed the block at " + pos[0] + ", " + pos[1] + ", " + pos[2]
                + (destroy ? plan.drops(world) : ""));
        com.mcchajian.rt.command.CommandResults.report(1);
        return true;
    }

    @Override
    public List<String> tabComplete(final CommandSender sender, final String[] args) {
        if (args.length == 4) {
            return BlockStates.blockNames();
        }
        if (args.length == 5) {
            return MODES;
        }
        return List.of();
    }
}
