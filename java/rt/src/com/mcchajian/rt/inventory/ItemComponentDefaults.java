package com.mcchajian.rt.inventory;

import java.util.Locale;

import org.bukkit.Material;
import org.bukkit.inventory.ItemRarity;

import io.papermc.paper.datacomponent.DataComponentType;
import io.papermc.paper.datacomponent.DataComponentTypes;
import io.papermc.paper.datacomponent.item.SwingAnimation;

import net.kyori.adventure.key.Key;
import net.kyori.adventure.text.Component;

/**
 * 物品**原型默认 DataComponent 表**的运行期求值（B1 修复，P1-4 系列）。
 *
 * <p><b>数据来源</b>：{@link ItemComponentDefaultsData}（生成物）←
 * {@code reference/mcdata/item_components.json} ←
 * {@code tools/codegen/lootgen/probe/ItemComponentsProbe.java} 用真实
 * Paper 1.21.11 服务端 {@code Bootstrap.bootStrap()} 后
 * {@code new ItemStack(item).getComponents()} 的逐项导出。组件 id 来自
 * {@code BuiltInRegistries.DATA_COMPONENT_TYPE} 注册序（不是手写数字）。
 *
 * <p><b>语义（对齐 Paper 1.21.11 / {@code CraftItemStack#getData}）</b>：
 * {@code ItemStack#getData/getDataTypes/hasData} = 「物品原型默认组件 + 补丁」。
 * 本类只负责原型那一层；补丁层由 {@code ItemStack}/{@link ItemMetaImpl} 自己叠加。
 *
 * <p><b>诚实边界（不返回半对结果）</b>：原型里有值、但本运行时还没有对应值对象
 * 的组件（例如 {@code attribute_modifiers} 的属性修饰符集合），
 * {@link #value(int, int)} 明确抛 {@link UnsupportedOperationException} 并点名组件；
 * {@code hasData/getDataTypes} 仍然按真实原型表返回（存在性是真值）。
 *
 * <p><b>性能</b>：物品下标 = Material.ordinal() → 下标缓存（O(1)，仅首次二分解算）；
 * 一次 getData 线性扫该物品的 ~12 条记录（无分配、无 JNI、无 JSON）。表只读共享，
 * 类初始化一次解码。
 */
public final class ItemComponentDefaults {

    // ---- 值种类（与生成器 gen_item_components_java.py 的 KIND_* 逐值一致）----
    static final int KIND_NONE = 0;
    static final int KIND_INT = 1;
    static final int KIND_FLOAT = 2;
    static final int KIND_BOOL = 3;
    static final int KIND_RARITY = 4;
    static final int KIND_ITEM_NAME = 5;
    static final int KIND_ITEM_MODEL = 6;
    static final int KIND_KEY = 7;
    static final int KIND_FOOD = 8;
    static final int KIND_EMPTY_LORE = 9;
    static final int KIND_EMPTY_ENCHANTMENTS = 10;
    static final int KIND_EMPTY_TOOLTIP_DISPLAY = 11;
    static final int KIND_USE_EFFECTS = 12;
    static final int KIND_SWING_ANIMATION = 13;
    static final int KIND_ENCHANTABLE = 14;
    static final int KIND_MAP_COLOR = 15;
    static final int KIND_OMINOUS_AMPLIFIER = 16;

    /** 物品名（Material.name() 大写，字典序升序）。 */
    private static final String[] NAMES = ItemComponentDefaultsData.names();
    /** 物品下标 → 物品名（小写路径，用于派生 item_name/item_model）。 */
    private static final String[] ITEM_PATHS = new String[ItemComponentDefaultsData.ITEM_COUNT];
    /** 物品下标 → blob 起始字节。 */
    private static final int[] STARTS;
    /** 原型组件记录 blob。 */
    private static final byte[] BLOB = ItemComponentDefaultsData.itemBlob();
    /** 字符串池（break_sound 的 sound_id 等）。 */
    private static final String[] STRING_POOL = ItemComponentDefaultsData.stringPool();

