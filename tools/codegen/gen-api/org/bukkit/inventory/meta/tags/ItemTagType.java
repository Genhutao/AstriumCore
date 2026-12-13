package org.bukkit.inventory.meta.tags;

public interface ItemTagType<T extends java.lang.Object, Z extends java.lang.Object> {
    org.bukkit.inventory.meta.tags.ItemTagType<java.lang.Byte, java.lang.Byte> BYTE = null;
    org.bukkit.inventory.meta.tags.ItemTagType<java.lang.Short, java.lang.Short> SHORT = null;
    org.bukkit.inventory.meta.tags.ItemTagType<java.lang.Integer, java.lang.Integer> INTEGER = null;
    org.bukkit.inventory.meta.tags.ItemTagType<java.lang.Long, java.lang.Long> LONG = null;
    org.bukkit.inventory.meta.tags.ItemTagType<java.lang.Float, java.lang.Float> FLOAT = null;
    org.bukkit.inventory.meta.tags.ItemTagType<java.lang.Double, java.lang.Double> DOUBLE = null;
    org.bukkit.inventory.meta.tags.ItemTagType<java.lang.String, java.lang.String> STRING = null;
    org.bukkit.inventory.meta.tags.ItemTagType<byte[], byte[]> BYTE_ARRAY = null;
    org.bukkit.inventory.meta.tags.ItemTagType<int[], int[]> INTEGER_ARRAY = null;
    org.bukkit.inventory.meta.tags.ItemTagType<long[], long[]> LONG_ARRAY = null;
    org.bukkit.inventory.meta.tags.ItemTagType<org.bukkit.inventory.meta.tags.CustomItemTagContainer, org.bukkit.inventory.meta.tags.CustomItemTagContainer> TAG_CONTAINER = null;
    java.lang.Class<T> getPrimitiveType();
    java.lang.Class<Z> getComplexType();
    T toPrimitive(Z p0, org.bukkit.inventory.meta.tags.ItemTagAdapterContext p1);
    Z fromPrimitive(T p0, org.bukkit.inventory.meta.tags.ItemTagAdapterContext p1);
    public class PrimitiveTagType { }
}
