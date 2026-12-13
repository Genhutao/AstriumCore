package io.papermc.paper.command.brigadier.argument.position;

public interface ColumnFinePosition {
    double x();
    double z();
    default io.papermc.paper.math.FinePosition toPosition(double p0) { throw new UnsupportedOperationException("stub"); }
}
