package com.mcchajian.rt.inventory;

import java.io.IOException;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Set;

import org.bukkit.NamespacedKey;
import org.bukkit.persistence.PersistentDataAdapterContext;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;

/**
 * 真实 {@link PersistentDataContainer} 实现：直接以 {@code minecraft:custom_data}
 * DataComponent 的 NBT 根 compound 为存储（键 = {@code namespace:key}）。
 *
 * <p><b>为什么这样存</b>：1.20.5+ 原版把 Bukkit PDC 存进 {@code custom_data} 组件，
 * 根 compound 的每个键就是 {@code namespace:key}。因此本实现写入的值会被
 * {@code ItemComponentCodec} 原样编码成 {@code custom_data} 组件的线缆字节，
 * 客户端看到的就是 Real NBT（不是本运行时私有格式）。
 *
 * <p><b>支持的类型</b>：{@code BYTE/SHORT/INTEGER/LONG/FLOAT/DOUBLE/BOOLEAN/
 * STRING/BYTE_ARRAY/INTEGER_ARRAY/LONG_ARRAY/TAG_CONTAINER/TAG_CONTAINER_ARRAY}。
 * {@code LIST}（{@link PersistentDataType#LIST}）为 {@code null}：列表类型需要
 * ListPersistentDataType（生成器壳为 stub），见类注释"诚实未实现"。
 *
 * <p><b>未实现</b>：{@link #readFromBytes}（需要 NBT 二进制解析器；写出方向
 * {@link #serializeToBytes} 已真实实现）。
 */
public final class McPersistentDataContainer implements PersistentDataContainer {

    /** NBT 根 compound（{@code custom_data} 组件本体；活引用）。 */
    private final Nbt.CompoundTag root;
    /** 适配上下文（嵌套容器创建用）。 */
    private final AdapterContext adapter = new AdapterContext();

    public McPersistentDataContainer(final Nbt.CompoundTag root) {
        this.root = root;
    }

    /** 当前 NBT 根（{@code ItemComponentCodec} 编码 custom_data 用）。 */
    public Nbt.CompoundTag root() {
        return root;
    }

    @Override
    public void set(final NamespacedKey key, final PersistentDataType type, final Object value) {
        if (key == null || type == null) {
            throw new IllegalArgumentException("key/type == null");
        }
        if (value == null) {
            throw new IllegalArgumentException("value == null（PDC 不允许 null；删除请用 remove）");
        }
        final Nbt.Tag tag = toTag(type, value);
        if (tag == null) {
            throw new IllegalArgumentException("不支持的 PersistentDataType: " + type);
        }
        root.put(key.toString(), tag);
    }

    @Override
    public void remove(final NamespacedKey key) {
        if (key != null) {
            root.entries().remove(key.toString());
        }
    }

    @Override
    public void readFromBytes(final byte[] bytes, final boolean clear) throws IOException {
        throw new UnsupportedOperationException(
                "not implemented: PersistentDataContainer.readFromBytes（缺 NBT 二进制解析器；"
                        + "写出方向 serializeToBytes 已真实实现，custom_data 可正常同步给客户端）");
    }

    @Override
    public boolean has(final NamespacedKey key, final PersistentDataType type) {
        if (key == null || type == null) {
            return false;
        }
        final Nbt.Tag tag = root.get(key.toString());
        return tag != null && tag.id() == primitiveTagId(type);
    }

    @Override
    public boolean has(final NamespacedKey key) {
        return key != null && root.get(key.toString()) != null;
    }

    @Override
    public Object get(final NamespacedKey key, final PersistentDataType type) {
        if (key == null || type == null) {
            return null;
        }
        final Nbt.Tag tag = root.get(key.toString());
        if (tag == null || tag.id() != primitiveTagId(type)) {
            return null;
        }
        return fromTag(type, tag);
    }

    @Override
    public Object getOrDefault(final NamespacedKey key, final PersistentDataType type,
            final Object defaultValue) {
        final Object value = get(key, type);
        return value == null ? defaultValue : value;
    }

    @Override
    public Set<NamespacedKey> getKeys() {
        final Set<NamespacedKey> keys = new LinkedHashSet<>(Math.max(4, root.entries().size() * 2));
        for (final String name : root.entries().keySet()) {
            keys.add(NamespacedKey.fromString(name));
        }
        return Collections.unmodifiableSet(keys);
    }

    @Override
    public boolean isEmpty() {
        return root.isEmpty();
    }

