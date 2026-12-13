package net.minecraftforge.eventbus.api;

/**
 * 带泛型负载类型的事件基类（Forge 侧最小实现）。
 *
 * @param <T> 负载类型（真实 Forge 用反射推断；本实现的子类显式传 Class）
 */
public abstract class GenericEvent<T> extends Event {

    private final Class<T> type;

    protected GenericEvent(final Class<T> type) {
        this.type = type;
    }

    public Class<T> getGenericType() {
        return type;
    }
}
