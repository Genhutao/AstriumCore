package com.mcchajian.rt.inventory;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.List;
import java.util.Map;

import org.bukkit.enchantments.Enchantment;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.gson.GsonComponentSerializer;

/**
 * ItemStack 的 {@code DataComponentPatch} 线缆编码（协议 774 / 1.21.11）。
 *
 * <p><b>线缆格式（反汇编 + 真实 codec 黄金字节双重确认）</b>：
 * <pre>
 *   ItemStack = VarInt(count) + VarInt(itemId) + DataComponentPatch
 *   DataComponentPatch =
 *       VarInt(addedCount) + VarInt(removedCount)
 *     + [ VarInt(componentTypeId) + 组件值 ]* addedCount
 *     + [ VarInt(componentTypeId) ]* removedCount
 * </pre>
 * 依据：{@code net.minecraft.core.component.DataComponentPatch$3.encode/decode}
 * （{@code javap -c}：先写 added、再写 removed、然后才是条目；本仓库早期把 removed
 * 写在条目之后是错的 —— 自洽往返能过、真实客户端解码错位断线）。组件值字节用
 * {@code DataComponents.xxx.streamCodec()} 的真实编码逐字节比对
 * （见 {@code build/tmp/itemmeta/gold.txt} 与 {@code ProbeValues}）。
 *
 * <p><b>组件值（2026-12-11 真实 Paper + 真实图形客户端抓包核对）</b>：
 * {@code custom_name/item_name/lore} 的值是 **Component 的 NBT 形态**
 * （TAG_Compound，如 {@"text":"Excalibur"}），不是裸 TAG_String。
 *
 * <p><b>组件 id（真实服务端 Bootstrap 导出，不是猜的）</b>：
 * {@code custom_data=0, max_stack_size=1, max_damage=2, damage=3, unbreakable=4,
 * custom_name=6, item_name=9, lore=11, enchantments=13, custom_model_data=17,
 * repair_cost=19, enchantment_glint_override=21, glider=34}。
 *
 * <p><b>确定性</b>：added 条目按组件 id 升序写（客户端不关心顺序，但字节稳定便于测试）；
 * 附魔按真实线缆 id 升序（{@code ItemEnchantments} 的真实 map 迭代顺序是 holder id 排序）。
 */
public final class ItemComponentCodec {

    private ItemComponentCodec() {
    }

    // ---- 真实组件 id（BuiltInRegistries.DATA_COMPONENT_TYPE 导出值） ----
    static final int CUSTOM_DATA = 0;
    static final int MAX_STACK_SIZE = 1;
    static final int MAX_DAMAGE = 2;
    static final int DAMAGE = 3;
    static final int UNBREAKABLE = 4;
    static final int CUSTOM_NAME = 6;
    static final int ITEM_NAME = 9;
    static final int LORE = 11;
    static final int ENCHANTMENTS = 13;
    static final int CUSTOM_MODEL_DATA = 17;
    static final int REPAIR_COST = 19;
    static final int ENCHANTMENT_GLINT_OVERRIDE = 21;
    static final int INTANGIBLE_PROJECTILE = 22;
    static final int GLIDER = 34;
    static final int STORED_ENCHANTMENTS = 41;
    static final int CHARGED_PROJECTILES = 47;
    static final int BLOCK_ENTITY_DATA = 58;
    static final int CONTAINER = 73;
    static final int LOCK = 76;
    static final int POTION_CONTENTS = 49;
    static final int SUSPICIOUS_STEW_EFFECTS = 51;
    static final int WRITABLE_BOOK_CONTENT = 52;
    static final int WRITTEN_BOOK_CONTENT = 53;
    static final int TRIM = 54;
    static final int FIREWORKS = 67;

    /** 空补丁的真实字节（{@code DataComponentPatch.EMPTY} 的编码）。 */
    public static final byte[] EMPTY_PATCH = {0, 0};

    // Plain stacks, damage and enchantments do not need the text serializer.
    // In particular a player's first pickup should not resolve Gson services.
    private static final class RichText {
        static final GsonComponentSerializer GSON = GsonComponentSerializer.gson();
    }

    // ==================================================================
    //  组件值编码（全部与真实 streamCodec 逐字节一致）
    // ==================================================================

