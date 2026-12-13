package org.bukkit.metadata;

public class LazyMetadataValue extends org.bukkit.metadata.MetadataValueAdapter {
    private java.util.concurrent.Callable<java.lang.Object> lazyValue = null;
    private org.bukkit.metadata.LazyMetadataValue.CacheStrategy cacheStrategy = null;
    private java.lang.ref.SoftReference<java.lang.Object> internalValue = null;
    private static final java.lang.Object ACTUALLY_NULL = null;
    public LazyMetadataValue() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
    public java.lang.Object value() { throw new UnsupportedOperationException("stub"); }
    private synchronized void eval() throws org.bukkit.metadata.MetadataEvaluationException { throw new UnsupportedOperationException("stub"); }
    public synchronized void invalidate() { throw new UnsupportedOperationException("stub"); }
    public static enum CacheStrategy {
        CACHE_AFTER_FIRST_EVAL, NEVER_CACHE, CACHE_ETERNALLY;
    }
}