    /** {@link Material} 枚举常量数（含 LEGACY_*；Material 是 enum，ordinal 稳定）。 */
    private static final int MATERIAL_COUNT = Material.values().length;
    /** Material.ordinal() → 物品下标；{@link #UNRESOLVED} = 尚未解算。 */
    private static final int[] ITEM_INDEX_BY_ORDINAL = new int[MATERIAL_COUNT];
    /** 未解算哨兵（-1 是真实结果「无物品形态」，不能混用）。 */
    private static final int UNRESOLVED = -2;

    static {
        final byte[] startBytes = ItemComponentDefaultsData.itemStartBytes();
        if (startBytes.length != (ItemComponentDefaultsData.ITEM_COUNT + 1) * 4) {
            throw new IllegalStateException("ITEM_START 长度非法：" + startBytes.length);
        }
        STARTS = new int[ItemComponentDefaultsData.ITEM_COUNT + 1];
        for (int i = 0; i < STARTS.length; ++i) {
            final int at = i * 4;
            STARTS[i] = ((startBytes[at] & 0xFF) << 24)
                    | ((startBytes[at + 1] & 0xFF) << 16)
                    | ((startBytes[at + 2] & 0xFF) << 8)
                    | (startBytes[at + 3] & 0xFF);
        }
        if (STARTS[STARTS.length - 1] != BLOB.length) {
            throw new IllegalStateException("ITEM_START 末项 " + STARTS[STARTS.length - 1]
                    + " != blob 长度 " + BLOB.length);
        }
        final byte[] ordinalBytes = ItemComponentDefaultsData.nameOrdinalBytes();
        if (ordinalBytes.length != NAMES.length * 2) {
            throw new IllegalStateException("NAME_ORDINAL 长度非法：" + ordinalBytes.length);
        }
        for (int rank = 0; rank < NAMES.length; ++rank) {
            final int at = rank * 2;
            final int item = ((ordinalBytes[at] & 0xFF) << 8) | (ordinalBytes[at + 1] & 0xFF);
            ITEM_PATHS[item] = NAMES[rank].toLowerCase(Locale.ROOT);
        }
        for (int i = 0; i < ITEM_PATHS.length; ++i) {
            if (ITEM_PATHS[i] == null) {
                throw new IllegalStateException("物品下标 " + i + " 没有名字（生成表损坏）");
            }
        }
        java.util.Arrays.fill(ITEM_INDEX_BY_ORDINAL, UNRESOLVED);
    }

    private ItemComponentDefaults() {
    }

    // ------------------------------------------------------------------
    //  物品定位
    // ------------------------------------------------------------------

    /**
     * Material 名（大写）→ 物品下标；不在物品注册表（无物品形态）返回 -1。
     *
     * @param materialName {@code Material.name()}（大写）
     * @return 物品下标或 -1
     */
    public static int indexOfName(final String materialName) {
        if (materialName == null) {
            return -1;
        }
        int lo = 0;
        int hi = NAMES.length - 1;
        while (lo <= hi) {
            final int mid = (lo + hi) >>> 1;
            final int cmp = NAMES[mid].compareTo(materialName);
            if (cmp < 0) {
                lo = mid + 1;
            } else if (cmp > 0) {
                hi = mid - 1;
            } else {
                // 排序排名 → 注册表物品下标（生成器的 NAME_ORDINAL 反查）。
                return itemOfRank(mid);
            }
        }
        return -1;
    }

    /**
     * Material → 物品下标；null/无物品形态 → -1。
     *
     * <p><b>O(1)</b>：Material 是 enum，ordinal 稳定 → 结果按 ordinal 缓存在
     * {@code int[]} 里（仅首次对该 Material 做一次名字表二分，之后是数组读）。
     * 这是 {@code ItemStack#getData/hasData/getDataTypes} 的热路径。
     */
    public static int indexOf(final Material material) {
        if (material == null) {
            return -1;
        }
        final int ordinal = material.ordinal();
        final int cached = ITEM_INDEX_BY_ORDINAL[ordinal];
        if (cached != UNRESOLVED) {
            return cached;
        }
        final int itemIndex = indexOfName(material.name());
        ITEM_INDEX_BY_ORDINAL[ordinal] = itemIndex;
        return itemIndex;
    }

