// ============================================================================
//  org.bukkit.Rotation —— 手写真实实现（skip-runtime 白名单）
//
//  公开签名 / 枚举常量顺序与 paper-api 完全一致；实现逐方法对照 paper-api 字节码
//  （8 方向循环表：顺时针 = ordinal+1 & 7，逆时针 = ordinal-1 & 7）。
// ============================================================================
package org.bukkit;

/**
 * 8 方向旋转——<b>真实实现</b>（生成壳 2 个方法全部 UOE）。
 *
 * <p>纯固定枚举语义：{@link #rotateClockwise()} 取下一方向（模 8），
 * {@link #rotateCounterClockwise()} 取上一方向（模 8）。映射表由枚举常量序构成。
 */
public enum Rotation {
    NONE,
    CLOCKWISE_45,
    CLOCKWISE,
    CLOCKWISE_135,
    FLIPPED,
    FLIPPED_45,
    COUNTER_CLOCKWISE,
    COUNTER_CLOCKWISE_45;

    private static final Rotation[] rotations = values();

    public Rotation rotateClockwise() {
        return rotations[(ordinal() + 1) & 7];
    }

    public Rotation rotateCounterClockwise() {
        return rotations[(ordinal() - 1) & 7];
    }
}