    @Override
    public void copyTo(final PersistentDataContainer other, final boolean replace) {
        if (other == null) {
            throw new IllegalArgumentException("destination == null");
        }
        if (other instanceof McPersistentDataContainer) {
            final McPersistentDataContainer target = (McPersistentDataContainer) other;
            if (replace) {
                target.root.entries().clear();
            }
            target.root.entries().putAll(root.entries());
            return;
        }
        // 其它实现：逐键复制（类型按 NBT id 反推，未知类型明确抛 UOE 而不是静默丢）。
        for (final java.util.Map.Entry<String, Nbt.Tag> entry : root.entries().entrySet()) {
            final PersistentDataType<?, ?> type = typeOfTag(entry.getValue());
            if (type == null) {
                throw new UnsupportedOperationException(
                        "not implemented: PersistentDataContainer.copyTo（未知 NBT 类型 id="
                                + entry.getValue().id() + "，无法映射成 PersistentDataType）");
            }
            final Object value = fromTag(type, entry.getValue());
            other.set(NamespacedKey.fromString(entry.getKey()), (PersistentDataType) type, value);
        }
    }

    @Override
    public PersistentDataAdapterContext getAdapterContext() {
        return adapter;
    }

    @Override
    public byte[] serializeToBytes() throws IOException {
        return Nbt.toBytes(root);
    }

    @Override
    public int getSize() {
        return root.entries().size();
    }

    // ==================================================================
    //  NBT ↔ Java 值
    // ==================================================================

    /** 某 {@link PersistentDataType} 的原语 NBT tag id；未知类型返回 -1。 */
    private static byte primitiveTagId(final PersistentDataType<?, ?> type) {
        if (type == PersistentDataType.BYTE || type == PersistentDataType.BOOLEAN) {
            return Nbt.TAG_BYTE;
        }
        if (type == PersistentDataType.SHORT) {
            return Nbt.TAG_SHORT;
        }
        if (type == PersistentDataType.INTEGER) {
            return Nbt.TAG_INT;
        }
        if (type == PersistentDataType.LONG) {
            return Nbt.TAG_LONG;
        }
        if (type == PersistentDataType.FLOAT) {
            return Nbt.TAG_FLOAT;
        }
        if (type == PersistentDataType.DOUBLE) {
            return Nbt.TAG_DOUBLE;
        }
        if (type == PersistentDataType.STRING) {
            return Nbt.TAG_STRING;
        }
        if (type == PersistentDataType.BYTE_ARRAY) {
            return Nbt.TAG_BYTE_ARRAY;
        }
        if (type == PersistentDataType.INTEGER_ARRAY) {
            return Nbt.TAG_INT_ARRAY;
        }
        if (type == PersistentDataType.LONG_ARRAY) {
            return Nbt.TAG_LONG_ARRAY;
        }
        if (type == PersistentDataType.TAG_CONTAINER) {
            return Nbt.TAG_COMPOUND;
        }
        if (type == PersistentDataType.TAG_CONTAINER_ARRAY) {
            return Nbt.TAG_LIST;
        }
        return (byte) -1;
    }

    /** 反推 tag 对应的 {@link PersistentDataType}（copyTo 到外部实现时用）。 */
    private static PersistentDataType<?, ?> typeOfTag(final Nbt.Tag tag) {
        switch (tag.id()) {
            case Nbt.TAG_BYTE:
                return PersistentDataType.BYTE;  // 布尔类型共用 Byte，按 BYTE 复制是真实语义
            case Nbt.TAG_SHORT:
                return PersistentDataType.SHORT;
            case Nbt.TAG_INT:
                return PersistentDataType.INTEGER;
            case Nbt.TAG_LONG:
                return PersistentDataType.LONG;
            case Nbt.TAG_FLOAT:
                return PersistentDataType.FLOAT;
            case Nbt.TAG_DOUBLE:
                return PersistentDataType.DOUBLE;
            case Nbt.TAG_STRING:
                return PersistentDataType.STRING;
            case Nbt.TAG_BYTE_ARRAY:
                return PersistentDataType.BYTE_ARRAY;
            case Nbt.TAG_INT_ARRAY:
                return PersistentDataType.INTEGER_ARRAY;
            case Nbt.TAG_LONG_ARRAY:
                return PersistentDataType.LONG_ARRAY;
            case Nbt.TAG_COMPOUND:
                return PersistentDataType.TAG_CONTAINER;
            default:
                return null;
        }
    }

