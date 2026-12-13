package org.bukkit.persistence;

public interface ListPersistentDataType<P extends java.lang.Object, C extends java.lang.Object> extends org.bukkit.persistence.PersistentDataType<java.util.List<P>, java.util.List<C>> {
    org.bukkit.persistence.PersistentDataType<P, C> elementType();
}
