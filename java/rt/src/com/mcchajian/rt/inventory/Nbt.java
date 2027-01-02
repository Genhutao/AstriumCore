package com.mcchajian.rt.inventory;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;

/**
 * 最小 NBT 二进制编解码（1.20.2+ 网络 NBT 形态），供 ItemStack DataComponent 使用。
 *
 * <p><b>线缆形态（真实 codec 黄金字节实测，见 {@code build/tmp/itemmeta/gold*.txt}）</b>：
 * <ul>
 *   <li>组件值整体是一个「未命名根 tag」：{@code u8 tagId + payload}（
 *       {@code NbtIo.writeAnyTag}；字符串 = {@code u16 长度 + Java modified UTF-8}，
 *       与 {@code DataOutputStream.writeUTF} 逐字节一致）。</li>
 *   <li>CompoundTag payload = 重复 {@code u8 tagId + u16 名字长度 + MUTF8 名字 + payload}，
 *       以 {@code 0x00} 结束。</li>
 *   <li>ListTag payload = {@code u8 元素 tagId + i32 个数} + 各元素 payload（元素同型，
 *       NBT 线缆无逐元素类型字节）。</li>
 *   <li>数字一律 <b>大端</b>：{@code i32}/{@code i64}/{@code f32}/{@code f64}（不是 VarInt！
 *       VarInt 只用于 DataComponentPatch 的计数与组件 id，不用于 NBT 数字）。</li>
 * </ul>
 *
 * <p><b>为什么 JSON→NBT</b>：{@code Component} 的线缆编码是
 * {@code ComponentSerialization.STREAM_CODEC} → {@code ByteBufCodecs.tagCodec}
 * （反汇编确认），即「JSON 组件树按 NbtOps 转成 tag」。因此本类的
 * {@link #fromJson(JsonElement)} 与 NbtOps 的转换规则对齐：
 * <ul>
 *   <li>JSON 布尔 → {@code ByteTag(1/0)}（NbtOps 的 {@code Codec.BOOL} 认 ByteTag）；</li>
 *   <li>JSON 整数 → {@code IntTag}，小数 → {@code DoubleTag}；</li>
 *   <li>JSON 同型数组 → 同型 {@code ListTag}；<b>混合数组</b> → 元素统一包成
 *       {@code ListTag<CompoundTag>}，标量元素写成 {@code {"": 值}}（
 *       NbtOps listBuilder 的真实行为，已用黄金字节验证：plain+styled 子节点）。</li>
 * </ul>
 */
public final class Nbt {

    private Nbt() {
    }

    public static final byte TAG_END = 0;
    public static final byte TAG_BYTE = 1;
    public static final byte TAG_SHORT = 2;
    public static final byte TAG_INT = 3;
    public static final byte TAG_LONG = 4;
    public static final byte TAG_FLOAT = 5;
    public static final byte TAG_DOUBLE = 6;
    public static final byte TAG_BYTE_ARRAY = 7;
    public static final byte TAG_STRING = 8;
    public static final byte TAG_LIST = 9;
    public static final byte TAG_COMPOUND = 10;
    public static final byte TAG_INT_ARRAY = 11;
    public static final byte TAG_LONG_ARRAY = 12;

    // ==================================================================
    //  Tag 模型
    // ==================================================================

    /** 一个 NBT tag（不可变；payload 写入不含自身 tagId/名字）。 */
    public interface Tag {
        /** tag 类型 id（1..12）。 */
        byte id();

        /** 写 payload（不含 tagId；根 tag 的 tagId 由 {@link #toBytes(Tag)} 写）。 */
        void writePayload(DataOutputStream out) throws IOException;

        /**
         * 按名字取子 tag（可选查找契约：查无此子节点 → {@code null}，调用方必须判空）。
         *
         * <p>只有 {@link CompoundTag} 真正有「命名子节点」，它的覆写实现是真实查表
         * （{@code entries.get(name)}）。{@code ListTag} 的元素按 NBT 规范<strong>按索引寻址、
         * 没有名字</strong>，标量 tag 也没有子节点 —— 对这两者，「有没有名为 {@code name} 的
         * 子 tag」的真实答案就是「没有」= {@code null}（与 {@link java.util.Map#get} 同语义）。
         * 这不是「拿假值冒充查到了」：调用方拿到 null 只能按「不存在」处理。
         */
        default Tag child(final String name) {
            return null;
        }
    }

