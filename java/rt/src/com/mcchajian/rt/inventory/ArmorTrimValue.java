package com.mcchajian.rt.inventory;

import java.io.DataInputStream;
import java.io.IOException;

/**
 * {@code minecraft:trim}（真实线缆 id 54）的 ArmorTrim 值。
 *
 * <p>原版 {@code ArmorTrim.STREAM_CODEC} 的线缆形状是两个 Holder 引用：
 * {@code material} 与 {@code pattern}，都是 trim_material / trim_pattern 注册表的网络 id
 * （VarInt，注册表迭代顺序，0 起）。这与 {@code ArmorTrim.CODEC}（磁盘上是
 * {@code {material:"ns:gold", pattern:"ns:sentry"}} 两个 registry key 字符串）是两种编码，
 * 所以这个类同时提供 {@link #wire()}（线缆）与 {@link #disk()}（磁盘）两个方向。
 *
 * <p>索引顺序与原生侧 {@code native/src/world/smithing.cpp} 的 kTrimMaterials /
 * kTrimPatterns 完全一致，两处都来自同一份数据包注册表。
 */
final class ArmorTrimValue {

    /** trim_material 注册表顺序（11 项，与 data/minecraft/trim_material 一致）。 */
    static final String[] MATERIALS = {
        "amethyst", "copper", "diamond", "emerald", "gold", "iron", "lapis", "netherite",
        "quartz", "redstone", "resin"};

    /** trim_pattern 注册表顺序（18 项，与 data/minecraft/trim_pattern 一致）。 */
    static final String[] PATTERNS = {
        "bolt", "coast", "dune", "eye", "flow", "host", "raiser", "rib", "sentry", "shaper",
        "silence", "snout", "spire", "tide", "vex", "ward", "wayfinder", "wild"};

    final int material;
    final int pattern;

    ArmorTrimValue(int material, int pattern) {
        if (material < 0 || material >= MATERIALS.length) {
            throw new IllegalArgumentException("unknown trim material index " + material);
        }
        if (pattern < 0 || pattern >= PATTERNS.length) {
            throw new IllegalArgumentException("unknown trim pattern index " + pattern);
        }
        this.material = material;
        this.pattern = pattern;
    }

    static ArmorTrimValue read(DataInputStream in) throws IOException {
        return new ArmorTrimValue(readVarInt(in), readVarInt(in));
    }

    byte[] wire() {
        final byte[] out = new byte[10];
        int length = writeVarInt(out, 0, material);
        length = writeVarInt(out, length, pattern);
        final byte[] exact = new byte[length];
        System.arraycopy(out, 0, exact, 0, length);
        return exact;
    }

    /** 磁盘 {@code ArmorTrim.CODEC} 形状：两个 registry key 字符串。 */
    Nbt.CompoundTag disk() {
        final Nbt.CompoundTag tag = new Nbt.CompoundTag();
        tag.put("material", new Nbt.StringTag("minecraft:" + MATERIALS[material]));
        tag.put("pattern", new Nbt.StringTag("minecraft:" + PATTERNS[pattern]));
        return tag;
    }

    /** 从磁盘形状解析；未知材质/纹饰或缺少字段返回 null（调用方按"无 trim"处理）。 */
    static ArmorTrimValue fromDisk(Nbt.CompoundTag tag) {
        if (tag == null) return null;
        final int material = indexOf(MATERIALS, stringValue(tag, "material"));
        final int pattern = indexOf(PATTERNS, stringValue(tag, "pattern"));
        if (material < 0 || pattern < 0) return null;
        return new ArmorTrimValue(material, pattern);
    }

    private static String stringValue(Nbt.CompoundTag tag, String key) {
        final Nbt.Tag value = tag.get(key);
        return value instanceof Nbt.StringTag ? ((Nbt.StringTag) value).value() : null;
    }

    private static int indexOf(String[] table, String name) {
        if (name == null) return -1;
        final String bare = name.startsWith("minecraft:") ? name.substring("minecraft:".length()) : name;
        for (int i = 0; i < table.length; ++i) {
            if (table[i].equals(bare)) return i;
        }
        return -1;
    }

    private static int readVarInt(DataInputStream in) throws IOException {
        int value = 0;
        int shift = 0;
        while (true) {
            final int b = in.readUnsignedByte();
            value |= (b & 0x7F) << shift;
            if ((b & 0x80) == 0) return value;
            shift += 7;
            if (shift > 35) throw new IOException("varint too long");
        }
    }

    private static int writeVarInt(byte[] out, int offset, int value) {
        int at = offset;
        while ((value & ~0x7F) != 0) {
            out[at++] = (byte) ((value & 0x7F) | 0x80);
            value >>>= 7;
        }
        out[at++] = (byte) value;
        return at;
    }

    @Override
    public boolean equals(Object other) {
        if (!(other instanceof ArmorTrimValue)) return false;
        final ArmorTrimValue that = (ArmorTrimValue) other;
        return material == that.material && pattern == that.pattern;
    }

    @Override
    public int hashCode() {
        return material * 31 + pattern;
    }

    @Override
    public String toString() {
        return "ArmorTrim(" + MATERIALS[material] + "/" + PATTERNS[pattern] + ")";
    }
}
