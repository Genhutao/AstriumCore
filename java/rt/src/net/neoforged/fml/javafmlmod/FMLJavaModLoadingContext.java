package net.neoforged.fml.javafmlmod;

import net.neoforged.bus.api.IEventBus;

import com.mcchajian.rt.mod.forge.ForgeRuntime;

/**
 * Java FML 的 mod 加载上下文（旧版 NeoForge 入口；新版改为构造器注入 {@code IEventBus}）。
 *
 * <p>两种写法本实现都支持。</p>
 */
public final class FMLJavaModLoadingContext {

    private static final FMLJavaModLoadingContext INSTANCE = new FMLJavaModLoadingContext();

    private FMLJavaModLoadingContext() {
    }

    public static FMLJavaModLoadingContext get() {
        return INSTANCE;
    }

    public IEventBus getModEventBus() {
        return ForgeRuntime.currentNeoBus();
    }
}
