package io.papermc.paper.text;

public interface Filtered<T extends java.lang.Object> {
    static <T extends java.lang.Object> io.papermc.paper.text.Filtered<T> of(T p0, T p1) { throw new UnsupportedOperationException("stub"); }
    T raw();
    T filtered();
}
