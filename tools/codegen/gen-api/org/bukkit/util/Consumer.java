package org.bukkit.util;

public interface Consumer<T extends java.lang.Object> extends java.util.function.Consumer<T> {
    void accept(T p0);
}
