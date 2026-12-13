package org.bukkit;

record FeatureFlagImpl(org.bukkit.NamespacedKey key) implements org.bukkit.FeatureFlag {
    static final java.util.Set<org.bukkit.FeatureFlag> ALL_FLAGS = null;
    public org.bukkit.NamespacedKey getKey() { throw new UnsupportedOperationException("stub"); }
    public final java.lang.String toString() { throw new UnsupportedOperationException("stub"); }
    public final int hashCode() { throw new UnsupportedOperationException("stub"); }
    public final boolean equals(java.lang.Object p0) { throw new UnsupportedOperationException("stub"); }
    public static record Deprecated(org.bukkit.NamespacedKey key) implements org.bukkit.FeatureFlag {
        public org.bukkit.NamespacedKey getKey() { throw new UnsupportedOperationException("stub"); }
        public final java.lang.String toString() { throw new UnsupportedOperationException("stub"); }
        public final int hashCode() { throw new UnsupportedOperationException("stub"); }
        public final boolean equals(java.lang.Object p0) { throw new UnsupportedOperationException("stub"); }
    }
}
