package net.neoforged.fml;

import com.mcchajian.rt.mod.forge.ForgeRuntime;

/**
 * mod 加载上下文（NeoForge 侧最小实现）。
 */
public final class ModLoadingContext {

    private static final ModLoadingContext INSTANCE = new ModLoadingContext();

    private ModLoadingContext() {
    }

    public static ModLoadingContext get() {
        return INSTANCE;
    }

    public ModContainer getActiveContainer() {
        return ForgeRuntime.currentNeoContainer();
    }

    public ModContainer getContainer() {
        return getActiveContainer();
    }
}
