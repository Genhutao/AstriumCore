package org.apache.logging.log4j.core.filter;

import org.apache.logging.log4j.core.Filter;

/**
 * 第 100 轮：log4j-core MarkerFilter 最小兼容面（见 {@link Filter}）。
 * 仅保留模组静态构造/相等比较所需字段；真实日志过滤不会挂载到 LoggerContext。
 */
public class MarkerFilter extends Filter {
    private final String marker;
    private final Filter.Result onMatch;
    private final Filter.Result onMismatch;

    private MarkerFilter(final String marker, final Filter.Result onMatch,
                         final Filter.Result onMismatch) {
        this.marker = marker;
        this.onMatch = onMatch;
        this.onMismatch = onMismatch;
    }

    public static MarkerFilter createFilter(final String marker, final Filter.Result onMatch,
                                            final Filter.Result onMismatch) {
        return new MarkerFilter(marker, onMatch, onMismatch);
    }

    public String getMarker() {
        return marker;
    }

    public Filter.Result getOnMatch() {
        return onMatch;
    }

    public Filter.Result getOnMismatch() {
        return onMismatch;
    }

    @Override
    public boolean equals(final Object other) {
        if (this == other) {
            return true;
        }
        if (!(other instanceof MarkerFilter)) {
            return false;
        }
        final MarkerFilter that = (MarkerFilter) other;
        return java.util.Objects.equals(marker, that.marker)
                && onMatch == that.onMatch && onMismatch == that.onMismatch;
    }

    @Override
    public int hashCode() {
        return java.util.Objects.hash(marker, onMatch, onMismatch);
    }

    @Override
    public String toString() {
        return "MarkerFilter[marker=" + marker + ", onMatch=" + onMatch + ", onMismatch="
                + onMismatch + "]";
    }
}
