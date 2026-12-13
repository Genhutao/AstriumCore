package net.neoforged.bus.api;

import net.neoforged.bus.EventBus;

/**
 * 事件总线构造器（NeoForge 侧最小实现）。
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
        return this;
    }

    public BusBuilder classChecker(final Object checker) {
        return this;
    }

    public BusBuilder allowPerPhasePost() {
        return this;
    }
}
