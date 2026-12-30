package com.mcchajian.rt.command.builtin;

import com.mcchajian.rt.bukkit.GameRuleBindings;
import com.mcchajian.rt.command.CommandResults;
import java.util.List;
import java.util.TreeSet;
import org.bukkit.GameRule;
import org.bukkit.World;
import org.bukkit.command.CommandSender;

/**
 * Queries use the same current values as plugins. Writes are restricted to rules
 * backed by real simulation, gameplay or command logic. The world enforces bounds.
 */
public final class GameRuleCommand implements BuiltinCommand {

    private static final List<String> LEGACY = List.of(
            "doDaylightCycle", "doWeatherCycle", "doFireTick", "allowFireTicksAwayFromPlayer",
            "doMobLoot", "doMobSpawning", "randomTickSpeed", "doTileDrops", "naturalRegeneration",
            "keepInventory", "doImmediateRespawn", "commandModificationBlockLimit");

    @Override public String name() { return "gamerule"; }
    @Override public String permission() { return "minecraft.command.gamerule"; }
    @Override public List<String> aliases() { return List.of(); }
    @Override public String usage() { return "/gamerule <rule> [value]"; }
    @Override public String description() { return "读取或修改世界游戏规则（仅写入有真实行为的规则）"; }

    @Override
    public boolean execute(final CommandSender sender, final String label, final String[] args) {
        if (args.length < 1 || args.length > 2) {
            return CommandSupport.usage(sender, this);
        }
        final World world = CommandSupport.world(sender);
        if (world == null) {
            return CommandSupport.error(sender, "No world is available.");
        }
        final String name = args[0];
        final GameRule<?> rule = GameRuleBindings.find(name);
        try {
            if (!world.isGameRule(name)) {
                return CommandSupport.error(sender, "Unknown game rule: " + name);
            }
            if (args.length == 1) {
                String value = world.getGameRuleValue(name);
                if (value == null) return CommandSupport.error(sender, "Unknown game rule: " + name);
                return result(sender, name, value, false);
            }
            if (!GameRuleBindings.writable(rule)) {
                return CommandSupport.error(sender, "No live executor for game rule " + name);
            }
            String value = args[1];
            if (rule.getType() == Boolean.class && !"true".equals(value) && !"false".equals(value)) {
                return CommandSupport.error(sender, "Expected true or false");
            }
            if (!world.setGameRuleValue(name, value)) {
                if (rule.getType() == Integer.class) {
                    return CommandSupport.error(sender, "Invalid value for gamerule " + name + ": "
                            + value + " (expected an integer " + GameRuleBindings.integerRange(rule) + ")");
                }
                return CommandSupport.error(sender, "Gamerule " + name + " could not be changed");
            }
            return result(sender, name, world.getGameRuleValue(name), true);
        } catch (UnsupportedOperationException ex) {
            return CommandSupport.error(sender, "No live executor for game rule " + name
                    + " (" + ex.getMessage() + ")");
        }
    }

    private static boolean result(CommandSender sender, String name, String value, boolean changed) {
        CommandSupport.send(sender, "Gamerule " + name
                + (changed ? " is now set to: " : " is currently set to: ") + value);
        if ("true".equals(value) || "false".equals(value)) {
            CommandResults.report(Boolean.parseBoolean(value) ? 1 : 0);
        } else {
            try {
                CommandResults.report(Integer.parseInt(value));
            } catch (NumberFormatException nonNumericExtension) {
                // Custom string entries retain the standard success result.
            }
        }
        return true;
    }

    @Override
    public List<String> tabComplete(CommandSender sender, String[] args) {
        if (args.length == 1) {
            var names = new TreeSet<>(LEGACY);
            boolean qualified = args[0].startsWith("minecraft:");
            for (GameRule<?> rule : GameRule.values()) {
                if (GameRuleBindings.writable(rule)) {
                    names.add(qualified ? rule.getName() : rule.getKey().getKey());
                }
            }
            World world = CommandSupport.world(sender);
            if (world != null) {
                for (String name : world.getGameRules()) {
                    GameRule<?> rule = GameRuleBindings.find(name);
                    names.add(rule == null ? name : qualified ? rule.getName() : rule.getKey().getKey());
                }
            }
            return List.copyOf(names);
        }
        if (args.length == 2) {
            GameRule<?> rule = GameRuleBindings.find(args[0]);
            if (GameRuleBindings.writable(rule) && rule.getType() == Boolean.class) {
                return List.of("true", "false");
            }
        }
        return List.of();
    }
}
