package net.neoforged.fml.event.lifecycle;

import net.neoforged.fml.ModContainer;
import net.neoforged.fml.event.ParallelDispatchEvent;

/**
 * mod 通用初始化阶段（注册表之后、端特定初始化之前）。
 */
public class FMLCommonSetupEvent extends ParallelDispatchEvent {

    public FMLCommonSetupEvent(final ModContainer container) {
        super(container);
    }
}
