package org.bukkit.event.block;

/**
 * 方块交互动作（真实 Paper API {@code org.bukkit.event.block.Action}，
 * {@code javap} 常量逐字一致：{@code LEFT_CLICK_BLOCK / RIGHT_CLICK_BLOCK /
 * LEFT_CLICK_AIR / RIGHT_CLICK_AIR / PHYSICAL}）。
 *
 * <p>生成壳把这 5 个常量生成了，但 {@link #isLeftClick()} / {@link #isRightClick()}
 * 是 athrow 桩。本手写类按真实 Bukkit 语义实现：
 * <ul>
 *   <li>{@code isLeftClick()}：{@code LEFT_CLICK_BLOCK} 或 {@code LEFT_CLICK_AIR}；</li>
 *   <li>{@code isRightClick()}：{@code RIGHT_CLICK_BLOCK} 或 {@code RIGHT_CLICK_AIR}；</li>
 *   <li>{@code PHYSICAL} 两者皆 false。</li>
 * </ul>
 */
public enum Action {
    LEFT_CLICK_BLOCK,
    RIGHT_CLICK_BLOCK,
    LEFT_CLICK_AIR,
    RIGHT_CLICK_AIR,
    PHYSICAL;

    /** 是否为左键点击（block 或 air）。 */
    public boolean isLeftClick() {
        return this == LEFT_CLICK_BLOCK || this == LEFT_CLICK_AIR;
    }

    /** 是否为右键点击（block 或 air）。 */
    public boolean isRightClick() {
        return this == RIGHT_CLICK_BLOCK || this == RIGHT_CLICK_AIR;
    }
}