    /** {@code TAG_Byte}。 */
    public static final class ByteTag implements Tag {
        private final byte value;

        public ByteTag(final byte value) {
            this.value = value;
        }

        public byte value() {
            return value;
        }

        @Override
        public byte id() {
            return TAG_BYTE;
        }

        @Override
        public void writePayload(final DataOutputStream out) throws IOException {
            out.writeByte(value);
        }
    }

    /** {@code TAG_Short}。 */
    public static final class ShortTag implements Tag {
        private final short value;

        public ShortTag(final short value) {
            this.value = value;
        }

        public short value() {
            return value;
        }

        @Override
        public byte id() {
            return TAG_SHORT;
        }

        @Override
        public void writePayload(final DataOutputStream out) throws IOException {
            out.writeShort(value);
        }
    }

    /** {@code TAG_Int}。 */
    public static final class IntTag implements Tag {
        private final int value;

        public IntTag(final int value) {
            this.value = value;
        }

        public int value() {
            return value;
        }

        @Override
        public byte id() {
            return TAG_INT;
        }

        @Override
        public void writePayload(final DataOutputStream out) throws IOException {
            out.writeInt(value);
        }
    }

    /** {@code TAG_Long}。 */
    public static final class LongTag implements Tag {
        private final long value;

        public LongTag(final long value) {
            this.value = value;
        }

        public long value() {
            return value;
        }

        @Override
        public byte id() {
            return TAG_LONG;
        }

        @Override
        public void writePayload(final DataOutputStream out) throws IOException {
            out.writeLong(value);
        }
    }

    /** {@code TAG_Float}。 */
    public static final class FloatTag implements Tag {
        private final float value;

        public FloatTag(final float value) {
            this.value = value;
        }

        public float value() {
            return value;
        }

        @Override
        public byte id() {
            return TAG_FLOAT;
        }

        @Override
        public void writePayload(final DataOutputStream out) throws IOException {
            out.writeFloat(value);
        }
    }

    /** {@code TAG_Double}。 */
    public static final class DoubleTag implements Tag {
        private final double value;

        public DoubleTag(final double value) {
            this.value = value;
        }

        public double value() {
            return value;
        }

        @Override
        public byte id() {
            return TAG_DOUBLE;
        }

        @Override
        public void writePayload(final DataOutputStream out) throws IOException {
            out.writeDouble(value);
        }
    }

    /** {@code TAG_String}。 */
    public static final class StringTag implements Tag {
        private final String value;

        public StringTag(final String value) {
            this.value = value;
        }

        public String value() {
            return value;
        }

        @Override
        public byte id() {
            return TAG_STRING;
        }

        @Override
        public void writePayload(final DataOutputStream out) throws IOException {
            out.writeUTF(value);
        }
    }

    /** {@code TAG_Byte_Array}。 */
    public static final class ByteArrayTag implements Tag {
        private final byte[] value;

        public ByteArrayTag(final byte[] value) {
            this.value = value;
        }

        public byte[] value() {
            return value;
        }

        @Override
        public byte id() {
            return TAG_BYTE_ARRAY;
        }

        @Override
        public void writePayload(final DataOutputStream out) throws IOException {
            out.writeInt(value.length);
            out.write(value);
        }
    }

    /** {@code TAG_Int_Array}。 */
    public static final class IntArrayTag implements Tag {
        private final int[] value;

        public IntArrayTag(final int[] value) {
            this.value = value;
        }

        public int[] value() {
            return value;
        }

        @Override
        public byte id() {
            return TAG_INT_ARRAY;
        }

        @Override
        public void writePayload(final DataOutputStream out) throws IOException {
            out.writeInt(value.length);
            for (final int v : value) {
                out.writeInt(v);
            }
        }
    }

    /** {@code TAG_Long_Array}。 */
    public static final class LongArrayTag implements Tag {
        private final long[] value;

        public LongArrayTag(final long[] value) {
            this.value = value;
        }

        public long[] value() {
            return value;
        }

        @Override
        public byte id() {
            return TAG_LONG_ARRAY;
        }

        @Override
        public void writePayload(final DataOutputStream out) throws IOException {
            out.writeInt(value.length);
            for (final long v : value) {
                out.writeLong(v);
            }
        }
    }

    /** {@code TAG_List}（元素同型；元素 payload 不含 tagId）。 */
    public static final class ListTag implements Tag {
        private final byte elementId;
        private final List<Tag> values;

