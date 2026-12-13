package com.mcchajian.rt.event;

/**
 * 事件基类（契约：{@code docs/contracts/events-v2.md} §3）。
 *
 * <p>所有事件都携带一个可变的 {@link #cancelled} 标志：监听器可将其置 {@code true}，
 * 表示"这次事件所描述的世界变更应被撤销"。事件的语义由具体子类与监听器约定，
 * {@link EventBus} 只负责同步派发并读回该标志。
 */
public abstract class Event {

    /** 监听器可将其置为 {@code true} 以表示取消（例如取消一次方块写并回写前值）。 */
    public boolean cancelled;
}
