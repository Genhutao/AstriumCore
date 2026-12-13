package co.aikar.util;

public class LoadingIntMap<V extends java.lang.Object> extends it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap<V> {
    private final com.google.common.base.Function<java.lang.Integer, V> loader = null;
    public LoadingIntMap() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
    public V get(int p0) { throw new UnsupportedOperationException("stub"); }
    public static abstract class Feeder<T extends java.lang.Object> implements com.google.common.base.Function<T, T> {
        public Feeder() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
        public T apply(java.lang.Object p0) { throw new UnsupportedOperationException("stub"); }
        public T apply() { throw new UnsupportedOperationException("stub"); }
    }
}
