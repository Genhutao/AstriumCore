package net.minecraftforge.eventbus.api;

/**
 * 事件监听器优先级（HIGHEST 最先执行，LOWEST 最后执行）。
 */
public enum EventPriority {
    HIGHEST,
    HIGH,
    NORMAL,
    LOW,
    LOWEST
}
