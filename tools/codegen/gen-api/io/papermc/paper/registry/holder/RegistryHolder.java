package io.papermc.paper.registry.holder;

public interface RegistryHolder<API extends java.lang.Object, ENTRY extends java.lang.Object> {
    public interface Inlined<API extends java.lang.Object, ENTRY extends java.lang.Object> extends io.papermc.paper.registry.holder.RegistryHolder<API, ENTRY> {
        ENTRY entry();
    }
    public interface Reference<API extends java.lang.Object, ENTRY extends java.lang.Object> extends io.papermc.paper.registry.holder.RegistryHolder<API, ENTRY> {
        io.papermc.paper.registry.TypedKey<API> key();
    }
}
