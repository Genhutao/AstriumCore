package io.papermc.paper.tag;

public interface TagEntry<T extends java.lang.Object> extends net.kyori.adventure.key.Keyed {
    static <T extends java.lang.Object> io.papermc.paper.tag.TagEntry<T> valueEntry(io.papermc.paper.registry.TypedKey<T> p0) { throw new UnsupportedOperationException("stub"); }
    static <T extends java.lang.Object> io.papermc.paper.tag.TagEntry<T> valueEntry(io.papermc.paper.registry.TypedKey<T> p0, boolean p1) { throw new UnsupportedOperationException("stub"); }
    static <T extends java.lang.Object> io.papermc.paper.tag.TagEntry<T> tagEntry(io.papermc.paper.registry.tag.TagKey<T> p0) { throw new UnsupportedOperationException("stub"); }
    static <T extends java.lang.Object> io.papermc.paper.tag.TagEntry<T> tagEntry(io.papermc.paper.registry.tag.TagKey<T> p0, boolean p1) { throw new UnsupportedOperationException("stub"); }
    boolean isTag();
    boolean isRequired();
}