    private static int itemOfRank(final int rank) {
        final byte[] ordinalBytes = ItemComponentDefaultsData.nameOrdinalBytes();
        final int at = rank * 2;
        return ((ordinalBytes[at] & 0xFF) << 8) | (ordinalBytes[at + 1] & 0xFF);
    }

    /** 该物品的原型组件条目数（无原型 → 0）。 */
    public static int typeCount(final int itemIndex) {
        if (itemIndex < 0) {
            return 0;
        }
        int pos = STARTS[itemIndex] + 1; // 跳过 flags
        return varIntAt(pos);
    }

    /** 遍历该物品的原型组件 id（升序 = 生成记录顺序）。 */
    public static void forEachType(final int itemIndex,
            final java.util.function.IntConsumer consumer) {
        if (itemIndex < 0) {
            return;
        }
        int pos = STARTS[itemIndex] + 1;
        final int count = varIntAt(pos);
        pos = varIntEnd(pos);
        for (int i = 0; i < count; ++i) {
            final int typeId = BLOB[pos] & 0xFF;
            final int kind = BLOB[pos + 1] & 0xFF;
            consumer.accept(typeId);
            pos = payloadEnd(kind, pos + 2);
        }
    }

    /** 原型是否含该组件（存在性 = 真值；与值是否已实现无关）。 */
    public static boolean has(final int itemIndex, final int typeId) {
        return findEntry(itemIndex, typeId) >= 0;
    }

    /**
     * 原型该组件的值对象；组件不存在返回 {@code null}。
     *
     * @throws UnsupportedOperationException 组件存在但本运行时未实现其值对象
     *         （消息点名组件 key，绝不返回半对结果）
     */
    public static Object value(final int itemIndex, final int typeId) {
        final int entry = findEntry(itemIndex, typeId);
        if (entry < 0) {
            return null;
        }
        if (typeId == ItemComponentCodec.CHARGED_PROJECTILES) return ChargedShots.EMPTY;
        if (typeId == ItemComponentCodec.CONTAINER) return ContainerContents.EMPTY;
        if (typeId == ItemComponentCodec.POTION_CONTENTS) return BasePotionContents.EMPTY;
        if (typeId == ItemComponentCodec.WRITABLE_BOOK_CONTENT) return BookContents.EMPTY_DRAFT;
        if (typeId == ItemComponentCodec.WRITTEN_BOOK_CONTENT) return BookContents.EMPTY_SIGNED;
        if (typeId == ItemComponentCodec.FIREWORKS) return RocketFlight.DEFAULT;
        if (typeId == ItemComponentCodec.SUSPICIOUS_STEW_EFFECTS) return StewEffects.EMPTY;
        final int kind = BLOB[entry + 1] & 0xFF;
        final int payload = entry + 2;
        switch (kind) {
            case KIND_NONE:
                throw unimplemented(typeId);
            case KIND_INT:
                return Integer.valueOf(varIntAt(payload));
            case KIND_FLOAT:
                return Float.valueOf(Float.intBitsToFloat(int32At(payload)));
            case KIND_BOOL:
                return Boolean.valueOf(BLOB[payload] != 0);
            case KIND_RARITY:
                return ComponentValueImpls.rarityOf(BLOB[payload] & 0xFF);
            case KIND_ITEM_NAME: {
                final int flags = BLOB[STARTS[itemIndex]] & 0xFF;
                final String prefix = ((flags & 1) != 0 ? "block." : "item.")
                        + "minecraft.";
                return Component.translatable(prefix + ITEM_PATHS[itemIndex]);
            }
            case KIND_ITEM_MODEL:
                return Key.key("minecraft", ITEM_PATHS[itemIndex]);
            case KIND_KEY: {
                final int poolIndex = varIntAt(payload);
                return keyOf(STRING_POOL[poolIndex]);
            }
            case KIND_FOOD: {
                final int nutrition = varIntAt(payload);
                final int satPos = varIntEnd(payload);
                final float saturation = Float.intBitsToFloat(int32At(satPos));
                final boolean always = BLOB[satPos + 4] != 0;
                return new ComponentValueImpls.FoodImpl(nutrition, saturation, always);
            }
            case KIND_EMPTY_LORE:
                return ComponentValueImpls.EMPTY_LORE;
            case KIND_EMPTY_ENCHANTMENTS:
                return ComponentValueImpls.EMPTY_ENCHANTMENTS;
            case KIND_EMPTY_TOOLTIP_DISPLAY:
                return ComponentValueImpls.EMPTY_TOOLTIP_DISPLAY;
            case KIND_USE_EFFECTS:
                return new ComponentValueImpls.UseEffectsImpl(
                        BLOB[payload] != 0, BLOB[payload + 1] != 0,
                        Float.intBitsToFloat(int32At(payload + 2)));
            case KIND_SWING_ANIMATION: {
                final int animation = BLOB[payload] & 0xFF;
                final int duration = varIntAt(payload + 1);
                return new ComponentValueImpls.SwingAnimationImpl(
                        swingAnimationOf(animation), duration);
            }
            case KIND_ENCHANTABLE:
                return new ComponentValueImpls.EnchantableImpl(varIntAt(payload));
            case KIND_MAP_COLOR:
                return new ComponentValueImpls.MapColorImpl(varIntAt(payload));
            case KIND_OMINOUS_AMPLIFIER:
                return new ComponentValueImpls.OminousAmplifierImpl(varIntAt(payload));
            default:
                throw new IllegalStateException("未知组件值种类 " + kind
                        + "（生成物与运行期不同步）：typeId=" + typeId);
        }
    }

