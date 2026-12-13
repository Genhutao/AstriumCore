package net.neoforged.neoforge.common;

import net.neoforged.bus.api.IEventBus;

/**
 * NeoForge 全局入口：{@link #EVENT_BUS} 是"游戏事件总线"。
 */
public final class NeoForge {

    public static final IEventBus EVENT_BUS = new net.neoforged.bus.EventBus("neoforge-game-bus");

    private NeoForge() {
    }
}
