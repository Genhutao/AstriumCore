package org.bukkit.persistence;

public interface PersistentDataContainer extends io.papermc.paper.persistence.PersistentDataContainerView {
    <P extends java.lang.Object, C extends java.lang.Object> void set(org.bukkit.NamespacedKey p0, org.bukkit.persistence.PersistentDataType<P, C> p1, C p2);
    void remove(org.bukkit.NamespacedKey p0);
    void readFromBytes(byte[] p0, boolean p1) throws java.io.IOException;
    default void readFromBytes(byte[] p0) throws java.io.IOException { throw new UnsupportedOperationException("stub"); }
}
