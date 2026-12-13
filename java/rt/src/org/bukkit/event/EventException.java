package org.bukkit.event;

/**
 * 事件执行异常（真实 Paper API {@code EventException}，构造器签名逐字来自
 * {@code javap}：{@code (Throwable)} / {@code ()} / {@code (Throwable, String)} /
 * {@code (String)}）。
 *
 * <p>生成壳只有 {@code EventException()}（且是 athrow 桩）与假 {@code getCause()}，
 * {@link org.bukkit.plugin.RegisteredListener#callEvent(Event)} 需要它才能把监听器
 * 抛出的异常带回插件管理器（计入 {@code exceptions}）。本类为手写真实实现。
 */
public class EventException extends Exception {

    private static final long serialVersionUID = 3532808232324183999L;

    public EventException(final Throwable cause) {
        super(cause);
    }

    public EventException() {
        super();
    }

    public EventException(final Throwable cause, final String message) {
        super(message, cause);
    }

    public EventException(final String message) {
        super(message);
    }

    @Override
    public Throwable getCause() {
        return super.getCause();
    }
}
