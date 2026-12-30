package org.bukkit.persistence;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/** Built-in list adapters and composition for plugin supplied data types. */
public final class ListPersistentDataTypeProvider {
    private final ListPersistentDataType<Byte, Byte> bytes = listTypeFrom(PersistentDataType.BYTE);
    public ListPersistentDataType<Byte, Byte> bytes() { return bytes; }
    private final ListPersistentDataType<Short, Short> shorts = listTypeFrom(PersistentDataType.SHORT);
    public ListPersistentDataType<Short, Short> shorts() { return shorts; }
    private final ListPersistentDataType<Integer, Integer> integers = listTypeFrom(PersistentDataType.INTEGER);
    public ListPersistentDataType<Integer, Integer> integers() { return integers; }
    private final ListPersistentDataType<Long, Long> longs = listTypeFrom(PersistentDataType.LONG);
    public ListPersistentDataType<Long, Long> longs() { return longs; }
    private final ListPersistentDataType<Float, Float> floats = listTypeFrom(PersistentDataType.FLOAT);
    public ListPersistentDataType<Float, Float> floats() { return floats; }
    private final ListPersistentDataType<Double, Double> doubles = listTypeFrom(PersistentDataType.DOUBLE);
    public ListPersistentDataType<Double, Double> doubles() { return doubles; }
    private final ListPersistentDataType<Byte, Boolean> booleans = listTypeFrom(PersistentDataType.BOOLEAN);
    public ListPersistentDataType<Byte, Boolean> booleans() { return booleans; }
    private final ListPersistentDataType<String, String> strings = listTypeFrom(PersistentDataType.STRING);
    public ListPersistentDataType<String, String> strings() { return strings; }
    private final ListPersistentDataType<byte[], byte[]> byteArrays = listTypeFrom(PersistentDataType.BYTE_ARRAY);
    public ListPersistentDataType<byte[], byte[]> byteArrays() { return byteArrays; }
    private final ListPersistentDataType<int[], int[]> integerArrays = listTypeFrom(PersistentDataType.INTEGER_ARRAY);
    public ListPersistentDataType<int[], int[]> integerArrays() { return integerArrays; }
    private final ListPersistentDataType<long[], long[]> longArrays = listTypeFrom(PersistentDataType.LONG_ARRAY);
    public ListPersistentDataType<long[], long[]> longArrays() { return longArrays; }
    private final ListPersistentDataType<PersistentDataContainer, PersistentDataContainer> dataContainers = listTypeFrom(PersistentDataType.TAG_CONTAINER);
    public ListPersistentDataType<PersistentDataContainer, PersistentDataContainer> dataContainers() { return dataContainers; }

    public <P, C> ListPersistentDataType<P, C> listTypeFrom(final PersistentDataType<P, C> type) {
        return new ListPersistentDataTypeImpl<>(Objects.requireNonNull(type, "element type"));
    }

    private record ListPersistentDataTypeImpl<P, C>(PersistentDataType<P, C> elementType)
            implements ListPersistentDataType<P, C> {
        @Override
        @SuppressWarnings("unchecked")
        public Class<List<P>> getPrimitiveType() { return (Class<List<P>>) (Class<?>) List.class; }

        @Override
        @SuppressWarnings("unchecked")
        public Class<List<C>> getComplexType() { return (Class<List<C>>) (Class<?>) List.class; }

        @Override
        public List<P> toPrimitive(final List<C> values, final PersistentDataAdapterContext context) {
            final List<P> converted = new ArrayList<>(values.size());
            for (final C value : values) {
                converted.add(elementType.toPrimitive(Objects.requireNonNull(value, "element"), context));
            }
            return converted;
        }

        @Override
        public List<C> fromPrimitive(final List<P> values, final PersistentDataAdapterContext context) {
            final List<C> converted = new ArrayList<>(values.size());
            for (final P value : values) converted.add(elementType.fromPrimitive(value, context));
            return converted;
        }
    }
}
