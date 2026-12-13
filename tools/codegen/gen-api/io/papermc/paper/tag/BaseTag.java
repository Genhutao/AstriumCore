package io.papermc.paper.tag;

public abstract class BaseTag<T extends org.bukkit.Keyed, C extends io.papermc.paper.tag.BaseTag<T, C>> implements org.bukkit.Tag<T> {
    protected final org.bukkit.NamespacedKey key = null;
    protected final java.util.Set<T> tagged = null;
    private final java.util.List<java.util.function.Predicate<T>> globalPredicates = null;
    private boolean locked = false;
    public BaseTag() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
    private <E extends java.lang.Object> java.util.Set<E> createEnumSet(java.lang.Class<E> p0) { throw new UnsupportedOperationException("stub"); }
    public C lock() { throw new UnsupportedOperationException("stub"); }
    public boolean isLocked() { throw new UnsupportedOperationException("stub"); }
    private void checkLock() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.NamespacedKey getKey() { throw new UnsupportedOperationException("stub"); }
    public java.util.Set<T> getValues() { throw new UnsupportedOperationException("stub"); }
    public boolean isTagged(T p0) { throw new UnsupportedOperationException("stub"); }
    public C add(org.bukkit.Tag<T>[] p0) { throw new UnsupportedOperationException("stub"); }
    public C add(T[] p0) { throw new UnsupportedOperationException("stub"); }
    public C add(java.util.Collection<T> p0) { throw new UnsupportedOperationException("stub"); }
    public C add(java.util.function.Predicate<T> p0) { throw new UnsupportedOperationException("stub"); }
    public C contains(java.lang.String p0) { throw new UnsupportedOperationException("stub"); }
    public C endsWith(java.lang.String p0) { throw new UnsupportedOperationException("stub"); }
    public C startsWith(java.lang.String p0) { throw new UnsupportedOperationException("stub"); }
    public C not(org.bukkit.Tag<T>[] p0) { throw new UnsupportedOperationException("stub"); }
    public C not(T[] p0) { throw new UnsupportedOperationException("stub"); }
    public C not(java.util.Collection<T> p0) { throw new UnsupportedOperationException("stub"); }
    public C not(java.util.function.Predicate<T> p0) { throw new UnsupportedOperationException("stub"); }
    public C notContains(java.lang.String p0) { throw new UnsupportedOperationException("stub"); }
    public C notEndsWith(java.lang.String p0) { throw new UnsupportedOperationException("stub"); }
    public C notStartsWith(java.lang.String p0) { throw new UnsupportedOperationException("stub"); }
    public C ensureSize(java.lang.String p0, int p1) { throw new UnsupportedOperationException("stub"); }
    protected java.util.Set<T> getAllPossibleValues() { throw new UnsupportedOperationException("stub"); }
    protected java.lang.String getName(T p0) { throw new UnsupportedOperationException("stub"); }
}
