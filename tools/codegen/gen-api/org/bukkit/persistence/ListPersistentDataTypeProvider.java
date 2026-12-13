package org.bukkit.persistence;

public final class ListPersistentDataTypeProvider {
    private static final org.bukkit.persistence.ListPersistentDataType<java.lang.Byte, java.lang.Byte> BYTE = null;
    private static final org.bukkit.persistence.ListPersistentDataType<java.lang.Short, java.lang.Short> SHORT = null;
    private static final org.bukkit.persistence.ListPersistentDataType<java.lang.Integer, java.lang.Integer> INTEGER = null;
    private static final org.bukkit.persistence.ListPersistentDataType<java.lang.Long, java.lang.Long> LONG = null;
    private static final org.bukkit.persistence.ListPersistentDataType<java.lang.Float, java.lang.Float> FLOAT = null;
    private static final org.bukkit.persistence.ListPersistentDataType<java.lang.Double, java.lang.Double> DOUBLE = null;
    private static final org.bukkit.persistence.ListPersistentDataType<java.lang.Byte, java.lang.Boolean> BOOLEAN = null;
    private static final org.bukkit.persistence.ListPersistentDataType<java.lang.String, java.lang.String> STRING = null;
    private static final org.bukkit.persistence.ListPersistentDataType<byte[], byte[]> BYTE_ARRAY = null;
    private static final org.bukkit.persistence.ListPersistentDataType<int[], int[]> INTEGER_ARRAY = null;
    private static final org.bukkit.persistence.ListPersistentDataType<long[], long[]> LONG_ARRAY = null;
    private static final org.bukkit.persistence.ListPersistentDataType<org.bukkit.persistence.PersistentDataContainer, org.bukkit.persistence.PersistentDataContainer> DATA_CONTAINER = null;
    public ListPersistentDataTypeProvider() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.persistence.ListPersistentDataType<java.lang.Byte, java.lang.Byte> bytes() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.persistence.ListPersistentDataType<java.lang.Short, java.lang.Short> shorts() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.persistence.ListPersistentDataType<java.lang.Integer, java.lang.Integer> integers() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.persistence.ListPersistentDataType<java.lang.Long, java.lang.Long> longs() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.persistence.ListPersistentDataType<java.lang.Float, java.lang.Float> floats() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.persistence.ListPersistentDataType<java.lang.Double, java.lang.Double> doubles() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.persistence.ListPersistentDataType<java.lang.Byte, java.lang.Boolean> booleans() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.persistence.ListPersistentDataType<java.lang.String, java.lang.String> strings() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.persistence.ListPersistentDataType<byte[], byte[]> byteArrays() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.persistence.ListPersistentDataType<int[], int[]> integerArrays() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.persistence.ListPersistentDataType<long[], long[]> longArrays() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.persistence.ListPersistentDataType<org.bukkit.persistence.PersistentDataContainer, org.bukkit.persistence.PersistentDataContainer> dataContainers() { throw new UnsupportedOperationException("stub"); }
    public <P extends java.lang.Object, C extends java.lang.Object> org.bukkit.persistence.ListPersistentDataType<P, C> listTypeFrom(org.bukkit.persistence.PersistentDataType<P, C> p0) { throw new UnsupportedOperationException("stub"); }
    public static final class ListPersistentDataTypeImpl<P extends java.lang.Object, C extends java.lang.Object> implements org.bukkit.persistence.ListPersistentDataType<P, C> {
        private final org.bukkit.persistence.PersistentDataType<P, C> innerType = null;
        public ListPersistentDataTypeImpl() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
        public java.lang.Class<java.util.List<P>> getPrimitiveType() { throw new UnsupportedOperationException("stub"); }
        public java.lang.Class<java.util.List<C>> getComplexType() { throw new UnsupportedOperationException("stub"); }
        public java.util.List<P> toPrimitive(java.util.List<C> p0, org.bukkit.persistence.PersistentDataAdapterContext p1) { throw new UnsupportedOperationException("stub"); }
        public java.util.List<C> fromPrimitive(java.util.List<P> p0, org.bukkit.persistence.PersistentDataAdapterContext p1) { throw new UnsupportedOperationException("stub"); }
        public org.bukkit.persistence.PersistentDataType<P, C> elementType() { throw new UnsupportedOperationException("stub"); }
    }
}
