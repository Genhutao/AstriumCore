package com.mcchajian.rt.command.builtin;

import java.util.List;

import org.bukkit.Difficulty;
import org.bukkit.World;
import org.bukkit.command.CommandSender;

/** Queries or changes the live difficulty of the command sender's world. */
public final class DifficultyCommand implements BuiltinCommand {
    private static final List<String> VALUES = List.of("peaceful", "easy", "normal", "hard");

    @Override
    public String name() {
        return "difficulty";
    }

    @Override
    public String permission() {
        return "minecraft.command.difficulty";
    }

    @Override
    public List<String> aliases() {
        return List.of();
    }

    @Override
    public String usage() {
        return "/difficulty [peaceful|easy|normal|hard]";
    }

    @Override
    public String description() {
        return "读取或修改世界难度";
    }

    @Override
    public boolean execute(final CommandSender sender, final String label, final String[] args) {
        if (args.length > 1) {
            return CommandSupport.usage(sender, this);
        }
        final Difficulty requested;
        if (args.length == 0) {
            requested = null;
        } else {
            final String value = CommandSupport.lower(args[0]);
            switch (value) {
                case "peaceful": requested = Difficulty.PEACEFUL; break;
                case "easy": requested = Difficulty.EASY; break;
                case "normal": requested = Difficulty.NORMAL; break;
                case "hard": requested = Difficulty.HARD; break;
                default: return CommandSupport.error(sender, "Unknown difficulty: " + args[0]);
            }
        }
        final World world = CommandSupport.world(sender);
        if (world == null) {
            return CommandSupport.error(sender, "No world is available.");
        }
        try {
            final Difficulty current = world.getDifficulty();
            if (requested == null) {
                CommandSupport.send(sender, "The difficulty is " + displayName(current));
                return true;
            }
            final String value = CommandSupport.lower(requested.name());
            if (current == requested) {
                return CommandSupport.error(sender,
                        "The difficulty did not change; it is already set to " + value);
            }
            world.setDifficulty(requested);
            CommandSupport.send(sender, "The difficulty has been set to " + displayName(requested));
            return true;
        } catch (UnsupportedOperationException | IllegalStateException ex) {
            return CommandSupport.error(sender, "World difficulty is unavailable: " + ex.getMessage());
        }
    }

    private static String displayName(final Difficulty difficulty) {
        final String name = difficulty.name();
        return name.charAt(0) + CommandSupport.lower(name.substring(1));
    }

    @Override
    public List<String> tabComplete(final CommandSender sender, final String[] args) {
        return args.length == 1 ? VALUES : List.of();
    }
}
