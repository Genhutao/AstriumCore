package net.minecraftforge.eventbus.api;

import net.minecraftforge.eventbus.EventBus;

/**
 * 事件总线构造器（Forge 侧最小实现）。
 */
public final class BusBuilder {

    private BusBuilder() {
    }

    public static BusBuilder builder() {
        return new BusBuilder();
    }

    public EventBus build() {
        return new EventBus();
    }

    public BusBuilder setExceptionHandler(final Object handler) {
        // 真实 Forge 允许自定义异常处理器；本实现统一"异常冒泡到 FML 层并让 mod 明确失败"，
        // 因此这里保留链式签名但不改变行为（javadoc 明示，不静默伪造功能）。
        return this;
    }

    public BusBuilder markerType(final Class<?> markerType) {
        return this;
    }
}
