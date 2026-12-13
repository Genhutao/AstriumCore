package org.bukkit.event;

/**
 * 监听器优先级，按声明顺序升序调用（{@code LOWEST → MONITOR}）。
 *
 * <p>枚举的自然序（{@link Enum#compareTo}）即派发顺序，因此
 * {@code MONITOR} 最后执行。
 */
public enum EventPriority {
    LOWEST(0),
    LOW(1),
    NORMAL(2),
    HIGH(3),
    HIGHEST(4),
    MONITOR(5);

    private final int slot;

    EventPriority(final int slot) {
        this.slot = slot;
    }

    /** 真实 Bukkit API 的位置值（与声明顺序一致）。 */
    public int getSlot() {
        return slot;
    }
}
