package net.neoforged.bus.api;

/**
 * 可取消事件接口（NeoForge Bus 8 语义）。
 */
public interface ICancellableEvent {

    default void setCanceled(final boolean canceled) {
        ((Event) this).isCanceled = canceled;
    }

    default boolean isCanceled() {
        return ((Event) this).isCanceled;
    }
}
