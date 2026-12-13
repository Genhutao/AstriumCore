package net.minecraftforge.fml.javafmlmod;

import net.minecraftforge.eventbus.api.IEventBus;

import com.mcchajian.rt.mod.forge.ForgeRuntime;

/**
 * Java FML 的 mod 加载上下文（构造期取 mod 事件总线的经典入口）。
 *
 * <pre>
 *   public MyMod() {
 *       IEventBus bus = FMLJavaModLoadingContext.get().getModEventBus();
 *       bus.addListener(this::commonSetup);
 *   }
 * </pre>
 */
public final class FMLJavaModLoadingContext {

    private static final FMLJavaModLoadingContext INSTANCE = new FMLJavaModLoadingContext();

    private FMLJavaModLoadingContext() {
    }

    public static FMLJavaModLoadingContext get() {
        return INSTANCE;
    }

    /** 当前正在初始化的 mod 的事件总线（不在 mod 构造/初始化路径上调则明确报错）。 */
    public IEventBus getModEventBus() {
        return ForgeRuntime.currentForgeBus();
    }
}