    /** 该组件是否存在且值对象已实现（诊断/消息用）。 */
    public static boolean isImplemented(final int itemIndex, final int typeId) {
        final int entry = findEntry(itemIndex, typeId);
        return entry >= 0 && (typeId == ItemComponentCodec.CONTAINER
                || typeId == ItemComponentCodec.CHARGED_PROJECTILES || typeId == ItemComponentCodec.POTION_CONTENTS
                || typeId == ItemComponentCodec.WRITABLE_BOOK_CONTENT
                || typeId == ItemComponentCodec.WRITTEN_BOOK_CONTENT
                || typeId == ItemComponentCodec.FIREWORKS
                || typeId == ItemComponentCodec.SUSPICIOUS_STEW_EFFECTS || (BLOB[entry + 1] & 0xFF) != KIND_NONE);
    }

    /** 组件 key（诊断/消息用）；类型表里没有返回 {@code "unknown@"+id}。 */
    public static String keyOf(final int typeId) {
        final DataComponentType type = DataComponentTypes.byId(typeId);
        return type == null ? "unknown@" + typeId : type.getKey().getKey();
    }

    /**
     * 物品原型的 {@code max_damage}（= Paper {@code Material#getMaxDurability} 真源）。
     *
     * @return 最大耐久；该物品没有 max_damage 组件（不可损坏）返回 -1
     */
    public static int maxDamage(final Material material) {
        final int item = indexOf(material);
        if (item < 0) {
            return -1;
        }
        final Object value = value(item, 2);
        return value == null ? -1 : (Integer) value;
    }

    /**
     * 物品原型的 {@code max_stack_size}。
     *
     * @return 最大堆叠数；无原型返回 -1（调用方回退原版兜底）
     */
    public static int maxStackSize(final Material material) {
        final int item = indexOf(material);
        if (item < 0) {
            return -1;
        }
        final Object value = value(item, 1);
        return value == null ? -1 : (Integer) value;
    }

    // ------------------------------------------------------------------
    //  记录扫描 / 基础解码
    // ------------------------------------------------------------------