    /**
     * {@code Component} 组件值 = 未命名根 NBT tag（{@code ByteBufCodecs.tagCodec}）。
     *
     * <p><b>线缆真值（2026-12-11 用真实 Paper 1.21.11 + 真实图形客户端抓包核对）</b>：
     * 组件值必须是 **TAG_Compound**（Component 的 NBT 形态，如
     * {@code {"text":"Excalibur"}}），<b>不是</b>裸 TAG_String。此前把
     * {@code Component.text("Excalibur")} 编码成 {@code 08 0009 "Excalibur"}，
     * 真实客户端的 {@code set_entity_data} 解码器直接 DecoderException 断线；
     * Paper 的同一物品发出的是 Component 的 NBT compound（含 {@code text}/{@code extra} 键）。
     *
     * <p><b>快路径</b>：纯文本且无样式/无子节点（最常见）直接写规范形态的 compound：
     * {@code TAG_Compound + TAG_String("text") + UTF("...") + TAG_End}，避免 Gson 树构建；
     * 含 surrogates（非 BMP 字符，modified-UTF8 与 UTF-8 不一致）或样式/子节点时走
     * Gson + NbtOps 等价转换（正确性优先）。
     */
    static byte[] componentValue(final Component component) {
        if (component instanceof net.kyori.adventure.text.TextComponent) {
            final net.kyori.adventure.text.TextComponent text =
                    (net.kyori.adventure.text.TextComponent) component;
            if (text.children().isEmpty() && text.style().isEmpty()
                    && !hasSurrogate(text.content())) {
                final ByteArrayOutputStream out = new ByteArrayOutputStream(32);
                final DataOutputStream data = new DataOutputStream(out);
                try {
                    data.writeByte(Nbt.TAG_COMPOUND);
                    data.writeByte(Nbt.TAG_STRING);
                    data.writeUTF("text");
                    data.writeUTF(text.content());
                    data.writeByte(Nbt.TAG_END);
                    data.flush();
                } catch (final IOException e) {
                    throw new UncheckedIOException(e);
                }
                return out.toByteArray();
            }
        }
        return Nbt.toBytes(Nbt.fromJson(RichText.GSON.serializeToTree(component)));
    }

    /** 是否含 UTF-16 surrogate（{@code DataOutput.writeUTF} 的 modified-UTF8 与 NBT UTF-8 会分叉）。 */
    private static boolean hasSurrogate(final String value) {
        for (int i = 0; i < value.length(); ++i) {
            if (Character.isSurrogate(value.charAt(i))) {
                return true;
            }
        }
        return false;
    }

    /** {@code minecraft:lore} = VarInt(行数) + 每行 Component tag。 */
    static byte[] loreValue(final List<Component> lines) {
        final ByteArrayOutputStream out = new ByteArrayOutputStream(32);
        writeVarInt(out, lines.size());
        for (final Component line : lines) {
            append(out, componentValue(line));
        }
        return out.toByteArray();
    }

    /** {@code minecraft:enchantments} = VarInt(数量) + [VarInt(附魔线缆 id) + VarInt(等级)]*。 */
    static byte[] enchantmentsValue(final Map<Enchantment, Integer> enchantments) {
        final ByteArrayOutputStream out = new ByteArrayOutputStream(8 * enchantments.size() + 2);
        writeVarInt(out, enchantments.size());
        for (final Map.Entry<Enchantment, Integer> entry : enchantments.entrySet()) {
            writeVarInt(out, entry.getKey().networkId());
            writeVarInt(out, entry.getValue());
        }
        return out.toByteArray();
    }

    /**
     * {@code minecraft:custom_model_data}（legacy int 语义 = floats[0]）：
     * VarInt(floats) + f32* + VarInt(flags) + bool* + VarInt(strings) + UTF8* + VarInt(colors) + i32*。
     */
    static byte[] customModelDataValue(final int value) {
        final ByteArrayOutputStream out = new ByteArrayOutputStream(8);
        writeVarInt(out, 1);
        writeF32(out, (float) value);
        writeVarInt(out, 0);
        writeVarInt(out, 0);
        writeVarInt(out, 0);
        return out.toByteArray();
    }

    /** 整数组件（damage / max_stack_size / repair_cost）= VarInt。 */
    static byte[] intValue(final int value) {
        final ByteArrayOutputStream out = new ByteArrayOutputStream(5);
        writeVarInt(out, value);
        return out.toByteArray();
    }

    /** 布尔组件（enchantment_glint_override）= 1 字节 true/false。 */
    static byte[] boolValue(final boolean value) {
        return new byte[] {(byte) (value ? 1 : 0)};
    }

