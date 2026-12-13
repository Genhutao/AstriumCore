package net.neoforged.bus;

import java.lang.annotation.Annotation;
import java.util.function.Consumer;

import com.mcchajian.rt.mod.forge.EventBusCore;

import net.neoforged.bus.api.Event;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.ICancellableEvent;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.bus.api.SubscribeEvent;

/**
 * NeoForge 事件总线实现（手搓，基于 {@link EventBusCore}）。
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
            return ((SubscribeEvent) annotation).receiveCanceled();
        }

        @Override
        public boolean isCancelled(final Object event) {
            return event instanceof ICancellableEvent && ((ICancellableEvent) event).isCanceled();
        }
    };

    private final EventBusCore core;

    public EventBus() {
        this("neoforge-bus");
    }

    public EventBus(final String name) {
        this.core = new EventBusCore(name, Event.class, POLICY);
    }

    @Override
    public void register(final Object target) {
        core.register(target);
    }

    @Override
    public void unregister(final Object object) {
        core.unregister(object);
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
    public void start() {
        core.start();
    }

    @Override
    public <T extends Event> void addListener(final Consumer<T> consumer) {
        core.addListener(null, cast(consumer), EventPriority.NORMAL.ordinal(), false, consumer);
    }

    @Override
    public <T extends Event> void addListener(final Class<T> eventType, final Consumer<T> consumer) {
        core.addListener(eventType, cast(consumer), EventPriority.NORMAL.ordinal(), false, consumer);
    }

    @Override
    public <T extends Event> void addListener(final EventPriority priority, final Consumer<T> consumer) {
        core.addListener(null, cast(consumer), priority.ordinal(), false, consumer);
    }

    @Override
    public <T extends Event> void addListener(final EventPriority priority, final Class<T> eventType,
                                              final Consumer<T> consumer) {
        core.addListener(eventType, cast(consumer), priority.ordinal(), false, consumer);
    }

    @Override
    public <T extends Event> void addListener(final EventPriority priority, final boolean receiveCanceled,
                                              final Consumer<T> consumer) {
        core.addListener(null, cast(consumer), priority.ordinal(), receiveCanceled, consumer);
    }

    @Override
    public <T extends Event> void addListener(final boolean receiveCanceled, final Consumer<T> consumer) {
        core.addListener(null, cast(consumer), EventPriority.NORMAL.ordinal(), receiveCanceled, consumer);
    }

    @Override
    public <T extends Event> void addListener(final boolean receiveCanceled, final Class<T> eventType,
                                              final Consumer<T> consumer) {
        core.addListener(eventType, cast(consumer), EventPriority.NORMAL.ordinal(), receiveCanceled, consumer);
    }

    @Override
    public <T extends Event> void addListener(final EventPriority priority, final boolean receiveCanceled,
                                              final Class<T> eventType, final Consumer<T> consumer) {
        core.addListener(eventType, cast(consumer), priority.ordinal(), receiveCanceled, consumer);
    }

    /** 派发并返回真正收到事件的监听器数（本站扩展；真实 NeoForge 的 post 只返回事件）。 */
    public int postAndCount(final Event event) {
        return core.post(event);
    }

    /** 已注册监听器数（诊断用；真实 NeoForge 无此方法）。 */
    public int listenerCount() {
        return core.listenerCount();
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
