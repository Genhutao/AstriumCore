package net.neoforged.fml.event.lifecycle;

import net.neoforged.bus.api.Event;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.event.IModBusEvent;

/**
 * 全部 mod 加载完成（最后派发的生命周期事件）。
 */
public class FMLLoadCompleteEvent extends Event implements IModBusEvent {

    private final ModContainer container;

    public FMLLoadCompleteEvent(final ModContainer container) {
        this.container = container;
    }

    public ModContainer getContainer() {
        return container;
    }
}
