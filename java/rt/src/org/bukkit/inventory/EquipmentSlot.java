// ============================================================================
//  org.bukkit.inventory.EquipmentSlot —— 手写真实实现（skip-runtime 白名单）
//
//  公开签名 / 枚举常量顺序与 paper-api 完全一致（8 常量 + getGroup/isHand/
//  getOppositeHand/isArmor）；实现逐方法对照 paper-api 字节码。
//  组引用用 Supplier 延迟解析（与 paper-api 同做法，避免 EquipmentSlot /
//  EquipmentSlotGroup 两类的静态初始化互相触发）。
// ============================================================================
package org.bukkit.inventory;

import java.util.function.Supplier;

/**
 * 装备槽位——<b>真实实现</b>（生成壳 4 个方法全部 UOE）。
 *
 * <p>{@link #getGroup()} 返回单槽组（HAND→MAINHAND 等）；{@link #isHand()} 手部；
 * {@link #isArmor()} 头/胸/腿/脚/身；{@link #getOppositeHand()} 仅手部有定义，
 * 其它槽位抛 {@link IllegalArgumentException}（与 paper-api 文案一致）。
 */
public enum EquipmentSlot {
    HAND(() -> EquipmentSlotGroup.MAINHAND),
    OFF_HAND(() -> EquipmentSlotGroup.OFFHAND),
    FEET(() -> EquipmentSlotGroup.FEET),
    LEGS(() -> EquipmentSlotGroup.LEGS),
    CHEST(() -> EquipmentSlotGroup.CHEST),
    HEAD(() -> EquipmentSlotGroup.HEAD),
    BODY(() -> EquipmentSlotGroup.BODY),
    SADDLE(() -> EquipmentSlotGroup.SADDLE);

    private final Supplier<EquipmentSlotGroup> group;

    EquipmentSlot(final Supplier<EquipmentSlotGroup> group) {
        this.group = group;
    }

    public EquipmentSlotGroup getGroup() {
        return group.get();
    }

    public boolean isHand() {
        return this == HAND || this == OFF_HAND;
    }

    public EquipmentSlot getOppositeHand() {
        switch (this) {
            case HAND:
                return OFF_HAND;
            case OFF_HAND:
                return HAND;
            default:
                throw new IllegalArgumentException(
                        "Unable to determine an opposite hand for equipment slot: " + name());
        }
    }

    public boolean isArmor() {
        return this == HEAD || this == CHEST || this == LEGS || this == FEET || this == BODY;
    }
}
