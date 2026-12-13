package com.mcchajian.rt.event;

/**
 * 事件监听器标记接口（契约：{@code events-v2.md} §3）。
 *
 * <p>实际的回调以 {@link java.util.function.Consumer} 形式注册到 {@link EventBus}
 * （{@code register(Class<T>, Consumer<T>)}）；本接口仅作为"监听器"这一角色的类型标记，
 * 便于后续扩展（例如给监听器附加优先级/元数据）。
 */
public interface Listener {
}
