package org.bukkit;

import java.time.Duration;
import java.util.concurrent.TimeUnit;

/**
 * 世界边界（手写真实接口，替代 {@code tools/codegen/gen-api} 生成壳）。
 *
 * <p>契约来源：Paper API 1.21.11 的 {@code org.bukkit.WorldBorder}（逐方法一致）。
 * 生成壳把默认方法全部写成 {@code throw UnsupportedOperationException("stub")}，且
 * 实现类缺失 —— 本接口的默认方法按 Paper {@code WorldBorder.java} 的同一算法
 * （1 tick = 50 ms，{@link #getWarningTime()} / {@link #setWarningTime(int)} 是
 * <b>秒</b>与 <b>tick</b> 的换算）用 {@link Duration} 实现，唯一实现类是
 * {@code com.mcchajian.rt.bukkit.McWorldBorder}（真实状态 + 774 边界包下发）。
 *
 * <p>语义边界：本接口 = Bukkit 的「世界边界视图」。边界的权威状态在
 * {@code McWorldBorder}（Java 侧真实字段），每次写操作按 vanilla
 * {@code BorderChangeListener} 的同一语义广播对应 clientbound 包
 * （{@code InitializeBorder}/{@code SetBorderCenter}/{@code SetBorderSize}/
 * {@code SetBorderLerpSize}/{@code SetBorderWarningDelay}/
 * {@code SetBorderWarningDistance}），因此客户端渲染的边界与
 * {@code getSize()/getCenter()} 读到的值是同一份状态。
 */
public interface WorldBorder {

    /** 边界所属世界（真实 {@code McWorld} 句柄；不是新建对象）。 */
    World getWorld();

    /** 恢复为 vanilla 默认边界设置（{@code WorldBorder.Settings.DEFAULT}）并全量同步客户端。 */
    void reset();

    /** 当前边界边长（块）。lerp 期间返回<b>当前</b>插值边长（与 vanilla {@code getSize()} 同义）。 */
    double getSize();

    /** 立即把边长设为 {@code size}（发送 {@code Set Border Size(0x58)}）。 */
    void setSize(double size);

    /**
     * 在 {@code ticks} 个 tick 内把边长从当前值线性变化到 {@code size}
     * （发送 {@code Set Border Lerp Size(0x57)}）。
     *
     * @param size  目标边长（1.0 .. {@link #getMaxSize()}）
     * @param ticks 持续时间（0 = 立即设置，同 {@link #setSize(double)}）
     */
    void changeSize(double size, long ticks);

    /**
     * Paper 重载：{@code seconds} 为持续<b>秒</b>数（内部换算 tick 后委托
     * {@link #changeSize(double, long)}）。边长先按 {@code [1, getMaxSize()]} 夹取。
     */
    default void setSize(final double size, final long seconds) {
        changeSize(Math.clamp(size, 1.0d, getMaxSize()), seconds * 20L);
    }

    /**
     * Paper 重载：按 {@link TimeUnit} 指定的持续时间换算 tick（1 tick = 50 ms，
     * 与 Paper {@code io.papermc.paper.util.Tick#fromDuration} 同为
     * {@code floorDiv(duration.toMillis(), 50)}）。
     */
    default void setSize(final double size, final TimeUnit unit, final long duration) {
        if (unit == null) {
            throw new IllegalArgumentException("TimeUnit cannot be null.");
        }
        changeSize(size, (long) Math.toIntExact(
                Math.floorDiv(Duration.of(duration, unit.toChronoUnit()).toMillis(), 50L)));
    }

    /** 边界中心（{@code y} 固定为 0，与 CraftWorldBorder 同口径）。 */
    Location getCenter();

    /** 设置边界中心（发送 {@code Set Border Center(0x56)}）。 */
    void setCenter(double x, double z);

    /** 设置边界中心（取 {@code location} 的 x/z，忽略 y）。 */
    void setCenter(Location location);

    /** 边界外伤害缓冲（vanilla {@code getSafeZone()}，单位块）。不参与客户端包（服务端规则）。 */
    double getDamageBuffer();

    /** 设置边界外伤害缓冲（vanilla {@code setSafeZone}）。 */
    void setDamageBuffer(double blocks);

    /** 每超出一块的伤害（vanilla {@code getDamagePerBlock()}）。不参与客户端包。 */
    double getDamageAmount();

    /** 设置每超出一块的伤害（vanilla {@code setDamagePerBlock}）。 */
    void setDamageAmount(double damage);

    /** 警告剩余时间（秒，{@code getWarningTimeTicks()/20}，与 Paper 默认方法同义）。 */
    default int getWarningTime() {
        return (int) Duration.ofMillis(getWarningTimeTicks() * 50L).toSeconds();
    }

    /** 设置警告剩余时间（秒，负数抛 IllegalArgumentException，与 Paper 同文案）。 */
    default void setWarningTime(final int seconds) {
        if (seconds < 0) {
            throw new IllegalArgumentException("seconds cannot be lower than 0");
        }
        setWarningTimeTicks(Math.toIntExact(seconds * 20L));
    }

    /** 警告剩余时间（tick，vanilla {@code getWarningTime()}）。 */
    int getWarningTimeTicks();

    /** 设置警告剩余时间（tick，发送 {@code Set Border Warning Delay(0x59)}）。负数抛 IllegalArgumentException。 */
    void setWarningTimeTicks(int ticks);

    /** 警告距离（块，vanilla {@code getWarningBlocks()}）。 */
    int getWarningDistance();

    /** 设置警告距离（块，发送 {@code Set Border Warning Distance(0x5A)}）。 */
    void setWarningDistance(int blocks);

    /** 该位置是否在边界内（vanilla {@code isWithinBounds(BlockPos.containing(loc))} 语义）。 */
    boolean isInside(Location location);

    /** 最大可设置边长（Paper/Craft：{@code 5.9999968E7}）。 */
    double getMaxSize();

    /** 最大可设置中心坐标（Craft：{@code 2.9999984E7}）。 */
    double getMaxCenterCoordinate();
}
