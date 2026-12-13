package org.bukkit.metadata;

public abstract class MetadataStoreBase<T extends java.lang.Object> {
    private java.util.Map<java.lang.String, java.util.Map<org.bukkit.plugin.Plugin, org.bukkit.metadata.MetadataValue>> metadataMap = null;
    public MetadataStoreBase() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
    public synchronized void setMetadata(T p0, java.lang.String p1, org.bukkit.metadata.MetadataValue p2) { throw new UnsupportedOperationException("stub"); }
    public java.util.List<org.bukkit.metadata.MetadataValue> getMetadata(T p0, java.lang.String p1) { throw new UnsupportedOperationException("stub"); }
    public boolean hasMetadata(T p0, java.lang.String p1) { throw new UnsupportedOperationException("stub"); }
    public void removeMetadata(T p0, java.lang.String p1, org.bukkit.plugin.Plugin p2) { throw new UnsupportedOperationException("stub"); }
    public void invalidateAll(org.bukkit.plugin.Plugin p0) { throw new UnsupportedOperationException("stub"); }
    public void removeAll(org.bukkit.plugin.Plugin p0) { throw new UnsupportedOperationException("stub"); }
    protected java.lang.String disambiguate(T p0, java.lang.String p1) { throw new UnsupportedOperationException("stub"); }
}
