package net.minecraftforge.eventbus.api;

/**
 * 所有 Forge 事件的基类（按 FML/EventBus 6 语义手搓的最小实现）。
 *
 * <p>语义对齐真实 Forge：{@link #isCancelable()} 默认 false，此时调用
 * {@link #setCanceled(boolean)} 抛 {@link UnsupportedOperationException}；
 * {@link #hasResult()} 默认 false，此时取/设 result 抛异常。子类按需覆写。</p>
 */
public class Event {

    /** 事件三态返回值。 */
    public enum Result {
        DENY,
        DEFAULT,
        ALLOW
    }

    /** 分阶段派发标记（真实 FML 并行事件用；本实现只在事件对象上保留该字段）。 */
    public enum Phase {
        ANY,
        BEFORE,
        AFTER
    }

    private Result result = Result.DEFAULT;
    private Phase phase = Phase.ANY;
    private boolean canceled;

    public Event() {
    }

    public boolean isCancelable() {
        return false;
    }

    public boolean isCanceled() {
        return canceled;
    }

    public void setCanceled(final boolean cancel) {
        if (!isCancelable()) {
            throw new UnsupportedOperationException(
                    "Attempted to cancel an event that is not cancelable: " + getClass().getName());
        }
        this.canceled = cancel;
    }

    public boolean hasResult() {
        return false;
    }

    public Result getResult() {
        if (!hasResult()) {
            throw new UnsupportedOperationException(
                    "Attempted to get result from an event without result: " + getClass().getName());
        }
        return result;
    }

    public void setResult(final Result result) {
        if (!hasResult()) {
            throw new UnsupportedOperationException(
                    "Attempted to set result on an event without result: " + getClass().getName());
        }
        this.result = result;
    }

    public Phase getPhase() {
        return phase;
    }

    public void setPhase(final Phase phase) {
        this.phase = phase;
    }
}
