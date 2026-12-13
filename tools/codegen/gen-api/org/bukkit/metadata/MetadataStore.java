package org.bukkit.metadata;

public interface MetadataStore<T extends java.lang.Object> {
    void setMetadata(T p0, java.lang.String p1, org.bukkit.metadata.MetadataValue p2);
    java.util.List<org.bukkit.metadata.MetadataValue> getMetadata(T p0, java.lang.String p1);
    boolean hasMetadata(T p0, java.lang.String p1);
    void removeMetadata(T p0, java.lang.String p1, org.bukkit.plugin.Plugin p2);
    void invalidateAll(org.bukkit.plugin.Plugin p0);
}
