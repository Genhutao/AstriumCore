package net.minecraftforge.fml.event.lifecycle;

import net.minecraftforge.fml.ModContainer;

/**
 * 全部 mod 加载完成（最后派发的生命周期事件）。
 */
public class FMLLoadCompleteEvent extends ModLifecycleEvent {

    public FMLLoadCompleteEvent(final ModContainer container) {
        super(container);
    }
}
