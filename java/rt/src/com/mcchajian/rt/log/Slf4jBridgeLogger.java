package com.mcchajian.rt.log;

import java.io.PrintStream;

import org.slf4j.Marker;
import org.slf4j.event.Level;
import org.slf4j.helpers.AbstractLogger;
import org.slf4j.helpers.MessageFormatter;

/**
 * 第 132 轮：SLF4J 2.x Logger 实现（extends {@link AbstractLogger}）。
 *
 * <p>error/warn/info 始终输出；debug/trace 仅在 {@code MCCHAJIAN_SLF4J_DEBUG} 设置时输出。
 * 每行形如 {@code [mod-log] ERROR <logger> - <message>}；带 Throwable 时打印完整栈
 * （这使模组内部 catch 后仅写日志的异常可见，是定位 shadow/store 缺口的关键证据）。
 */
final class Slf4jBridgeLogger extends AbstractLogger {

    private static final long serialVersionUID = 1L;
    private static final boolean DEBUG_ON = System.getenv("MCCHAJIAN_SLF4J_DEBUG") != null;

    Slf4jBridgeLogger(final String name) {
        this.name = name;
    }

    @Override
    public boolean isTraceEnabled() {
        return DEBUG_ON;
    }

    @Override
    public boolean isDebugEnabled() {
        return DEBUG_ON;
    }

    @Override
    public boolean isInfoEnabled() {
        return true;
    }

    @Override
    public boolean isWarnEnabled() {
        return true;
    }

    @Override
    public boolean isErrorEnabled() {
        return true;
    }

    @Override
    public boolean isTraceEnabled(final Marker marker) {
        return isTraceEnabled();
    }

    @Override
    public boolean isDebugEnabled(final Marker marker) {
        return isDebugEnabled();
    }

    @Override
    public boolean isInfoEnabled(final Marker marker) {
        return true;
    }

    @Override
    public boolean isWarnEnabled(final Marker marker) {
        return true;
    }

    @Override
    public boolean isErrorEnabled(final Marker marker) {
        return true;
    }

    @Override
    protected String getFullyQualifiedCallerName() {
        return null;
    }

    @Override
    protected void handleNormalizedLoggingCall(final Level level, final Marker marker,
            final String messagePattern, final Object[] arguments, final Throwable throwable) {
        String message;
        try {
            message = arguments == null || arguments.length == 0
                    ? String.valueOf(messagePattern)
                    : MessageFormatter.basicArrayFormat(messagePattern, arguments);
        } catch (final Throwable t) {
            // 格式化失败（非法 {} 模式等）不丢日志：原样输出模式与参数。
            message = String.valueOf(messagePattern);
        }
        final PrintStream out = System.out;
        synchronized (out) {
            out.println("[mod-log] " + level + " " + name + " - " + message);
            if (throwable != null) {
                throwable.printStackTrace(out);
            }
            out.flush();
        }
    }
}
