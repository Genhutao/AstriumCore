package org.bukkit.util;

public interface CachedServerIcon {
    java.lang.String getData();
    default boolean isEmpty() { throw new UnsupportedOperationException("stub"); }
}
