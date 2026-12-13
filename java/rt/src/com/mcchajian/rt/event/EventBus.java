package com.mcchajian.rt.event;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * 同步、单线程事件总线（契约：{@code docs/contracts/events-v2.md} §3）。
 *
 * <p>调用发生在宿主 tick 线程（{@code Bootstrap.onTick} 内），<b>不引入线程池</b>：
 * 一个事件在当前线程内同步派发完所有匹配的监听器后才返回。
 *
 * <p>健壮性：任一监听器抛出的异常都会被捕获并计入 {@link #exceptions}，
 * <b>绝不向外抛出、绝不打断 tick</b>。
 *
 * <p>匹配规则：注册类型与事件类型按 {@link Class#isInstance(Object)} 判定，
 * 因此注册父类型（如 {@link Event}）可接收所有子类型事件；同一事件会派发给所有匹配的
 * 监听器。派发顺序为注册类型顺序（{@link LinkedHashMap}）+ 该类型内的注册顺序。
 *
 * <p>性能（task-68）：注册稀疏、派发密集，因此在<b>注册期</b>把"类型 → 监听器数组"
 * 摊平发布成 {@code volatile} 的 {@link Slot} 数组快照；{@link #call(Event)} 只用下标
 * 循环遍历该快照，<b>不再</b>创建 {@code entrySet()} 迭代器与临时集合（派发路径零分配）。
 * 派发顺序与匹配语义与优化前完全一致。
 */
public final class EventBus {

    /** 一种注册类型及其监听器数组（注册期构建，派发期只读）。 */
    private static final class Slot {
        final Class<?> type;
        final Consumer<Event>[] handlers;

        Slot(Class<?> type, Consumer<Event>[] handlers) {
            this.type = type;
            this.handlers = handlers;
        }
    }

    private static final Slot[] EMPTY = new Slot[0];

    private final Map<Class<?>, List<Consumer<Event>>> handlers = new LinkedHashMap<>();

    /** 派发期只读快照：与 {@link #handlers} 的条目顺序（注册类型顺序）一致。 */
    private volatile Slot[] slots = EMPTY;

    /** 已捕获的监听器异常数（不打断 tick，仅计数）。 */
    private volatile long exceptions = 0L;

    /** 已派发的事件数（诊断用）。 */
    private volatile long dispatched = 0L;

    /** 注册一个监听器；{@code type} 为事件类型，{@code handler} 接收该类型及其子类型。 */
    @SuppressWarnings("unchecked")
    public synchronized <T extends Event> void register(Class<T> type, Consumer<T> handler) {
        if (type == null || handler == null) {
            return;
        }
        final Consumer<Event> h = (Consumer<Event>) handler;
        handlers.computeIfAbsent(type, k -> new ArrayList<>(2)).add(h);
        publishSlots();
    }

    /** 注册期一次性重建摊平快照：类型按注册顺序，类型内按注册顺序。 */
    @SuppressWarnings("unchecked")
    private void publishSlots() {
        final Slot[] next = new Slot[handlers.size()];
        int i = 0;
        for (Map.Entry<Class<?>, List<Consumer<Event>>> e : handlers.entrySet()) {
            final List<Consumer<Event>> list = e.getValue();
            next[i++] = new Slot(e.getKey(), list.toArray(new Consumer[list.size()]));
        }
        slots = next;
    }

    /**
     * 同步派发一个事件给所有匹配的监听器，返回<b>同一</b>事件对象便于读回
     * {@link Event#cancelled}。监听器异常被捕获并计数。
     */
    public <T extends Event> T call(T event) {
        if (event == null) {
            return null;
        }
        dispatched++;
        // 一次读取快照：下标循环，不建迭代器/临时集合（派发路径零分配）
        final Slot[] slots = this.slots;
        final Class<?> eventClass = event.getClass();
        for (int i = 0; i < slots.length; i++) {
            final Slot slot = slots[i];
            // 快路径：注册类型与事件类型精确相同只需一次指针比较
            if (slot.type != eventClass && !slot.type.isInstance(event)) {
                continue;
            }
            final Consumer<Event>[] hs = slot.handlers;
            for (int j = 0; j < hs.length; j++) {
                try {
                    hs[j].accept(event);
                } catch (Throwable t) {
                    exceptions++; // 单个监听器失败不得打断 tick，也不得影响其它监听器
                }
            }
        }
        return event;
    }

    /** 已捕获的监听器异常数。 */
    public long exceptions() {
        return exceptions;
    }

    /** 已派发事件数（诊断用）。 */
    public long dispatched() {
        return dispatched;
    }
}