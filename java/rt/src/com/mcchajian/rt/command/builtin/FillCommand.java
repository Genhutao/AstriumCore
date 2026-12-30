package com.mcchajian.rt.command.builtin;

import java.util.List;
import java.util.Locale;

import org.bukkit.World;
import org.bukkit.command.CommandSender;

/** 先快照整片区域，按模式和标签过滤，再在一次提交中写入全部选中位置。 */
public final class FillCommand extends BlockEditCommand {

    private static final List<String> MODES = List.of("replace", "destroy", "keep", "hollow", "outline");

    private enum Mode {
        REPLACE, DESTROY, KEEP, HOLLOW, OUTLINE
    }

    @Override
    public String name() {
        return "fill";
    }

    @Override
    public String permission() {
        return "minecraft.command.fill";
    }

    @Override
    public List<String> aliases() {
        return List.of();
    }

    @Override
    public String usage() {
        return "/fill <x1> <y1> <z1> <x2> <y2> <z2> <block>[state] "
                + "[replace|destroy|keep|hollow|outline]";
    }

    @Override
    public String description() {
        return "真实填充区域方块（支持属性、模式与 replace 过滤）";
    }

    @Override
    boolean run(CommandSender sender, String[] args, int dimension) {
        if (args.length < 7 || args.length > 9) return CommandSupport.usage(sender, this);
        final int[] positions = CommandBlocks.positions(sender, args, 2);
        final String token = args.length < 8 ? "replace" : CommandSupport.lower(args[7]);
        if (!MODES.contains(token)) {
            return CommandSupport.error(sender, "Unknown fill mode: " + args[7]
                    + " (expected replace|destroy|keep|hollow|outline)");
        }
        final Mode mode = Mode.valueOf(token.toUpperCase(Locale.ROOT));
        if (mode != Mode.REPLACE && args.length == 9) {
            return CommandSupport.error(sender, "Filter is only supported with replace mode: "
                    + "unexpected argument '" + args[8] + "'");
        }
        final World world = CommandBlocks.world(sender);
        final CommandBlocks.Box box = CommandBlocks.region(world, dimension, positions);
        final BlockStates.Resolved block = BlockStates.resolve(args[6]);
        final BlockStates.Resolved filter = args.length == 9 ? BlockStates.resolveFilter(args[8]) : null;
        final CommandBlocks.Region target = box.read();
        final CommandBlocks.Plan plan = new CommandBlocks.Plan(dimension, box.volume());
        final int air = mode == Mode.HOLLOW ? BlockStates.airState() : 0;
        int last = -1;
        boolean accept = true;
        for (int i = 0; i < box.volume(); ++i) {
            final int state = target.state(i);
            if (state != last && (filter != null || mode == Mode.KEEP)) {
                last = state;
                accept = filter == null ? BlockStates.isAir(state) : BlockStates.matches(filter, state);
            }
            if (!accept || (mode == Mode.OUTLINE && box.interior(i))) continue;
            plan.add(target, i, mode == Mode.HOLLOW && box.interior(i) ? air : block.state, null);
        }
        if (plan.size() == 0) return CommandSupport.error(sender, "No blocks were filled");
        plan.commit(sender, world, mode == Mode.DESTROY);
        CommandSupport.send(sender, "Successfully filled " + plan.size() + " block(s)"
                + (mode == Mode.DESTROY ? plan.drops(world) : ""));
        com.mcchajian.rt.command.CommandResults.report(plan.size());
        return true;
    }

    @Override
    public List<String> tabComplete(final CommandSender sender, final String[] args) {
        if (args.length == 7) {
            return BlockStates.blockNames();
        }
        if (args.length == 8) {
            return MODES;
        }
        if (args.length == 9) {
            final String modeToken = (args[7] == null) ? "" : args[7].toLowerCase(Locale.ENGLISH);
            if ("replace".equals(modeToken)) {
                return BlockStates.blockNames();
            }
        }
        return List.of();
    }
}
