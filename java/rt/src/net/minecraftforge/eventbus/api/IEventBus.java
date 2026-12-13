package net.minecraftforge.eventbus.api;

import java.util.function.Consumer;

/**
 * Forge 事件总线接口（手搓最小 API 面；方法签名对齐 EventBus 6）。
 *
 * <p>实现见 {@link net.minecraftforge.eventbus.EventBus}；未覆盖的方法在本实现里明确抛
 * {@link UnsupportedOperationException} 并把"缺什么"写进 message，不返回假值。</p>
 */
public interface IEventBus {

    void register(Object target);

    void unregister(Object target);

    <T extends Event> void addListener(Consumer<T> consumer);

    <T extends Event> void addListener(EventPriority priority, Consumer<T> consumer);

    <T extends Event> void addListener(EventPriority priority, boolean receiveCancelled, Consumer<T> consumer);

    <T extends Event> void addListener(Class<T> eventType, Consumer<T> consumer);

    <T extends Event> void addListener(EventPriority priority, Class<T> eventType, Consumer<T> consumer);

    <T extends Event> void addListener(EventPriority priority, boolean receiveCancelled, Class<T> eventType,
                                       Consumer<T> consumer);

    <T extends GenericEvent<? extends E>, E> void addGenericListener(Class<E> genericClass, Consumer<T> consumer);

    <T extends Event> T post(T event);

    <T extends Event> T post(EventPriority phase, T event);
}
