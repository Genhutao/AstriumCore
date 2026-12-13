package net.minecraftforge.eventbus;

import java.lang.annotation.Annotation;
import java.util.function.Consumer;

import com.mcchajian.rt.mod.forge.EventBusCore;

import net.minecraftforge.eventbus.api.Event;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.eventbus.api.GenericEvent;
import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.eventbus.api.SubscribeEvent;

/**
 * Forge 事件总线实现（手搓，基于 {@link EventBusCore}）。
 *
 * <p>与真实 EventBus 6 的差异仅在于：{@code addGenericListener} 与按阶段
 * {@code post(EventPriority, Event)} 未覆盖，调用时明确抛
 * {@link UnsupportedOperationException}。</p>
 */
public class EventBus implements IEventBus {

    private static final EventBusCore.Policy POLICY = new EventBusCore.Policy() {
        @Override
        public Class<? extends Annotation> subscribeAnnotation() {
            return SubscribeEvent.class;
        }

        @Override
        public int priorityOf(final Annotation annotation) {
            return ((SubscribeEvent) annotation).priority().ordinal();
        }

        @Override
        public boolean receiveCancelledOf(final Annotation annotation) {
            return ((SubscribeEvent) annotation).receiveCancelled();
        }

        @Override
        public boolean isCancelled(final Object event) {
            return event instanceof Event && ((Event) event).isCanceled();
        }
    };

    private final EventBusCore core;

    public EventBus() {
        this("forge-bus");
    }

    public EventBus(final String name) {
        this.core = new EventBusCore(name, Event.class, POLICY);
    }

    @Override
    public void register(final Object target) {
        core.register(target);
    }

    @Override
    public void unregister(final Object target) {
        core.unregister(target);
    }

    @Override
    public <T extends Event> T post(final T event) {
        core.post(event);
        return event;
    }

    @Override
    public <T extends Event> T post(final EventPriority phase, final T event) {
        throw new UnsupportedOperationException("未实现 IEventBus.post(EventPriority, Event) 按阶段派发："
                + "本实现只有单一阶段（phase=" + phase + "）；请用 post(Event) 一次性派发");
    }

    @Override
    public <T extends Event> void addListener(final Consumer<T> consumer) {
        core.addListener(null, cast(consumer), EventPriority.NORMAL.ordinal(), false, consumer);
    }

    @Override
    public <T extends Event> void addListener(final EventPriority priority, final Consumer<T> consumer) {
        core.addListener(null, cast(consumer), priority.ordinal(), false, consumer);
    }

    @Override
    public <T extends Event> void addListener(final EventPriority priority, final boolean receiveCancelled,
                                              final Consumer<T> consumer) {
        core.addListener(null, cast(consumer), priority.ordinal(), receiveCancelled, consumer);
    }

    @Override
    public <T extends Event> void addListener(final Class<T> eventType, final Consumer<T> consumer) {
        core.addListener(eventType, cast(consumer), EventPriority.NORMAL.ordinal(), false, consumer);
    }

    @Override
    public <T extends Event> void addListener(final EventPriority priority, final Class<T> eventType,
                                              final Consumer<T> consumer) {
        core.addListener(eventType, cast(consumer), priority.ordinal(), false, consumer);
    }

    @Override
    public <T extends Event> void addListener(final EventPriority priority, final boolean receiveCancelled,
                                              final Class<T> eventType, final Consumer<T> consumer) {
        core.addListener(eventType, cast(consumer), priority.ordinal(), receiveCancelled, consumer);
    }

    @Override
    public <T extends GenericEvent<? extends E>, E> void addGenericListener(final Class<E> genericClass,
                                                                           final Consumer<T> consumer) {
        throw new UnsupportedOperationException("未实现 IEventBus.addGenericListener（泛型事件监听）："
                + "本实现未覆盖 Forge 泛型游戏事件（generic=" + genericClass.getName() + "）");
    }

    /** 派发并返回真正收到事件的监听器数（本站扩展；真实 Forge 的 post 只返回事件）。 */
    public int postAndCount(final Event event) {
        return core.post(event);
    }

    /** 已注册监听器数（诊断用；真实 Forge 无此方法）。 */
    public int listenerCount() {
        return core.listenerCount();
    }

    /**
     * 总线上是否存在任何监听器（宿主游戏事件派发点的"零订阅者快路径"）。
     *
     * @return true = 至少一个监听器
     */
    public boolean hasListeners() {
        return core.hasListeners();
    }

    /**
     * 某事件类型是否可能收到监听器（用于每 tick 的高频事件：无订阅者时不构造事件）。
     *
     * @param eventType 事件运行时类
     * @return true = 至少一个监听器可能收到
     */
    public boolean hasListenersFor(final Class<? extends Event> eventType) {
        return core.hasListenersFor(eventType);
    }

    /**
     * 有订阅者才派发（本站扩展）：无匹配监听器时不遍历、返回 0。
     *
     * @param event 事件
     * @return 实际收到事件的监听器数
     */
    public int postAndCountIfListening(final Event event) {
        if (event == null || !core.hasListenersFor(event.getClass())) {
            return 0;
        }
        return core.post(event);
    }

    /** 总线名（诊断用）。 */
    public String busName() {
        return core.name();
    }

    @SuppressWarnings("unchecked")
    private static Consumer<Object> cast(final Consumer<?> consumer) {
        return (Consumer<Object>) consumer;
    }
}
