package org.bukkit.util;

public interface OldEnum<T extends org.bukkit.util.OldEnum<T>> extends java.lang.Comparable<T> {
    int compareTo(T p0);
    java.lang.String name();
    int ordinal();
}