    // ==================================================================
    //  整个补丁
    // ==================================================================

    /**
     * 把一个 {@link ItemMetaImpl} 编码成 DataComponentPatch 字节（不含 count/itemId）。
     *
     * @param meta 物品 meta（可为 null）
     * @return 补丁字节；无任何组件时返回 {@link #EMPTY_PATCH}（{@code 0,0}）
     */
    public static byte[] encodePatch(final ItemMetaImpl meta) {
        if (meta == null || meta.isEmpty()) {
            return EMPTY_PATCH;
        }
        final ByteArrayOutputStream out = new ByteArrayOutputStream(64);
        int count = 0;
        // A glider may be added to armor or removed from a prototype elytra.
        if (meta.customData != null && !meta.customData.isEmpty()) {
            ++count;
        }
        if (meta.maxStackSize != null) {
            ++count;
        }
        if (meta.damage != null) {
            ++count;
        }
        if (meta.unbreakable) {
            ++count;
        }
        if (meta.customName != null) {
            ++count;
        }
        if (meta.itemName != null) {
            ++count;
        }
        if (meta.lore != null && !meta.lore.isEmpty()) {
            ++count;
        }
        if (meta.enchantments != null && !meta.enchantments.isEmpty()) {
            ++count;
        }
        if (meta.customModelData != null) {
            ++count;
        }
        if (meta.repairCost != null) {
            ++count;
        }
        if (meta.glintOverride != null) {
            ++count;
        }
        if (meta.intangibleProjectile) ++count;
        if (Boolean.TRUE.equals(meta.glider)) ++count;
        if (meta.storedEnchantments != null && !meta.storedEnchantments.isEmpty()) ++count;
        if (meta.chargedShots != null) ++count;
        if (meta.boxValues != null) ++count;
        if (meta.containerContents != null) ++count;
        if (meta.boxLock != null) ++count;
        if (meta.potionContents != null) ++count;
        if (meta.stewEffects != null) ++count;
        if (meta.book != null) ++count;
        if (meta.rocket != null) ++count;
        if (meta.trim != null) ++count;
        writeVarInt(out, count);
        // Both header counts precede the additions. Only the removed ids
        // themselves follow the last value in the added list.
        boolean removeGlider = Boolean.FALSE.equals(meta.glider);
        writeVarInt(out, removeGlider ? 1 : 0);

        if (meta.customData != null && !meta.customData.isEmpty()) {
            writeVarInt(out, CUSTOM_DATA);
            append(out, Nbt.toBytes(meta.customData));
        }
        if (meta.maxStackSize != null) {
            writeVarInt(out, MAX_STACK_SIZE);
            append(out, intValue(meta.maxStackSize));
        }
        if (meta.damage != null) {
            writeVarInt(out, DAMAGE);
            append(out, intValue(meta.damage));
        }
        if (meta.unbreakable) {
            writeVarInt(out, UNBREAKABLE);  // Unit 组件值 = 0 字节
        }
        if (meta.customName != null) {
            writeVarInt(out, CUSTOM_NAME);
            append(out, componentValue(meta.customName));
        }
        if (meta.itemName != null) {
            writeVarInt(out, ITEM_NAME);
            append(out, componentValue(meta.itemName));
        }
        if (meta.lore != null && !meta.lore.isEmpty()) {
            writeVarInt(out, LORE);
            append(out, loreValue(meta.lore));
        }
        if (meta.enchantments != null && !meta.enchantments.isEmpty()) {
            writeVarInt(out, ENCHANTMENTS);
            append(out, enchantmentsValue(meta.enchantments));
        }
        if (meta.customModelData != null) {
            writeVarInt(out, CUSTOM_MODEL_DATA);
            append(out, customModelDataValue(meta.customModelData));
        }
        if (meta.repairCost != null) {
            writeVarInt(out, REPAIR_COST);
            append(out, intValue(meta.repairCost));
        }
        if (meta.glintOverride != null) {
            writeVarInt(out, ENCHANTMENT_GLINT_OVERRIDE);
            append(out, boolValue(meta.glintOverride));
        }
        if (meta.intangibleProjectile) {
            writeVarInt(out, INTANGIBLE_PROJECTILE);
            // Unlike unbreakable and glider this unit has no explicit stream
            // codec. Vanilla encodes Codec.unit through anonymous NBT.
            out.write(10);
            out.write(0);
        }
        if (Boolean.TRUE.equals(meta.glider)) writeVarInt(out, GLIDER);
        if (meta.storedEnchantments != null && !meta.storedEnchantments.isEmpty()) {
            writeVarInt(out, STORED_ENCHANTMENTS);
            append(out, enchantmentsValue(meta.storedEnchantments));
        }
        if (meta.chargedShots != null) {
            writeVarInt(out, CHARGED_PROJECTILES);
            append(out, meta.chargedShots.wire());
        }
        if (meta.potionContents != null) {
            writeVarInt(out, POTION_CONTENTS);
            append(out, meta.potionContents.wire());
        }
        if (meta.stewEffects != null) {
            writeVarInt(out, SUSPICIOUS_STEW_EFFECTS);
            append(out, meta.stewEffects.wire());
        }
        if (meta.book != null) {
            writeVarInt(out, meta.book instanceof BookContents.Draft ? WRITABLE_BOOK_CONTENT : WRITTEN_BOOK_CONTENT);
            append(out, meta.book.wire());
        }
        if (meta.trim != null) {
            writeVarInt(out, TRIM);
            append(out, meta.trim.wire());
        }
        if (meta.boxValues != null) {
            writeVarInt(out, BLOCK_ENTITY_DATA);
            meta.boxValues.write(out);
        }
        if (meta.rocket != null) {
            writeVarInt(out, FIREWORKS);
            append(out, meta.rocket.wire());
        }
        if (meta.containerContents != null) {
            writeVarInt(out, CONTAINER);
            append(out, meta.containerContents.wire());
        }
        if (meta.boxLock != null) {
            writeVarInt(out, LOCK);
            meta.boxLock.write(out);
        }
        if (removeGlider) writeVarInt(out, GLIDER);
        return out.toByteArray();
    }

