package net.neoforged.fml.event.lifecycle;

import net.neoforged.fml.ModContainer;
import net.neoforged.fml.event.ParallelDispatchEvent;

/**
 * 物理客户端初始化阶段。专用服务端不会派发本事件（本实现恒不派发）。
 */
public class FMLClientSetupEvent extends ParallelDispatchEvent {

    public FMLClientSetupEvent(final ModContainer container) {
        super(container);
    }
}
