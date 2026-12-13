package io.papermc.paper.persistence;

public interface PersistentDataContainerView {
    <P extends java.lang.Object, C extends java.lang.Object> boolean has(org.bukkit.NamespacedKey p0, org.bukkit.persistence.PersistentDataType<P, C> p1);
    boolean has(org.bukkit.NamespacedKey p0);
    <P extends java.lang.Object, C extends java.lang.Object> C get(org.bukkit.NamespacedKey p0, org.bukkit.persistence.PersistentDataType<P, C> p1);
    <P extends java.lang.Object, C extends java.lang.Object> C getOrDefault(org.bukkit.NamespacedKey p0, org.bukkit.persistence.PersistentDataType<P, C> p1, C p2);
    java.util.Set<org.bukkit.NamespacedKey> getKeys();
    boolean isEmpty();
    void copyTo(org.bukkit.persistence.PersistentDataContainer p0, boolean p1);
    org.bukkit.persistence.PersistentDataAdapterContext getAdapterContext();
    byte[] serializeToBytes() throws java.io.IOException;
    int getSize();
}
