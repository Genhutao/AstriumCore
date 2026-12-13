package io.papermc.paper.command.brigadier.argument.range;

public interface RangeProvider<T extends java.lang.Comparable<?>> {
    com.google.common.collect.Range<T> range();
}