    // ==================================================================
    //  DataComponentPatch → ItemMetaImpl 解码（B2：掉落物拾取还原组件）
    // ==================================================================

    /**
     * 把一个 {@code DataComponentPatch} 字节解码回 {@link ItemMetaImpl}。
     *
     * <p>B2（掉落物组件保真）用途：拾取 upcall 把掉落物侧车里的补丁字节传回 Java，
     * 这里按 {@link #encodePatch(ItemMetaImpl)} 的同一套线缆格式逆解析，保证
     * 「掉落 → 拾取」后 item_name/lore/enchantments/damage/PDC 全部还原。
     *
     * <p><b>只解析本运行时编码器会产出的形态</b>：未知组件 id / 未支持的 removed 组件 /
     * custom_model_data 的非零扩展段一律明确 UOE（不猜、不返回半对结果）。
     *
     * @param patch 补丁字节（{@code {0,0}} = 空；null/空数组视为无补丁）
     * @return meta（可能是空 meta，调用方用 {@link ItemMetaImpl#isEmpty()} 判定）
     */
    public static ItemMetaImpl decodePatch(final byte[] patch) {
        if (patch == null || patch.length == 0) {
            return new ItemMetaImpl();
        }
        return readPatch(new java.io.DataInputStream(new java.io.ByteArrayInputStream(patch)), Scope.ROOT);
    }

    // A box can contain a loaded crossbow. Neither a projectile nor an
    // occupied slot can contain another component that recurses into storage.
    enum Scope { ROOT, SLOT, PROJECTILE }

    static ItemMetaImpl readPatch(final java.io.DataInputStream in, final Scope scope) {
        return readPatch(in, scope, null);
    }

