package net.minecraftforge.fml.event.lifecycle;

import net.minecraftforge.eventbus.api.GenericEvent;
import net.minecraftforge.fml.ModContainer;
import net.minecraftforge.fml.event.IModBusEvent;

/**
 * mod 生命周期事件基类（携带当前 mod 的 {@link ModContainer}）。
 */
public abstract class ModLifecycleEvent extends GenericEvent<ModContainer> implements IModBusEvent {

    private final ModContainer container;

    protected ModLifecycleEvent(final ModContainer container) {
        super(ModContainer.class);
        this.container = container;
    }

    public final ModContainer getContainer() {
        return container;
    }

    public String description() {
        return getClass().getSimpleName() + " container=" + container.getModId();
    }
}