        public ListTag(final byte elementId, final List<Tag> values) {
            this.elementId = elementId;
            this.values = values;
        }

        public byte elementId() {
            return elementId;
        }

        public List<Tag> values() {
            return values;
        }

        @Override
        public byte id() {
            return TAG_LIST;
        }

        /**
         * {@code TAG_List} 的元素按索引寻址（NBT 线缆元素同型、无逐元素名字），
         * 因此不存在「名为 {@code name} 的子 tag」→ 返回 {@code null} 是查无此子节点的
         * 真实答案（可选查找契约，见 {@link Tag#child(String)}），不是静默返回的假值。
         */
        @Override
        public Tag child(final String name) {
            return null;
        }

        @Override
        public void writePayload(final DataOutputStream out) throws IOException {
            out.writeByte(elementId);
            out.writeInt(values.size());
            for (final Tag tag : values) {
                tag.writePayload(out);
            }
        }
    }

    /** {@code TAG_Compound}（插入顺序 = 序列化顺序，保证字节确定性）。 */
    public static final class CompoundTag implements Tag {
        private final Map<String, Tag> entries = new LinkedHashMap<>();

        public CompoundTag() {
        }

        public CompoundTag put(final String name, final Tag tag) {
            entries.put(name, tag);
            return this;
        }

        public CompoundTag putByte(final String name, final byte value) {
            return put(name, new ByteTag(value));
        }

        public CompoundTag putInt(final String name, final int value) {
            return put(name, new IntTag(value));
        }

        public CompoundTag putString(final String name, final String value) {
            return put(name, new StringTag(value));
        }

        public Tag get(final String name) {
            return entries.get(name);
        }

        public Map<String, Tag> entries() {
            return entries;
        }

        public boolean isEmpty() {
            return entries.isEmpty();
        }

        /** 是否有任意以 {@code name} 为子 tag 的 Compound（用于 PDC 遍历）。 */
        @Override
        public Tag child(final String name) {
            return entries.get(name);
        }

        @Override
        public byte id() {
            return TAG_COMPOUND;
        }

        @Override
        public void writePayload(final DataOutputStream out) throws IOException {
            for (final Map.Entry<String, Tag> entry : entries.entrySet()) {
                out.writeByte(entry.getValue().id());
                out.writeUTF(entry.getKey());
                entry.getValue().writePayload(out);
            }
            out.writeByte(TAG_END);
        }
    }

    /** Copy mutable branches without a binary round trip. Scalar tags are immutable. */
    public static CompoundTag copyCompound(final CompoundTag source) {
        return (CompoundTag) copy(source);
    }

    public static Tag copy(final Tag source) {
        return copy(source, 1);
    }

    private static Tag copy(final Tag source, final int depth) {
        if (depth > 128) throw new IllegalArgumentException("NBT depth exceeded or cyclic data");
        if (source instanceof CompoundTag compound) {
            final CompoundTag result = new CompoundTag();
            for (final var entry : compound.entries().entrySet()) {
                result.put(entry.getKey(), copy(entry.getValue(), depth + 1));
            }
            return result;
        }
        if (source instanceof ListTag list) {
            final List<Tag> result = new ArrayList<>(list.values().size());
            for (final Tag child : list.values()) result.add(copy(child, depth + 1));
            return new ListTag(list.elementId(), result);
        }
        if (source instanceof ByteArrayTag bytes) return new ByteArrayTag(bytes.value().clone());
        if (source instanceof IntArrayTag ints) return new IntArrayTag(ints.value().clone());
        if (source instanceof LongArrayTag longs) return new LongArrayTag(longs.value().clone());
        if (source instanceof StringTag || source instanceof ByteTag || source instanceof ShortTag
                || source instanceof IntTag || source instanceof LongTag
                || source instanceof FloatTag || source instanceof DoubleTag) return source;
        throw new IllegalArgumentException("Unknown NBT tag implementation");
    }

    // ==================================================================
    //  二进制输出
    // ==================================================================

    /** 未命名根 tag 的完整线缆字节（{@code u8 tagId + payload}）。 */
    public static byte[] toBytes(final Tag tag) {
        return encode(tag, null);
    }

    /** Standard uncompressed NBT document, including the root name. */
    public static byte[] toNamedBytes(final Tag tag, final String name) {
        return encode(tag, java.util.Objects.requireNonNull(name, "name"));
    }

