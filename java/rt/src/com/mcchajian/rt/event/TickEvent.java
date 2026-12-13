package com.mcchajian.rt.event;

/**
 * 节拍事件（{@code EV_TICK}，type=1）：每个宿主 tick 一条。
 *
 * <p>字段对应 {@code events-v2.md} §2 的记录协议：{@code a=tick}，{@code b=世界哈希低 64}。
 */
public final class TickEvent extends Event {

    /** 宿主 tick 序号（0 起）。 */
    public long tick;
}
