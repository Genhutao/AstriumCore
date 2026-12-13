package net.neoforged.neoforge.registries;

/**
 * 注册表句柄（本站扩展；真实 NeoForge 用 {@code ResourceKey/Registry}，属 Minecraft 类型，
 * 本实现未覆盖）。
 */
public final class RegistryHandle {

    private final String name;

    public RegistryHandle(final String name) {
        this.name = name;
    }

    public String name() {
        return name;
    }

    @Override
    public String toString() {
        return "RegistryHandle[" + name + "]";
    }
}