    private static byte[] encode(final Tag tag, final String name) {
        final ByteArrayOutputStream bytes = new ByteArrayOutputStream(64);
        final DataOutputStream out = new DataOutputStream(bytes);
        try {
            out.writeByte(tag.id());
            if (name != null) out.writeUTF(name);
            tag.writePayload(out);
            out.flush();
        } catch (final IOException e) {
            throw new UncheckedIOException(e);
        }
        return bytes.toByteArray();
    }

    /**
     * 未命名根 tag 的**二进制解码**（{@link #toBytes} 的逆过程）。
     *
     * <p>B2（掉落物组件保真）：拾取 upcall 把掉落物侧车里的 DataComponentPatch
     * 字节本体传回 Java，组件值就是这里解析出的 NBT tag。格式见类注释
     * （u8 tagId + payload，网络 NBT 形态）。
     *
     * @param bytes 恰好一个 root tag 的完整字节
     * @return 解析出的 tag
     * @throws IllegalStateException 字节不完整/有多余尾随字节/未知 tag
     */
    public static Tag fromBytes(final byte[] bytes) {
        if (bytes == null || bytes.length == 0) {
            throw new IllegalStateException("NBT 字节为空（无法解码 root tag）");
        }
        try {
            final DataInputStream in = new DataInputStream(new ByteArrayInputStream(bytes));
            final Tag tag = readTag(in);
            if (in.available() != 0) {
                throw new IllegalStateException(
                        "NBT root tag 后还有 " + in.available() + " 字节尾随数据");
            }
            return tag;
        } catch (final IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * 带根名的 NBT 二进制解码（{@code u8 TAG_COMPOUND + UTF 根名 + payload}）。
     *
     * <p>物品栈磁盘 payload 是带根名格式（{@code ContainerStackCodec.diskPayload} 写出），
     * 与 {@link #fromBytes} 的无根名格式不同。嵌套组件值用无根名格式。
     */
    public static Tag fromNamedBytes(final byte[] bytes) {
        if (bytes == null || bytes.length == 0) {
            throw new IllegalStateException("NBT 字节为空（无法解码 root tag）");
        }
        try {
            final DataInputStream in = new DataInputStream(new ByteArrayInputStream(bytes));
            final byte id = in.readByte();
            in.readUTF();  // 根名（物品栈恒为空串）
            final Tag tag = readPayload(in, id);
            if (in.available() != 0) {
                throw new IllegalStateException(
                        "NBT root tag 后还有 " + in.available() + " 字节尾随数据");
            }
            return tag;
        } catch (final IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** Share a single tag budget across all components and nested item stacks
     * decoded from a bounded, in-memory source. */
    static final class BoundedInput extends DataInputStream {
        private final ReadBudget budget;

        BoundedInput(byte[] input, int maxDepth, int maxTags) {
            super(new ByteArrayInputStream(input));
            budget = new ReadBudget(maxDepth, maxTags);
        }
    }

    /** 从流里读一个完整 tag（{@code u8 tagId + payload}）。 */
    public static Tag readTag(final DataInputStream in) throws IOException {
        final byte id = in.readByte();
        return in instanceof BoundedInput bounded ? readPayload(in, id, bounded.budget, 1)
                : readPayload(in, id);
    }

    /**
     * 从已解压的完整资源读取一个根标签。声明的数组/列表长度在分配内存之前
     * 与剩余字节、标签额度核对。根标签的深度为 1，并计入标签总数。
     * 仅此有界入口使用 available()，因为输入固定是 ByteArrayInputStream。
     */
    public static Tag fromBoundedBytes(final byte[] bytes, final boolean named, final int maxBytes,
                                       final int maxDepth, final int maxTags) {
        return new BoundedReader(maxBytes, maxDepth, maxTags, maxTags).read(bytes, named);
    }

    // A component embedded in a byte-array stream is followed by other fields.
    static Tag readLimitedTag(DataInputStream in, int depth, int tags) throws IOException {
        if (in instanceof BoundedInput) return readTag(in);
        return readPayload(in, in.readByte(), new ReadBudget(depth, tags), 1);
    }

    /** Single-owner read session for related resources that share an aggregate tag budget. */
    public static final class BoundedReader {
        private final int maxBytes;
        private final int maxDepth;
        private final int perDocument;
        private int remaining;

        public BoundedReader(final int maxBytes, final int maxDepth, final int perDocument,
                             final int totalTags) {
            if (maxBytes < 1 || maxDepth < 1 || maxDepth > 128 || perDocument < 1 || totalTags < 1) {
                throw new IllegalArgumentException("Invalid NBT resource budget");
            }
            this.maxBytes = maxBytes;
            this.maxDepth = maxDepth;
            this.perDocument = perDocument;
            remaining = totalTags;
        }

        public Tag read(final byte[] bytes, final boolean named) {
            if (bytes == null || bytes.length == 0 || bytes.length > maxBytes || remaining == 0) {
                throw new IllegalArgumentException("Invalid NBT resource size or exhausted budget");
            }
            final int limit = Math.min(perDocument, remaining);
            final ReadBudget budget = new ReadBudget(maxDepth, limit);
            try {
                final DataInputStream in = new DataInputStream(new ByteArrayInputStream(bytes));
                final byte id = in.readByte();
                if (named) in.readUTF();
                final Tag root = readPayload(in, id, budget, 1);
                if (in.available() != 0) throw new IOException("Trailing data after root tag");
                // Only a successfully decoded document can be retained in the caller's cache.
                // This also lets a named/unnamed root-format fallback share one budget.
                remaining -= limit - budget.remaining;
                return root;
            } catch (final IOException e) {
                throw new IllegalArgumentException("Invalid NBT resource", e);
            }
        }
    }

    private static final class ReadBudget {
        private final int maxDepth;
        private int remaining;

        ReadBudget(final int maxDepth, final int maxTags) {
            this.maxDepth = maxDepth;
            remaining = maxTags;
        }

        void consume(final int depth) throws IOException {
            if (depth > maxDepth || --remaining < 0) throw new IOException("NBT budget exceeded");
        }

        void checkList(final byte elementId, final int n, final int depth) throws IOException {
            if (n > remaining || (n > 0 && depth >= maxDepth) || elementId < TAG_END || elementId > TAG_LONG_ARRAY
                    || (elementId == TAG_END && n != 0)) throw new IOException("Invalid NBT list");
        }
    }

    private static int count(final DataInputStream in, final ReadBudget budget, final int width)
            throws IOException {
        final int n = in.readInt();
        if (budget != null && (n < 0 || n > in.available() / width)) {
            throw new IOException("Invalid NBT count");
        }
        return n;
    }

    private static Tag readPayload(final DataInputStream in, final byte id) throws IOException {
        return readPayload(in, id, null, 1);
    }

    private static Tag readPayload(final DataInputStream in, final byte id,
                                   final ReadBudget budget, final int depth) throws IOException {
        if (budget != null) budget.consume(depth);
        switch (id) {
            case TAG_BYTE:
                return new ByteTag(in.readByte());
            case TAG_SHORT:
                return new ShortTag(in.readShort());
            case TAG_INT:
                return new IntTag(in.readInt());
            case TAG_LONG:
                return new LongTag(in.readLong());
            case TAG_FLOAT:
                return new FloatTag(in.readFloat());
            case TAG_DOUBLE:
                return new DoubleTag(in.readDouble());
            case TAG_BYTE_ARRAY: {
                final int n = count(in, budget, 1);
                final byte[] value = new byte[n];
                in.readFully(value);
                return new ByteArrayTag(value);
            }
            case TAG_STRING:
                return new StringTag(in.readUTF());
            case TAG_LIST: {
                final byte elementId = in.readByte();
                final int width = switch (elementId) {
                    case TAG_SHORT, TAG_STRING -> 2;
                    case TAG_INT, TAG_FLOAT, TAG_BYTE_ARRAY, TAG_INT_ARRAY, TAG_LONG_ARRAY -> 4;
                    case TAG_LONG, TAG_DOUBLE -> 8;
                    case TAG_LIST -> 5;
                    default -> 1;
                };
                final int n = count(in, budget, width);
                if (budget != null) budget.checkList(elementId, n, depth);
                final List<Tag> values = new ArrayList<>(n);
                for (int i = 0; i < n; ++i) {
                    values.add(readPayload(in, elementId, budget, depth + 1));
                }
                return new ListTag(elementId, values);
            }
            case TAG_COMPOUND: {
                final CompoundTag compound = new CompoundTag();
                while (true) {
                    final byte childId = in.readByte();
                    if (childId == TAG_END) {
                        return compound;
                    }
                    final String name = in.readUTF();
                    if (budget != null && compound.get(name) != null) {
                        throw new IOException("Duplicate NBT key");
                    }
                    compound.put(name, readPayload(in, childId, budget, depth + 1));
                }
            }
            case TAG_INT_ARRAY: {
                final int n = count(in, budget, 4);
                final int[] value = new int[n];
                for (int i = 0; i < n; ++i) {
                    value[i] = in.readInt();
                }
                return new IntArrayTag(value);
            }
            case TAG_LONG_ARRAY: {
                final int n = count(in, budget, 8);
                final long[] value = new long[n];
                for (int i = 0; i < n; ++i) {
                    value[i] = in.readLong();
                }
                return new LongArrayTag(value);
            }
            default:
                throw new IOException("未知 NBT tag id: " + id);
        }
    }

    /**
     * NBT tag → JSON 树（{@link #fromJson} 的逆过程；用于 Component 的 Adventure
     * 反序列化）。只覆盖 {@code fromJson} 会产生的形态（bool=BoolTag、整数=Int/Long、
     * 小数=Double、字符串、同型列表、compound、混合列表的 {@code {"": 值}} 包装）。
     */
    public static JsonElement toJson(final Tag tag) {
        switch (tag.id()) {
            case TAG_BYTE:
                return new JsonPrimitive(((ByteTag) tag).value() != 0);
            case TAG_SHORT:
                return new JsonPrimitive(((ShortTag) tag).value());
            case TAG_INT:
                return new JsonPrimitive(((IntTag) tag).value());
            case TAG_LONG:
                return new JsonPrimitive(((LongTag) tag).value());
            case TAG_FLOAT:
                return new JsonPrimitive(((FloatTag) tag).value());
            case TAG_DOUBLE:
                return new JsonPrimitive(((DoubleTag) tag).value());
            case TAG_STRING:
                return new JsonPrimitive(((StringTag) tag).value());
            case TAG_LIST: {
                final ListTag list = (ListTag) tag;
                final JsonArray array = new JsonArray(list.values().size());
                for (final Tag element : list.values()) {
                    array.add(unwrapMixedElement(element));
                }
                return array;
            }
            case TAG_COMPOUND: {
                final CompoundTag compound = (CompoundTag) tag;
                final JsonObject object = new JsonObject();
                for (final Map.Entry<String, Tag> entry : compound.entries().entrySet()) {
                    object.add(entry.getKey(), toJson(entry.getValue()));
                }
                return object;
            }
            default:
                throw new IllegalStateException("NBT tag 不能被 Component JSON 表示: id="
                        + tag.id());
        }
    }

    /** 混合数组标量在 NbtOps 里被包成 {@code {"": 值}}（见 {@link #homogeneousList}）。 */
    private static JsonElement unwrapMixedElement(final Tag element) {
        if (element.id() == TAG_COMPOUND) {
            final CompoundTag compound = (CompoundTag) element;
            final Map<String, Tag> entries = compound.entries();
            if (entries.size() == 1 && entries.containsKey("")) {
                return toJson(entries.get(""));
            }
        }
        return toJson(element);
    }

    // ==================================================================
    //  JSON → NBT（Component 线缆形态；规则见类注释）
    // ==================================================================

    /**
     * JSON 树 → NBT tag（与 NbtOps 的行为对齐，见类注释）。
     *
     * @param json Gson JSON 树（{@code Component.serializeToTree} 的结果）
     * @return 对应 NBT tag（永不为 null）
     */
    public static Tag fromJson(final JsonElement json) {
        if (json == null || json.isJsonNull()) {
            // null 组件在 vanilla JSON 里等于空文本；NbtOps 对 null 无对应 tag，
            // 这里用空字符串 tag（与原版 ComponentSerialization 的 null → StringTag("") 等价）。
            return new StringTag("");
        }
        if (json.isJsonPrimitive()) {
            return primitiveToTag(json.getAsJsonPrimitive());
        }
        if (json.isJsonObject()) {
            final JsonObject object = json.getAsJsonObject();
            final CompoundTag compound = new CompoundTag();
            for (final Map.Entry<String, JsonElement> entry : object.entrySet()) {
                compound.put(entry.getKey(), fromJson(entry.getValue()));
            }
            return compound;
        }
        final JsonArray array = json.getAsJsonArray();
        final List<Tag> tags = new ArrayList<>(array.size());
        for (final JsonElement element : array) {
            tags.add(fromJson(element));
        }
        return homogeneousList(tags);
    }

    private static Tag primitiveToTag(final JsonPrimitive primitive) {
        if (primitive.isBoolean()) {
            return new ByteTag((byte) (primitive.getAsBoolean() ? 1 : 0));
        }
        if (primitive.isNumber()) {
            final String raw = primitive.getAsString();
            if (isIntegral(raw)) {
                final long value = primitive.getAsLong();
                if (value >= Integer.MIN_VALUE && value <= Integer.MAX_VALUE) {
                    return new IntTag((int) value);
                }
                return new LongTag(value);
            }
            return new DoubleTag(primitive.getAsDouble());
        }
        return new StringTag(primitive.getAsString());
    }

    private static boolean isIntegral(final String raw) {
        return raw.indexOf('.') < 0 && raw.indexOf('e') < 0 && raw.indexOf('E') < 0;
    }

    /**
     * 同型数组 → 同型 ListTag；混合数组 → ListTag&lt;CompoundTag&gt;（标量包成 {@code {"": 值}}）。
     * 与 {@code NbtOps.listBuilder()} 的真实行为一致（黄金字节已验证）。
     */
    private static Tag homogeneousList(final List<Tag> tags) {
        if (tags.isEmpty()) {
            // 空列表的 NBT 元素类型在 NbtOps 里是 TAG_END（0）——线缆上合法。
            return new ListTag(TAG_END, tags);
        }
        byte common = tags.get(0).id();
        boolean homogeneous = true;
        for (final Tag tag : tags) {
            if (tag.id() != common) {
                homogeneous = false;
                break;
            }
        }
        if (homogeneous) {
            return new ListTag(common, tags);
        }
        // 全数字：NbtOps 把数字列表提升为最宽类型（有浮点→Double，有 long→Long，否则 Int）。
        boolean allNumeric = true;
        boolean hasDouble = false;
        boolean hasLong = false;
        for (final Tag tag : tags) {
            switch (tag.id()) {
                case TAG_BYTE:
                case TAG_SHORT:
                case TAG_INT:
                    break;
                case TAG_LONG:
                    hasLong = true;
                    break;
                case TAG_FLOAT:
                case TAG_DOUBLE:
                    hasDouble = true;
                    break;
                default:
                    allNumeric = false;
                    break;
            }
        }
        if (allNumeric) {
            final List<Tag> promoted = new ArrayList<>(tags.size());
            for (final Tag tag : tags) {
                promoted.add(promoteNumber(tag, hasDouble, hasLong));
            }
            return new ListTag(promoted.get(0).id(), promoted);
        }
        // 混合（含 Compound）：统一 CompoundTag；非 Compound 元素 → {"": 元素}。
        final List<Tag> wrapped = new ArrayList<>(tags.size());
        for (final Tag tag : tags) {
            if (tag instanceof CompoundTag) {
                wrapped.add(tag);
            } else {
                wrapped.add(new CompoundTag().put("", tag));
            }
        }
        return new ListTag(TAG_COMPOUND, wrapped);
    }

    private static Tag promoteNumber(final Tag tag, final boolean toDouble, final boolean toLong) {
        final long longValue;
        final double doubleValue;
        switch (tag.id()) {
            case TAG_BYTE:
                longValue = ((ByteTag) tag).value();
                doubleValue = longValue;
                break;
            case TAG_SHORT:
                longValue = ((ShortTag) tag).value();
                doubleValue = longValue;
                break;
            case TAG_INT:
                longValue = ((IntTag) tag).value();
                doubleValue = longValue;
                break;
            case TAG_LONG:
                longValue = ((LongTag) tag).value();
                doubleValue = (double) longValue;
                break;
            case TAG_FLOAT:
                longValue = (long) ((FloatTag) tag).value();
                doubleValue = ((FloatTag) tag).value();
                break;
            case TAG_DOUBLE:
                longValue = (long) ((DoubleTag) tag).value();
                doubleValue = ((DoubleTag) tag).value();
                break;
            default:
                throw new IllegalArgumentException("not a numeric NBT tag: " + tag.id());
        }
        if (toDouble) {
            return new DoubleTag(doubleValue);
        }
        if (toLong) {
            return new LongTag(longValue);
        }
        return new IntTag((int) longValue);
    }
}