    // Creative stack fields have lengths on the wire. Check what the ordinary
    // decoder actually consumes, even when adjacent fields concatenate into
    // another valid patch. Nested patches use the normal two-argument path.
    static ItemMetaImpl readPatch(final java.io.DataInputStream in, final Scope scope, final byte[][] fields) {
        try {
            final ItemMetaImpl meta = new ItemMetaImpl();
            final int added = readVarInt(in);
            // 真实 codec 顺序：added 计数、removed 计数，然后逐条 added/removed。
            final int removed = readVarInt(in);
            if (added < 0 || added > in.available() || removed < 0 || removed > 1) {
                throw new IllegalStateException("Invalid or unsupported component counts " + added + "/" + removed);
            }
            // Components above ID 63 are checked separately. Reject duplicate fields
            // before reading or allocating the next value.
            long seen = 0;
            for (int i = 0; i < added; ++i) {
                final int id = readVarInt(in);
                final int before = fields == null ? 0 : in.available();
                if (id >= 0 && id < 64) {
                    if ((seen & (1L << id)) != 0) throw new IllegalStateException("Duplicate component " + id);
                    seen |= 1L << id;
                }
                switch (id) {
                    case SUSPICIOUS_STEW_EFFECTS:
                        meta.stewEffects = StewEffects.read(in);
                        break;
                    case WRITABLE_BOOK_CONTENT:
                    case WRITTEN_BOOK_CONTENT:
                        if (meta.book != null) throw new java.io.IOException("Conflicting book contents");
                        meta.book = BookContents.read(id, in);
                        break;
                    case FIREWORKS:
                        meta.rocket = RocketFlight.read(in);
                        break;
                    case TRIM:
                        meta.runtimeSetDataComponent(TRIM, ArmorTrimValue.read(in));
                        break;
                    case BLOCK_ENTITY_DATA:
                        if (scope != Scope.ROOT) throw new java.io.IOException("Nested block data");
                        meta.boxValues = ShulkerData.read(id, in);
                        break;
                    case LOCK:
                        if (scope != Scope.ROOT || meta.boxLock != null)
                            throw new java.io.IOException("Nested or duplicate box lock");
                        meta.boxLock = ShulkerData.read(id, in);
                        break;
                    case CONTAINER:
                        if (scope != Scope.ROOT || meta.containerContents != null)
                            throw new java.io.IOException("Nested or duplicate container component");
                        meta.containerContents = ContainerContents.read(in);
                        break;
                    case CHARGED_PROJECTILES:
                        if (scope == Scope.PROJECTILE) throw new java.io.IOException("Nested charged projectiles");
                        meta.chargedShots = ChargedShots.read(in);
                        break;
                    case POTION_CONTENTS:
                        meta.potionContents = BasePotionContents.read(in);
                        break;
                    case CUSTOM_DATA: {
                        final Nbt.Tag tag = Nbt.readTag(in);
                        if (!(tag instanceof Nbt.CompoundTag)) {
                            throw new IllegalStateException(
                                    "custom_data 补丁值不是 compound tag: " + tag.id());
                        }
                        meta.runtimeSetDataComponent(CUSTOM_DATA, tag);
                        break;
                    }
                    case MAX_STACK_SIZE:
                    case DAMAGE:
                    case REPAIR_COST:
                        meta.runtimeSetDataComponent(id, Integer.valueOf(readVarInt(in)));
                        break;
                    case INTANGIBLE_PROJECTILE:
                        if (in.readUnsignedByte() != 10 || in.readUnsignedByte() != 0) {
                            throw new IllegalStateException("Expected an empty intangible_projectile compound");
                        }
                        meta.runtimeSetDataComponent(id, Boolean.TRUE);
                        break;
                    case GLIDER:
                    case UNBREAKABLE:
                        meta.runtimeSetDataComponent(id, Boolean.TRUE);
                        break;
                    case CUSTOM_NAME:
                    case ITEM_NAME:
                        meta.runtimeSetDataComponent(id, componentFromTag(Nbt.readTag(in)));
                        break;
                    case LORE: {
                        final int rows = readVarInt(in);
                        if (rows < 0 || rows > in.available()) throw new IllegalStateException("Invalid lore count " + rows);
                        final java.util.List<Component> lines = new java.util.ArrayList<>(rows);
                        for (int row = 0; row < rows; ++row) {
                            lines.add(componentFromTag(Nbt.readTag(in)));
                        }
                        meta.runtimeSetDataComponent(LORE, lines);
                        break;
                    }
                    case ENCHANTMENTS:
                    case STORED_ENCHANTMENTS: {
                        final int n = readVarInt(in);
                        if (n < 0 || n > in.available() / 2) throw new IllegalStateException("Invalid enchantment count " + n);
                        final java.util.Map<Enchantment, Integer> map =
                                new java.util.LinkedHashMap<>();
                        for (int k = 0; k < n; ++k) {
                            final int enchantId = readVarInt(in);
                            final int level = readVarInt(in);
                            if (map.put(enchantmentByNetworkId(enchantId), level) != null) {
                                throw new IllegalArgumentException("Duplicate enchantment " + enchantId);
                            }
                        }
                        meta.runtimeSetDataComponent(id, map);
                        break;
                    }
                    case CUSTOM_MODEL_DATA: {
                        final int legacy = decodeCustomModelData(in);
                        meta.runtimeSetDataComponent(CUSTOM_MODEL_DATA, Integer.valueOf(legacy));
                        break;
                    }
                    case ENCHANTMENT_GLINT_OVERRIDE:
                        meta.runtimeSetDataComponent(ENCHANTMENT_GLINT_OVERRIDE,
                                Boolean.valueOf(in.readByte() != 0));
                        break;
                    default:
                        throw new UnsupportedOperationException(
                                "not implemented: 掉落物组件补丁解码（组件 id=" + id
                                        + " 不在本运行时编码器支持集 "
                                        + "custom_data/max_stack_size/damage/unbreakable/"
                                        + "custom_name/item_name/lore/enchantments/"
                                        + "custom_model_data/repair_cost/"
                                        + "enchantment_glint_override/intangible_projectile/glider/stored_enchantments/charged_projectiles/potion_contents/suspicious_stew_effects/books/trim/fireworks/container）");
                }
                if (fields != null && (id < 0 || id >= fields.length || fields[id] == null ||
                        before - in.available() != fields[id].length)) {
                    throw new java.io.IOException("Invalid component boundary at " + id);
                }
            }
            if (removed != 0) {
                final int id = readVarInt(in);
                if (id != GLIDER) throw new UnsupportedOperationException("Unsupported removed component " + id);
                if (meta.glider != null) throw new IllegalStateException("Added and removed glider in one patch");
                meta.glider = Boolean.FALSE;
            }
            if (scope == Scope.ROOT && in.available() != 0) {
                throw new IllegalStateException(
                        "组件补丁解码后有 " + in.available() + " 字节尾随数据");
            }
            return meta;
        } catch (final java.io.IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }

    /** custom_model_data 值（legacy int = floats[0]；扩展段非空 → 明确 UOE）。 */
    private static int decodeCustomModelData(final java.io.DataInputStream in)
            throws java.io.IOException {
        final int floats = readVarInt(in);
        int legacy = 0;
        for (int i = 0; i < floats; ++i) {
            final float value = in.readFloat();
            if (i == 0) {
                legacy = (int) value;
            }
        }
        final int flags = readVarInt(in);
        if (flags != 0) {
            throw new UnsupportedOperationException(
                    "not implemented: custom_model_data 的 flags 扩展段（count=" + flags + "）");
        }
        final int strings = readVarInt(in);
        if (strings != 0) {
            throw new UnsupportedOperationException(
                    "not implemented: custom_model_data 的 strings 扩展段（count=" + strings + "）");
        }
        final int colors = readVarInt(in);
        if (colors != 0) {
            throw new UnsupportedOperationException(
                    "not implemented: custom_model_data 的 colors 扩展段（count=" + colors + "）");
        }
        return legacy;
    }

    static Component componentFromTag(final Nbt.Tag tag) {
        if (tag instanceof Nbt.StringTag) {
            // 兼容旧补丁（历史版本把纯文本写成裸 StringTag）：按字面文本还原。
            return Component.text(((Nbt.StringTag) tag).value());
        }
        return RichText.GSON.deserialize(Nbt.toJson(tag).toString());
    }

    private static Enchantment enchantmentByNetworkId(final int networkId) {
        for (final Enchantment enchantment : Enchantment.values()) {
            if (enchantment.networkId() == networkId) {
                return enchantment;
            }
        }
        throw new IllegalStateException("附魔线缆 id 不存在于注册表: " + networkId);
    }

    /** DataComponentPatch 的 VarInt（组件计数 / 组件 id / 整数值）。 */
    static int readVarInt(final java.io.DataInputStream in) throws java.io.IOException {
        int value = 0;
        int shift = 0;
        while (true) {
            final int b = in.readUnsignedByte();
            if (shift == 28 && (b & 0xf0) != 0) throw new java.io.IOException("Component VarInt overflow");
            value |= (b & 0x7F) << shift;
            if ((b & 0x80) == 0) {
                return value;
            }
            shift += 7;
        }
    }

    // ==================================================================
    //  诊断：SNBT（ItemMeta#getAsString / getAsComponentString）
    // ==================================================================

    /**
     * 把已实现组件写成 SNBT 形态的组件 compound（真实语义见
     * {@code DataComponentPatch.CODEC} 的 NBT 表示，数值/结构遵循组件 value codec）。
     */
    static String snbt(final ItemMetaImpl meta) {
        final Nbt.CompoundTag root = new Nbt.CompoundTag();
        if (meta.customData != null && !meta.customData.isEmpty()) {
            root.put("minecraft:custom_data", meta.customData);
        }
        if (meta.maxStackSize != null) {
            root.put("minecraft:max_stack_size", new Nbt.IntTag(meta.maxStackSize));
        }
        if (meta.damage != null) {
            root.put("minecraft:damage", new Nbt.IntTag(meta.damage));
        }
        if (meta.unbreakable) {
            root.put("minecraft:unbreakable", new Nbt.CompoundTag());
        }
        if (meta.glider != null) {
            root.put(meta.glider ? "minecraft:glider" : "!minecraft:glider", new Nbt.CompoundTag());
        }
        if (meta.customName != null) {
            root.put("minecraft:custom_name", componentTag(meta.customName));
        }
        if (meta.itemName != null) {
            root.put("minecraft:item_name", componentTag(meta.itemName));
        }
        if (meta.lore != null && !meta.lore.isEmpty()) {
            final List<Nbt.Tag> lines = new java.util.ArrayList<>(meta.lore.size());
            for (final Component line : meta.lore) {
                lines.add(componentTag(line));
            }
            root.put("minecraft:lore", new Nbt.ListTag(lines.get(0).id(), lines));
        }
        if (meta.enchantments != null && !meta.enchantments.isEmpty()) {
            final Nbt.CompoundTag levels = new Nbt.CompoundTag();
            for (final Map.Entry<Enchantment, Integer> entry : meta.enchantments.entrySet()) {
                levels.put(entry.getKey().getKey().toString(), new Nbt.IntTag(entry.getValue()));
            }
            root.put("minecraft:enchantments", new Nbt.CompoundTag().put("levels", levels));
        }
        if (meta.storedEnchantments != null && !meta.storedEnchantments.isEmpty()) {
            final Nbt.CompoundTag levels = new Nbt.CompoundTag();
            meta.storedEnchantments.forEach((enchantment, level) ->
                    levels.putInt(enchantment.getKey().toString(), level));
            root.put("minecraft:stored_enchantments", new Nbt.CompoundTag().put("levels", levels));
        }
        if (meta.customModelData != null) {
            final Nbt.CompoundTag value = new Nbt.CompoundTag();
            value.put("floats", new Nbt.ListTag(Nbt.TAG_FLOAT, List.of(
                    new Nbt.FloatTag(meta.customModelData.floatValue()))));
            root.put("minecraft:custom_model_data", value);
        }
        if (meta.repairCost != null) {
            root.put("minecraft:repair_cost", new Nbt.IntTag(meta.repairCost));
        }
        if (meta.glintOverride != null) {
            root.put("minecraft:enchantment_glint_override",
                    new Nbt.ByteTag((byte) (meta.glintOverride.booleanValue() ? 1 : 0)));
        }
        if (meta.intangibleProjectile) root.put("minecraft:intangible_projectile", new Nbt.CompoundTag());
        if (meta.chargedShots != null) root.put("minecraft:charged_projectiles", meta.chargedShots.disk());
        if (meta.potionContents != null) root.put("minecraft:potion_contents", meta.potionContents.disk());
        if (meta.book != null) meta.book.put(root);
        if (meta.rocket != null) root.put("minecraft:fireworks", meta.rocket.disk());
        if (meta.stewEffects != null) root.put("minecraft:suspicious_stew_effects", meta.stewEffects.disk());
        if (meta.trim != null) root.put("minecraft:trim", meta.trim.disk());
        if (meta.boxValues != null) root.put("minecraft:block_entity_data", meta.boxValues.disk());
        if (meta.containerContents != null) root.put("minecraft:container", meta.containerContents.disk());
        if (meta.boxLock != null) root.put("minecraft:lock", meta.boxLock.disk());
        return toSnbt(root);
    }

    static Nbt.Tag componentTag(final Component component) {
        return Nbt.fromJson(RichText.GSON.serializeToTree(component));
    }

    /** 最小 SNBT 输出（字符串转义、compound/list/数组）。 */
    static String toSnbt(final Nbt.Tag tag) {
        final StringBuilder sb = new StringBuilder(64);
        appendSnbt(sb, tag, false);
        return sb.toString();
    }

    private static void appendSnbt(final StringBuilder sb, final Nbt.Tag tag, final boolean named) {
        switch (tag.id()) {
            case Nbt.TAG_BYTE:
                sb.append(((Nbt.ByteTag) tag).value()).append('b');
                break;
            case Nbt.TAG_SHORT:
                sb.append(((Nbt.ShortTag) tag).value()).append('s');
                break;
            case Nbt.TAG_INT:
                sb.append(((Nbt.IntTag) tag).value());
                break;
            case Nbt.TAG_LONG:
                sb.append(((Nbt.LongTag) tag).value()).append('L');
                break;
            case Nbt.TAG_FLOAT:
                sb.append(((Nbt.FloatTag) tag).value()).append('f');
                break;
            case Nbt.TAG_DOUBLE:
                sb.append(((Nbt.DoubleTag) tag).value()).append('d');
                break;
            case Nbt.TAG_STRING:
                quote(sb, ((Nbt.StringTag) tag).value());
                break;
            case Nbt.TAG_BYTE_ARRAY: {
                final byte[] values = ((Nbt.ByteArrayTag) tag).value();
                sb.append("[B;");
                for (int i = 0; i < values.length; ++i) {
                    if (i > 0) {
                        sb.append(',');
                    }
                    sb.append(values[i]).append('b');
                }
                sb.append(']');
                break;
            }
            case Nbt.TAG_INT_ARRAY: {
                final int[] values = ((Nbt.IntArrayTag) tag).value();
                sb.append("[I;");
                for (int i = 0; i < values.length; ++i) {
                    if (i > 0) {
                        sb.append(',');
                    }
                    sb.append(values[i]);
                }
                sb.append(']');
                break;
            }
            case Nbt.TAG_LONG_ARRAY: {
                final long[] values = ((Nbt.LongArrayTag) tag).value();
                sb.append("[L;");
                for (int i = 0; i < values.length; ++i) {
                    if (i > 0) {
                        sb.append(',');
                    }
                    sb.append(values[i]).append('L');
                }
                sb.append(']');
                break;
            }
            case Nbt.TAG_LIST: {
                sb.append('[');
                final List<Nbt.Tag> values = ((Nbt.ListTag) tag).values();
                for (int i = 0; i < values.size(); ++i) {
                    if (i > 0) {
                        sb.append(',');
                    }
                    appendSnbt(sb, values.get(i), false);
                }
                sb.append(']');
                break;
            }
            case Nbt.TAG_COMPOUND: {
                sb.append('{');
                int i = 0;
                for (final Map.Entry<String, Nbt.Tag> entry : ((Nbt.CompoundTag) tag).entries().entrySet()) {
                    if (i++ > 0) {
                        sb.append(',');
                    }
                    quote(sb, entry.getKey());
                    sb.append(':');
                    appendSnbt(sb, entry.getValue(), true);
                }
                sb.append('}');
                break;
            }
            default:
                throw new IllegalArgumentException("unsupported NBT tag id in SNBT: " + tag.id());
        }
    }

    private static void quote(final StringBuilder sb, final String value) {
        sb.append('"');
        for (int i = 0; i < value.length(); ++i) {
            final char ch = value.charAt(i);
            switch (ch) {
                case '"':
                    sb.append("\\\"");
                    break;
                case '\\':
                    sb.append("\\\\");
                    break;
                case '\n':
                    sb.append("\\n");
                    break;
                case '\r':
                    sb.append("\\r");
                    break;
                case '\t':
                    sb.append("\\t");
                    break;
                default:
                    sb.append(ch);
                    break;
            }
        }
        sb.append('"');
    }

    // ==================================================================
    //  字节工具（VarInt 是协议级；f32/i32 是大端）
    // ==================================================================

    /** 写 VarInt（与 {@code net.minecraft.network.VarInt} 一致）。 */
    static void writeVarInt(final ByteArrayOutputStream out, final int value) {
        int v = value;
        while ((v & 0xFFFFFF80) != 0) {
            out.write((v & 0x7F) | 0x80);
            v >>>= 7;
        }
        out.write(v & 0x7F);
    }

    static void writeF32(final ByteArrayOutputStream out, final float value) {
        final int bits = Float.floatToRawIntBits(value);
        out.write((bits >>> 24) & 0xFF);
        out.write((bits >>> 16) & 0xFF);
        out.write((bits >>> 8) & 0xFF);
        out.write(bits & 0xFF);
    }

    static void writeI32(final ByteArrayOutputStream out, final int value) {
        out.write((value >>> 24) & 0xFF);
        out.write((value >>> 16) & 0xFF);
        out.write((value >>> 8) & 0xFF);
        out.write(value & 0xFF);
    }

    private static void append(final ByteArrayOutputStream out, final byte[] bytes) {
        out.writeBytes(bytes);
    }
}
