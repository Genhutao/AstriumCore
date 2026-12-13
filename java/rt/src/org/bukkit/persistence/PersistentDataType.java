package org.bukkit.persistence;

/**
 * 持久化数据类型（真实实现：1.20.5+ 存储在 {@code minecraft:custom_data} DataComponent，
 * 即物品自定义 NBT 根 compound；键为 {@code namespace:key}）。
 *
 * <p><b>为什么手写</b>：生成器壳把 13 个类型常量全部生成为 {@code null}，插件拿
 * {@code PersistentDataType.STRING} 会立刻 NPE。这里给出真实常量（身份/布尔转换），
 * 由 {@code com.mcchajian.rt.inventory.McPersistentDataContainer} 负责 NBT 编解码。
 *
 * <p><b>诚实未实现</u></b>：{@link #LIST}（{@code ListPersistentDataTypeProvider}
 * 需要列表类型的 NBT 元素判定；本运行时的 PDC 支持 12 个标量/数组/容器类型）。
 */
public interface PersistentDataType<P, C> {

    /** {@code Byte} ↔ {@code Byte}。 */
    PersistentDataType<Byte, Byte> BYTE = new PrimitivePersistentDataType<>(Byte.class, Byte.class);
    /** {@code Short} ↔ {@code Short}。 */
    PersistentDataType<Short, Short> SHORT = new PrimitivePersistentDataType<>(Short.class, Short.class);
    /** {@code Integer} ↔ {@code Integer}。 */
    PersistentDataType<Integer, Integer> INTEGER = new PrimitivePersistentDataType<>(Integer.class, Integer.class);
    /** {@code Long} ↔ {@code Long}。 */
    PersistentDataType<Long, Long> LONG = new PrimitivePersistentDataType<>(Long.class, Long.class);
    /** {@code Float} ↔ {@code Float}。 */
    PersistentDataType<Float, Float> FLOAT = new PrimitivePersistentDataType<>(Float.class, Float.class);
    /** {@code Double} ↔ {@code Double}。 */
    PersistentDataType<Double, Double> DOUBLE = new PrimitivePersistentDataType<>(Double.class, Double.class);
    /** {@code Byte}（0/1）↔ {@code Boolean}。 */
    PersistentDataType<Byte, Boolean> BOOLEAN = new BooleanPersistentDataType();
    /** {@code String} ↔ {@code String}。 */
    PersistentDataType<String, String> STRING = new PrimitivePersistentDataType<>(String.class, String.class);
    /** {@code byte[]} ↔ {@code byte[]}。 */
    PersistentDataType<byte[], byte[]> BYTE_ARRAY = new PrimitivePersistentDataType<>(byte[].class, byte[].class);
    /** {@code int[]} ↔ {@code int[]}。 */
    PersistentDataType<int[], int[]> INTEGER_ARRAY = new PrimitivePersistentDataType<>(int[].class, int[].class);
    /** {@code long[]} ↔ {@code long[]}。 */
    PersistentDataType<long[], long[]> LONG_ARRAY = new PrimitivePersistentDataType<>(long[].class, long[].class);
    /** 嵌套容器 ↔ 嵌套容器。 */
    PersistentDataType<PersistentDataContainer, PersistentDataContainer> TAG_CONTAINER =
            new PrimitivePersistentDataType<>(PersistentDataContainer.class, PersistentDataContainer.class);
    /** 容器数组 ↔ 容器数组。 */
    PersistentDataType<PersistentDataContainer[], PersistentDataContainer[]> TAG_CONTAINER_ARRAY =
            new PrimitivePersistentDataType<>(PersistentDataContainer[].class,
                    PersistentDataContainer[].class);
    /** 列表类型（未实现；见类注释）。 */
    ListPersistentDataTypeProvider LIST = null;

    /** 原语（NBT）类型。 */
    Class<P> getPrimitiveType();

    /** 复杂（Java）类型。 */
    Class<C> getComplexType();

    /** 复杂 → 原语。 */
    P toPrimitive(C complex, PersistentDataAdapterContext context);

    /** 原语 → 复杂。 */
    C fromPrimitive(P primitive, PersistentDataAdapterContext context);

    /** 身份转换（12 个标量/数组/容器类型共用；不做任何伪造数据）。 */
    final class PrimitivePersistentDataType<P, C> implements PersistentDataType<P, C> {
        private final Class<P> primitiveType;
        private final Class<C> complexType;

        public PrimitivePersistentDataType(final Class<P> primitiveType, final Class<C> complexType) {
            this.primitiveType = primitiveType;
            this.complexType = complexType;
        }

        @Override
        public Class<P> getPrimitiveType() {
            return primitiveType;
        }

        @Override
        public Class<C> getComplexType() {
            return complexType;
        }

        @Override
        @SuppressWarnings("unchecked")
        public P toPrimitive(final C complex, final PersistentDataAdapterContext context) {
            return (P) complex;
        }

        @Override
        @SuppressWarnings("unchecked")
        public C fromPrimitive(final P primitive, final PersistentDataAdapterContext context) {
            return (C) primitive;
        }
    }

    /** {@code Byte(0/1)} ↔ {@code Boolean}（真实 PDC 布尔表示）。 */
    final class BooleanPersistentDataType implements PersistentDataType<Byte, Boolean> {
        @Override
        public Class<Byte> getPrimitiveType() {
            return Byte.class;
        }

        @Override
        public Class<Boolean> getComplexType() {
            return Boolean.class;
        }

        @Override
        public Byte toPrimitive(final Boolean complex, final PersistentDataAdapterContext context) {
            return (byte) (Boolean.TRUE.equals(complex) ? 1 : 0);
        }

        @Override
        public Boolean fromPrimitive(final Byte primitive, final PersistentDataAdapterContext context) {
            return primitive != null && primitive.byteValue() != 0;
        }
    }
}
