package co.aikar.util;

public class LoadingMap<K extends java.lang.Object, V extends java.lang.Object> extends java.util.AbstractMap<K, V> {
    private final java.util.Map<K, V> backingMap = null;
    private final java.util.function.Function<K, V> loader = null;
    public LoadingMap() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
    public static <K extends java.lang.Object, V extends java.lang.Object> java.util.Map<K, V> of(java.util.Map<K, V> p0, java.util.function.Function<K, V> p1) { throw new UnsupportedOperationException("stub"); }
    public static <K extends java.lang.Object, V extends java.lang.Object> java.util.Map<K, V> newAutoMap(java.util.Map<K, V> p0, java.lang.Class<? extends K> p1, java.lang.Class<? extends V> p2) { throw new UnsupportedOperationException("stub"); }
    public static <K extends java.lang.Object, V extends java.lang.Object> java.util.Map<K, V> newAutoMap(java.util.Map<K, V> p0, java.lang.Class<? extends V> p1) { throw new UnsupportedOperationException("stub"); }
    public static <K extends java.lang.Object, V extends java.lang.Object> java.util.Map<K, V> newHashAutoMap(java.lang.Class<? extends K> p0, java.lang.Class<? extends V> p1) { throw new UnsupportedOperationException("stub"); }
    public static <K extends java.lang.Object, V extends java.lang.Object> java.util.Map<K, V> newHashAutoMap(java.lang.Class<? extends V> p0) { throw new UnsupportedOperationException("stub"); }
    public static <K extends java.lang.Object, V extends java.lang.Object> java.util.Map<K, V> newHashAutoMap(java.lang.Class<? extends K> p0, java.lang.Class<? extends V> p1, int p2, float p3) { throw new UnsupportedOperationException("stub"); }
    public static <K extends java.lang.Object, V extends java.lang.Object> java.util.Map<K, V> newHashAutoMap(java.lang.Class<? extends V> p0, int p1, float p2) { throw new UnsupportedOperationException("stub"); }
    public static <K extends java.lang.Object, V extends java.lang.Object> java.util.Map<K, V> newHashMap(java.util.function.Function<K, V> p0) { throw new UnsupportedOperationException("stub"); }
    public static <K extends java.lang.Object, V extends java.lang.Object> java.util.Map<K, V> newHashMap(java.util.function.Function<K, V> p0, int p1) { throw new UnsupportedOperationException("stub"); }
    public static <K extends java.lang.Object, V extends java.lang.Object> java.util.Map<K, V> newHashMap(java.util.function.Function<K, V> p0, int p1, float p2) { throw new UnsupportedOperationException("stub"); }
    public static <K extends java.lang.Object, V extends java.lang.Object> java.util.Map<K, V> newIdentityHashMap(java.util.function.Function<K, V> p0) { throw new UnsupportedOperationException("stub"); }
    public static <K extends java.lang.Object, V extends java.lang.Object> java.util.Map<K, V> newIdentityHashMap(java.util.function.Function<K, V> p0, int p1) { throw new UnsupportedOperationException("stub"); }
    public int size() { throw new UnsupportedOperationException("stub"); }
    public boolean isEmpty() { throw new UnsupportedOperationException("stub"); }
    public boolean containsKey(java.lang.Object p0) { throw new UnsupportedOperationException("stub"); }
    public boolean containsValue(java.lang.Object p0) { throw new UnsupportedOperationException("stub"); }
    public V get(java.lang.Object p0) { throw new UnsupportedOperationException("stub"); }
    public V put(K p0, V p1) { throw new UnsupportedOperationException("stub"); }
    public V remove(java.lang.Object p0) { throw new UnsupportedOperationException("stub"); }
    public void putAll(java.util.Map<? extends K, ? extends V> p0) { throw new UnsupportedOperationException("stub"); }
    public void clear() { throw new UnsupportedOperationException("stub"); }
    public java.util.Set<K> keySet() { throw new UnsupportedOperationException("stub"); }
    public java.util.Collection<V> values() { throw new UnsupportedOperationException("stub"); }
    public boolean equals(java.lang.Object p0) { throw new UnsupportedOperationException("stub"); }
    public int hashCode() { throw new UnsupportedOperationException("stub"); }
    public java.util.Set<java.util.Map.Entry<K, V>> entrySet() { throw new UnsupportedOperationException("stub"); }
    public co.aikar.util.LoadingMap<K, V> clone() { throw new UnsupportedOperationException("stub"); }
    public static class AutoInstantiatingLoader<K extends java.lang.Object, V extends java.lang.Object> implements java.util.function.Function<K, V> {
        final java.lang.reflect.Constructor<? extends V> constructor = null;
        private final java.lang.Class<? extends V> valueClass = null;
        public AutoInstantiatingLoader() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
        public V apply(K p0) { throw new UnsupportedOperationException("stub"); }
        public int hashCode() { throw new UnsupportedOperationException("stub"); }
        public boolean equals(java.lang.Object p0) { throw new UnsupportedOperationException("stub"); }
    }
    public static abstract class Feeder<T extends java.lang.Object> implements java.util.function.Function<T, T> {
        public Feeder() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
        public T apply(java.lang.Object p0) { throw new UnsupportedOperationException("stub"); }
        public T apply() { throw new UnsupportedOperationException("stub"); }
    }
}
