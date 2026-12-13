package net.neoforged.fml.event.lifecycle;

import net.neoforged.fml.ModContainer;
import net.neoforged.fml.event.ParallelDispatchEvent;

/**
 * 专用服务端初始化阶段（专用服务端会派发本事件）。
 */
public class FMLDedicatedServerSetupEvent extends ParallelDispatchEvent {

    public FMLDedicatedServerSetupEvent(final ModContainer container) {
        super(container);
    }
}