    /** Java 值 → NBT tag（复杂类型经 {@code PersistentDataType.toPrimitive} 换原语）。 */
    @SuppressWarnings("unchecked")
    private Nbt.Tag toTag(final PersistentDataType type, final Object value) {
        final Object primitive = type.toPrimitive(value, adapter);
        if (primitive == null) {
            throw new IllegalArgumentException("PersistentDataType.toPrimitive 返回 null: " + type);
        }
        if (type == PersistentDataType.BOOLEAN) {
            return new Nbt.ByteTag((Byte) primitive);
        }
        if (type == PersistentDataType.BYTE) {
            return new Nbt.ByteTag((Byte) primitive);
        }
        if (type == PersistentDataType.SHORT) {
            return new Nbt.ShortTag((Short) primitive);
        }
        if (type == PersistentDataType.INTEGER) {
            return new Nbt.IntTag((Integer) primitive);
        }
        if (type == PersistentDataType.LONG) {
            return new Nbt.LongTag((Long) primitive);
        }
        if (type == PersistentDataType.FLOAT) {
            return new Nbt.FloatTag((Float) primitive);
        }
        if (type == PersistentDataType.DOUBLE) {
            return new Nbt.DoubleTag((Double) primitive);
        }
        if (type == PersistentDataType.STRING) {
            return new Nbt.StringTag((String) primitive);
        }
        if (type == PersistentDataType.BYTE_ARRAY) {
            return new Nbt.ByteArrayTag((byte[]) primitive);
        }
        if (type == PersistentDataType.INTEGER_ARRAY) {
            return new Nbt.IntArrayTag((int[]) primitive);
        }
        if (type == PersistentDataType.LONG_ARRAY) {
            return new Nbt.LongArrayTag((long[]) primitive);
        }
        if (type == PersistentDataType.TAG_CONTAINER) {
            if (!(primitive instanceof McPersistentDataContainer)) {
                throw new IllegalArgumentException(
                        "TAG_CONTAINER 值必须来自 getAdapterContext().newPersistentDataContainer()");
            }
            return ((McPersistentDataContainer) primitive).root;
        }
        if (type == PersistentDataType.TAG_CONTAINER_ARRAY) {
            final PersistentDataContainer[] containers = (PersistentDataContainer[]) primitive;
            final java.util.List<Nbt.Tag> list = new java.util.ArrayList<>(containers.length);
            for (final PersistentDataContainer container : containers) {
                if (!(container instanceof McPersistentDataContainer)) {
                    throw new IllegalArgumentException(
                            "TAG_CONTAINER_ARRAY 元素必须来自 getAdapterContext().newPersistentDataContainer()");
                }
                list.add(((McPersistentDataContainer) container).root);
            }
            return new Nbt.ListTag(Nbt.TAG_COMPOUND, list);
        }
        throw new IllegalArgumentException("不支持的 PersistentDataType: " + type);
    }

    /** NBT tag → 原语值（再由 {@code PersistentDataType.fromPrimitive} 转复杂类型）。 */
    @SuppressWarnings("unchecked")
    private Object fromTag(final PersistentDataType type, final Nbt.Tag tag) {
        final Object primitive;
        switch (tag.id()) {
            case Nbt.TAG_BYTE:
                primitive = ((Nbt.ByteTag) tag).value();
                break;
            case Nbt.TAG_SHORT:
                primitive = ((Nbt.ShortTag) tag).value();
                break;
            case Nbt.TAG_INT:
                primitive = ((Nbt.IntTag) tag).value();
                break;
            case Nbt.TAG_LONG:
                primitive = ((Nbt.LongTag) tag).value();
                break;
            case Nbt.TAG_FLOAT:
                primitive = ((Nbt.FloatTag) tag).value();
                break;
            case Nbt.TAG_DOUBLE:
                primitive = ((Nbt.DoubleTag) tag).value();
                break;
            case Nbt.TAG_STRING:
                primitive = ((Nbt.StringTag) tag).value();
                break;
            case Nbt.TAG_BYTE_ARRAY:
                primitive = ((Nbt.ByteArrayTag) tag).value();
                break;
            case Nbt.TAG_INT_ARRAY:
                primitive = ((Nbt.IntArrayTag) tag).value();
                break;
            case Nbt.TAG_LONG_ARRAY:
                primitive = ((Nbt.LongArrayTag) tag).value();
                break;
            case Nbt.TAG_COMPOUND:
                primitive = new McPersistentDataContainer((Nbt.CompoundTag) tag);
                break;
            case Nbt.TAG_LIST:
                final java.util.List<Nbt.Tag> values = ((Nbt.ListTag) tag).values();
                final PersistentDataContainer[] containers = new PersistentDataContainer[values.size()];
                for (int i = 0; i < values.size(); ++i) {
                    containers[i] = new McPersistentDataContainer((Nbt.CompoundTag) values.get(i));
                }
                primitive = containers;
                break;
            default:
                throw new IllegalArgumentException("不支持的 NBT tag id: " + tag.id());
        }
        return type.fromPrimitive(primitive, adapter);
    }

    /** 适配上下文：嵌套容器创建。 */
    private static final class AdapterContext implements PersistentDataAdapterContext {
        @Override
        public PersistentDataContainer newPersistentDataContainer() {
            return new McPersistentDataContainer(new Nbt.CompoundTag());
        }
    }
}
