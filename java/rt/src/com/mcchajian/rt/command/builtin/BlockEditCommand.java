package com.mcchajian.rt.command.builtin;

import org.bukkit.command.CommandSender;

/** Shared dimension and error handling for commands that publish a bounded block edit. */
abstract class BlockEditCommand implements BuiltinCommand {

    @Override
    public final boolean execute(final CommandSender sender, final String label, final String[] args) {
        return executeInDimension(sender, args, ExecuteCommand.commandDimension(sender));
    }

    final boolean executeInDimension(final CommandSender sender, final String[] args, final int dimension) {
        if (dimension < 0 || dimension > 2) {
            return CommandSupport.error(sender, "Could not resolve the execution dimension");
        }
        try {
            return run(sender, args, dimension);
        } catch (IllegalArgumentException failure) {
            return CommandSupport.error(sender, failure.getMessage());
        } catch (RuntimeException | LinkageError unavailable) {
            return CommandSupport.error(sender, "Block command unavailable: " + unavailable.getMessage());
        }
    }

    abstract boolean run(CommandSender sender, String[] args, int dimension);
}
