package net.neoforged.bus.api;

/**
 * 带泛型负载类型的事件基类（NeoForge 侧最小实现）。
 *
 * @param <T> 负载类型
 */
public class GenericEvent<T> extends Event {

    private final Class<T> type;

    protected GenericEvent(final Class<T> type) {
        this.type = type;
    }

    public Class<T> getGenericType() {
        return type;
    }
}
