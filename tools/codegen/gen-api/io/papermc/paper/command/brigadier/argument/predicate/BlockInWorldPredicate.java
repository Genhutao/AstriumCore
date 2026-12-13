package io.papermc.paper.command.brigadier.argument.predicate;

public interface BlockInWorldPredicate {
    default io.papermc.paper.command.brigadier.argument.predicate.BlockInWorldPredicate.Result testBlock(org.bukkit.block.Block p0) { throw new UnsupportedOperationException("stub"); }
    io.papermc.paper.command.brigadier.argument.predicate.BlockInWorldPredicate.Result testBlock(org.bukkit.block.Block p0, boolean p1);
    enum Result {
        TRUE, FALSE, UNLOADED_CHUNK;
    }
}
