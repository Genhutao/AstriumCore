package io.papermc.paper.datacomponent;

public interface DataComponentType extends org.bukkit.Keyed {
    boolean isPersistent();
    public interface NonValued extends io.papermc.paper.datacomponent.DataComponentType {
    }
    public interface Valued<T extends java.lang.Object> extends io.papermc.paper.datacomponent.DataComponentType {
    }
}