    /** 找到该物品该组件的条目起点（指向 typeId 字节）；不存在 -1。 */
    private static int findEntry(final int itemIndex, final int typeId) {
        if (itemIndex < 0) {
            return -1;
        }
        int pos = STARTS[itemIndex] + 1;
        final int count = varIntAt(pos);
        pos = varIntEnd(pos);
        for (int i = 0; i < count; ++i) {
            final int actualType = BLOB[pos] & 0xFF;
            final int kind = BLOB[pos + 1] & 0xFF;
            if (actualType == typeId) {
                return pos;
            }
            pos = payloadEnd(kind, pos + 2);
        }
        return -1;
    }

    private static int payloadEnd(final int kind, final int payload) {
        switch (kind) {
            case KIND_INT:
            case KIND_ENCHANTABLE:
            case KIND_MAP_COLOR:
            case KIND_OMINOUS_AMPLIFIER:
            case KIND_KEY:
                return varIntEnd(payload);
            case KIND_FLOAT:
                return payload + 4;
            case KIND_BOOL:
            case KIND_RARITY:
            case KIND_ITEM_NAME:
            case KIND_ITEM_MODEL:
            case KIND_EMPTY_LORE:
            case KIND_EMPTY_ENCHANTMENTS:
            case KIND_EMPTY_TOOLTIP_DISPLAY:
                return payload + ((kind == KIND_BOOL || kind == KIND_RARITY) ? 1 : 0);
            case KIND_FOOD:
                return varIntEnd(payload) + 5;
            case KIND_USE_EFFECTS:
                return payload + 6;
            case KIND_SWING_ANIMATION:
                return varIntEnd(payload + 1);
            case KIND_NONE:
                return payload;
            default:
                throw new IllegalStateException("未知组件值种类 " + kind);
        }
    }

    private static int varIntAt(final int pos) {
        int value = 0;
        int shift = 0;
        int at = pos;
        while (true) {
            final int b = BLOB[at] & 0xFF;
            value |= (b & 0x7F) << shift;
            if ((b & 0x80) == 0) {
                return value;
            }
            shift += 7;
            at++;
            if (shift > 35) {
                throw new IllegalStateException("VarInt 过长 @" + pos);
            }
        }
    }

    private static int varIntEnd(final int pos) {
        int at = pos;
        while ((BLOB[at] & 0x80) != 0) {
            at++;
            if (at - pos > 5) {
                throw new IllegalStateException("VarInt 过长 @" + pos);
            }
        }
        return at + 1;
    }

    private static int int32At(final int pos) {
        return ((BLOB[pos] & 0xFF) << 24) | ((BLOB[pos + 1] & 0xFF) << 16)
                | ((BLOB[pos + 2] & 0xFF) << 8) | (BLOB[pos + 3] & 0xFF);
    }

    private static Key keyOf(final String namespaced) {
        final int colon = namespaced.indexOf(':');
        if (colon < 0) {
            throw new IllegalStateException("字符串池不是 namespaced key: " + namespaced);
        }
        return Key.key(namespaced.substring(0, colon), namespaced.substring(colon + 1));
    }

    private static SwingAnimation.Animation swingAnimationOf(
            final int ordinal) {
        switch (ordinal) {
            case 0:
                return SwingAnimation.Animation.NONE;
            case 1:
                return SwingAnimation.Animation.WHACK;
            case 2:
                return SwingAnimation.Animation.STAB;
            default:
                throw new IllegalStateException("swing_animation ordinal 非法: " + ordinal);
        }
    }

    private static UnsupportedOperationException unimplemented(final int typeId) {
        return new UnsupportedOperationException(
                "not implemented: 原型默认组件 minecraft:" + keyOf(typeId)
                        + " 的值对象（NMS 导出数据存在，但本运行时没有对应的 paper-api"
                        + " 值实现；hasData/getDataTypes 仍为真实值）");
    }

    /** 组件类型常量（ItemStack 提示消息用）。 */
    static DataComponentType typeOf(final int typeId) {
        return DataComponentTypes.byId(typeId);
    }

    /** {@link ItemRarity} 诊断名字（测试/自检用）。 */
    static String rarityName(final ItemRarity rarity) {
        return rarity == null ? "null" : rarity.name();
    }
}
