package com.mcchajian.rt.command.builtin;

import java.util.List;

import org.bukkit.World;
import org.bukkit.command.CommandSender;

/** 在同一维度复制或移动方块及受管理容器。重叠区域需要 force 或 move。 */
public final class CloneCommand extends BlockEditCommand {

    private static final List<String> MODES = List.of("replace", "masked", "filtered");
    private static final List<String> BEHAVIORS = List.of("normal", "force", "move");

    @Override
    public String name() {
        return "clone";
    }

    @Override
    public String permission() {
        return "minecraft.command.clone";
    }

    @Override
    public List<String> aliases() {
        return List.of();
    }

    @Override
    public String usage() {
        return "/clone <x1> <y1> <z1> <x2> <y2> <z2> <dx> <dy> <dz> [replace|masked|filtered <filter>] [normal|force|move]";
    }

    @Override
    public String description() {
        return "真实复制区域方块到目标位置";
    }

    @Override
    boolean run(CommandSender sender, String[] args, int dimension) {
        if (args == null || args.length < 9 || args.length > 12) return CommandSupport.usage(sender, this);
        final int[] coords = CommandBlocks.positions(sender, args, 3);
        final String mode = args.length == 9 ? "replace" : CommandSupport.lower(args[9]);
        if (!MODES.contains(mode)) {
            return CommandSupport.error(sender, "Unknown clone mode: " + args[9]
                    + " (expected replace|masked|filtered)");
        }
        final boolean masked = "masked".equals(mode);
        final boolean filtered = "filtered".equals(mode);
        final int option = filtered ? 11 : 10;
        if ((filtered && args.length <= 10) || args.length > option + 1) {
            return CommandSupport.usage(sender, this);
        }
        final String behavior = args.length > option ? CommandSupport.lower(args[option]) : "normal";
        if (!BEHAVIORS.contains(behavior)) {
            return CommandSupport.error(sender, "Unknown clone behavior: " + args[option]
                    + " (expected normal|force|move)");
        }
        final boolean move = "move".equals(behavior);
        final World world = CommandBlocks.world(sender);
        final CommandBlocks.Box from = CommandBlocks.region(world, dimension, coords);
        final CommandBlocks.Box to = from.at(coords[6], coords[7], coords[8]);
        if ("normal".equals(behavior) && from.overlaps(to)) {
            return CommandSupport.error(sender, "The source and destination areas cannot overlap");
        }
        final BlockStates.Resolved filter = filtered ? BlockStates.resolveFilter(args[10]) : null;
        final CommandBlocks.Region source = from.read();
        final CommandBlocks.Region target = to.read();
        final int volume = from.volume();
        final CommandBlocks.Plan plan = new CommandBlocks.Plan(dimension, move ? 2 * volume : volume);
        final boolean[] selected = move ? new boolean[volume] : null;
        int last = -1;
        boolean accept = true;
        for (int i = 0; i < volume; ++i) {
            final int state = source.state(i);
            if (state != last && (filter != null || masked)) {
                last = state;
                accept = masked ? !BlockStates.isAir(state) : BlockStates.matches(filter, state);
            }
            if (!accept) continue;
            plan.add(target, i, state, source);
            if (move) selected[i] = true;
        }
        final int copied = plan.size();
        if (copied == 0) return CommandSupport.error(sender, "No blocks were cloned");
        if (move) {
            // Sources that are also active destinations already have a planned value.
            // Clear the remaining selected cells in the same native transaction.
            final int air = BlockStates.airState();
            for (int i = 0; i < volume; ++i) {
                if (!selected[i]) continue;
                final int dst = to.index(from.xAt(i), from.yAt(i), from.zAt(i));
                if (dst < 0 || !selected[dst]) plan.add(source, i, air, null);
            }
        }
        plan.commit(sender, world, false);
        CommandSupport.send(sender, "Successfully cloned " + copied + " block(s)"
                + (masked ? " (masked; " + (volume - copied) + " air block(s) skipped)" : ""));
        com.mcchajian.rt.command.CommandResults.report(copied);
        return true;
    }

    @Override
    public List<String> tabComplete(final CommandSender sender, final String[] args) {
        if (args == null || args.length < 10) return List.of();
        if (args.length == 10) return MODES;
        final boolean filtered = "filtered".equalsIgnoreCase(args[9]);
        if (args.length == 11 && filtered) return BlockStates.blockNames();
        if (args.length == (filtered ? 12 : 11)) return BEHAVIORS;
        return List.of();
    }
}
