package net.neoforged.bus.api;

/**
 * 所有 NeoForge 事件的基类（按 NeoForge Bus 8 语义手搓的最小实现）。
 *
 * <p>与新 Bus 一致：取消能力通过 {@link ICancellableEvent} 表达，基类本身只有取消状态；
 * 三态返回（Result）由各事件自己声明。</p>
 */
public abstract class Event {

    boolean isCanceled;

    protected Event() {
    }
}
