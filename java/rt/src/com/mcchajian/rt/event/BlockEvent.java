package com.mcchajian.rt.event;

/**
 * 方块变更事件（{@code EV_BLOCK}，type=2）：宿主提交覆盖层时每实际应用一条记录推一条。
 *
 * <p>字段对应 {@code events-v2.md} §2 的记录协议：
 * {@code a=index}，{@code b=新 state}，{@code reserved=应用前旧 state}。
 * 其中 {@code index = x | (z << 6) | (y << 12)}，各轴 6 位（64×64×64）。
 */
public final class BlockEvent extends Event {

    /** 方块线性索引：{@code x | (z<<6) | (y<<12)}。 */
    public int index;
    /** 轴坐标（由 index 反解）。 */
    public int x;
    /** 轴坐标（由 index 反解）。 */
    public int y;
    /** 轴坐标（由 index 反解）。 */
    public int z;
    /** 本次写入的新 state。 */
    public int state;
    /** 应用前的旧 state（来自事件记录 reserved 字段）。 */
    public int prevState;
}
