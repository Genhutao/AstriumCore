package com.mcchajian.rt.command.builtin;

import java.util.List;
import org.bukkit.World;
import org.bukkit.command.CommandSender;

/** Commands for game rules backed by live world state. */
public final class GameRuleCommand implements BuiltinCommand {
    private static final String ADVANCE_TIME = "minecraft:advance_time";

    @Override public String name() { return "gamerule"; }
    @Override public String permission() { return "minecraft.command.gamerule"; }
    @Override public List<String> aliases() { return List.of(); }
    @Override public String usage() { return "/gamerule <rule> [value]"; }
    @Override public String description() { return "读取或修改世界游戏规则"; }

    @Override
    public boolean execute(CommandSender sender, String label, String[] args) {
        if (args.length < 1 || args.length > 2) {
            return CommandSupport.usage(sender, this);
        }
        if (!ADVANCE_TIME.equals(args[0]) && !"advance_time".equals(args[0])) {
            return CommandSupport.error(sender, "No live executor for game rule " + args[0]);
        }
        World world = CommandSupport.world(sender);
        if (world == null) {
            return CommandSupport.error(sender, "No world is available.");
        }
        try {
            if (args.length == 1) {
                CommandSupport.send(sender, "Gamerule advance_time is currently set to: "
                        + world.getGameRuleValue(ADVANCE_TIME));
                return true;
            }
            if (!"true".equals(args[1]) && !"false".equals(args[1])) {
                return CommandSupport.error(sender, "Expected true or false");
            }
            if (!world.setGameRuleValue(ADVANCE_TIME, args[1])) {
                return CommandSupport.error(sender, "Gamerule advance_time could not be changed");
            }
            CommandSupport.send(sender, "Gamerule advance_time is now set to: " + args[1]);
            return true;
        } catch (UnsupportedOperationException ex) {
            return CommandSupport.error(sender, ex.getMessage());
        }
    }

    @Override
    public List<String> tabComplete(CommandSender sender, String[] args) {
        if (args.length == 1) {
            return List.of(ADVANCE_TIME);
        }
        if (args.length == 2 && (ADVANCE_TIME.equals(args[0]) || "advance_time".equals(args[0]))) {
            return List.of("true", "false");
        }
        return List.of();
    }
}
