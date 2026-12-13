package io.papermc.paper.util;

public final class TransformingRandomAccessList<F extends java.lang.Object, T extends java.lang.Object> extends java.util.AbstractList<T> implements java.util.RandomAccess {
    final java.util.List<F> fromList = null;
    final java.util.function.Function<? super F, ? extends T> toFunction = null;
    final java.util.function.Function<? super T, ? extends F> fromFunction = null;
    public TransformingRandomAccessList() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
    public void clear() { throw new UnsupportedOperationException("stub"); }
    public T get(int p0) { throw new UnsupportedOperationException("stub"); }
    public java.util.Iterator<T> iterator() { throw new UnsupportedOperationException("stub"); }
    public java.util.ListIterator<T> listIterator(int p0) { throw new UnsupportedOperationException("stub"); }
    public boolean isEmpty() { throw new UnsupportedOperationException("stub"); }
    public boolean removeIf(java.util.function.Predicate<? super T> p0) { throw new UnsupportedOperationException("stub"); }
    public T remove(int p0) { throw new UnsupportedOperationException("stub"); }
    public int size() { throw new UnsupportedOperationException("stub"); }
    public T set(int p0, T p1) { throw new UnsupportedOperationException("stub"); }
    public void add(int p0, T p1) { throw new UnsupportedOperationException("stub"); }
    public static abstract class TransformedListIterator<F extends java.lang.Object, T extends java.lang.Object> implements java.util.ListIterator<T>, java.util.Iterator<T> {
        final java.util.Iterator<F> backingIterator = null;
        public TransformedListIterator() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
        private java.util.ListIterator<F> backingIterator() { throw new UnsupportedOperationException("stub"); }
        static <A extends java.lang.Object> java.util.ListIterator<A> cast(java.util.Iterator<A> p0) { throw new UnsupportedOperationException("stub"); }
        public final boolean hasPrevious() { throw new UnsupportedOperationException("stub"); }
        public final T previous() { throw new UnsupportedOperationException("stub"); }
        public final int nextIndex() { throw new UnsupportedOperationException("stub"); }
        public final int previousIndex() { throw new UnsupportedOperationException("stub"); }
        public void set(T p0) { throw new UnsupportedOperationException("stub"); }
        public void add(T p0) { throw new UnsupportedOperationException("stub"); }
        T transform(F p0) { throw new UnsupportedOperationException("stub"); }
        F transformBack(T p0) { throw new UnsupportedOperationException("stub"); }
        public final boolean hasNext() { throw new UnsupportedOperationException("stub"); }
        public final T next() { throw new UnsupportedOperationException("stub"); }
        public final void remove() { throw new UnsupportedOperationException("stub"); }
    }
}
