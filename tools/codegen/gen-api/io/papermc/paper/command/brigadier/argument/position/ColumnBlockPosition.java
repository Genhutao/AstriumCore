package io.papermc.paper.command.brigadier.argument.position;

public interface ColumnBlockPosition {
    int blockX();
    int blockZ();
    default io.papermc.paper.math.BlockPosition toPosition(int p0) { throw new UnsupportedOperationException("stub"); }
}
