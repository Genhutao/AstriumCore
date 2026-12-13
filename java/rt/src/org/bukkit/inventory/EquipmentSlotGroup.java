// ============================================================================
//  org.bukkit.inventory.EquipmentSlotGroup —— 手写真实实现（skip-runtime 白名单）
//
//  公开签名 / 常量与 paper-api 完全一致（11 个静态组 + test/toString/getExample/
//  getByName）；实现逐方法对照 paper-api 字节码（组谓词 + 示例槽位）。
//  纯固定语义，无运行期数据依赖。
// ============================================================================
package org.bukkit.inventory;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.function.Predicate;

/**
 * 装备槽位组——<b>真实实现</b>（生成壳 6 个方法全部 UOE，11 个静态常量全为 null）。
 *
 * <p>组语义 = paper-api 的固定谓词表：any=全部；mainhand/offhand/hand；feet/legs/chest/
 * head/body/saddle 单槽；armor = head+chest+legs+feet+body。
 * <p>{@link #getExample()} 返回该组的代表槽位（供旧 API 反查）；{@link #getByName(String)}
 * 按小写名查表（null 名非法）。
 */
public final class EquipmentSlotGroup implements Predicate<EquipmentSlot> {

    private static final Map<String, EquipmentSlotGroup> BY_NAME = new HashMap<>();

    public static final EquipmentSlotGroup ANY = get("any", slot -> true, EquipmentSlot.HAND);
    public static final EquipmentSlotGroup MAINHAND = get("mainhand", EquipmentSlot.HAND);
    public static final EquipmentSlotGroup OFFHAND = get("offhand", EquipmentSlot.OFF_HAND);
    public static final EquipmentSlotGroup HAND = get("hand",
            slot -> slot == EquipmentSlot.HAND || slot == EquipmentSlot.OFF_HAND, EquipmentSlot.HAND);
    public static final EquipmentSlotGroup FEET = get("feet", EquipmentSlot.FEET);
    public static final EquipmentSlotGroup LEGS = get("legs", EquipmentSlot.LEGS);
    public static final EquipmentSlotGroup CHEST = get("chest", EquipmentSlot.CHEST);
    public static final EquipmentSlotGroup HEAD = get("head", EquipmentSlot.HEAD);
    public static final EquipmentSlotGroup ARMOR = get("armor",
            slot -> slot == EquipmentSlot.FEET || slot == EquipmentSlot.LEGS
                    || slot == EquipmentSlot.CHEST || slot == EquipmentSlot.HEAD
                    || slot == EquipmentSlot.BODY,
            EquipmentSlot.CHEST);
    public static final EquipmentSlotGroup BODY = get("body", EquipmentSlot.BODY);
    public static final EquipmentSlotGroup SADDLE = get("saddle", EquipmentSlot.SADDLE);

    private final String key;
    private final Predicate<EquipmentSlot> predicate;
    private final EquipmentSlot example;

    private EquipmentSlotGroup(final String key, final Predicate<EquipmentSlot> predicate,
                               final EquipmentSlot example) {
        this.key = key;
        this.predicate = predicate;
        this.example = example;
        BY_NAME.put(key, this);
    }

    @Override
    public boolean test(final EquipmentSlot slot) {
        return predicate.test(slot);
    }

    @Override
    public String toString() {
        return key;
    }

    public EquipmentSlot getExample() {
        return example;
    }

    public static EquipmentSlotGroup getByName(final String group) {
        com.google.common.base.Preconditions.checkArgument(group != null, "Name cannot be null");
        return BY_NAME.get(group.toLowerCase(Locale.ROOT));
    }

    private static EquipmentSlotGroup get(final String key, final EquipmentSlot example) {
        return get(key, slot -> slot == example, example);
    }

    private static EquipmentSlotGroup get(final String key,
                                          final Predicate<EquipmentSlot> predicate,
                                          final EquipmentSlot example) {
        return new EquipmentSlotGroup(key, predicate, example);
    }
}
