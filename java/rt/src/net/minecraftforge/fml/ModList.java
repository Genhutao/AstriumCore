package net.minecraftforge.fml;

import java.util.List;
import java.util.Optional;

import com.mcchajian.rt.mod.forge.ForgeRuntime;

/**
 * 已加载 Forge mod 列表（只读视图，委托给 {@link ForgeRuntime}）。
 */
public final class ModList {

    private static final ModList INSTANCE = new ModList();

    private ModList() {
    }

    public static ModList get() {
        return INSTANCE;
    }

    public boolean isLoaded(final String modId) {
        return ForgeRuntime.isLoaded(modId);
    }

    public List<String> getModIds() {
        return ForgeRuntime.loadedModIds();
    }

    public List<ModContainer> getMods() {
        return ForgeRuntime.forgeContainers();
    }

    public Optional<ModContainer> getModContainerById(final String modId) {
        return ForgeRuntime.forgeContainer(modId);
    }

    public int size() {
        return getMods().size();
    }
}
