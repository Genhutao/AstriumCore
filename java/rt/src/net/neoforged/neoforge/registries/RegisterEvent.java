package net.neoforged.neoforge.registries;

import java.util.Objects;
import java.util.function.Supplier;

import net.neoforged.bus.api.Event;
import net.neoforged.fml.event.IModBusEvent;

import com.mcchajian.rt.mod.forge.ForgeRuntime;

/**
 * 注册事件（mod 事件总线上按注册表逐个派发）。
 *
 * <p>真实 NeoForge 的 {@code RegisterEvent#register(ResourceKey, Consumer<Registry>)} 依赖
 * Minecraft 的 {@code ResourceKey/Registry}；本实现改用 {@code String} 注册名（{@code modid:name}）
 * 由 {@link DeferredRegister} 内部调用。</p>
 */
public class RegisterEvent extends Event implements IModBusEvent {

    private final String registryName;
    private final String modId;
    private int registeredCount;

    public RegisterEvent(final String registryName, final String modId) {
        this.registryName = Objects.requireNonNull(registryName, "registryName");
        this.modId = Objects.requireNonNull(modId, "modId");
    }

    /** 注册表名（扩展：真实 NeoForge 是 getRegistryKey()）。 */
    public String getRegistryName() {
        return registryName;
    }

    public String getModId() {
        return modId;
    }

    public Object register(final String name, final Supplier<?> supplier) {
        Objects.requireNonNull(supplier, "supplier");
        final String fullName = name.indexOf(':') >= 0 ? name : modId + ":" + name;
        final Object value = supplier.get();
        if (value == null) {
            throw new IllegalStateException("注册 " + registryName + "/" + fullName
                    + " 的 supplier 返回 null（NeoForge 不允许注册 null 条目）");
        }
        registeredCount++;
        ForgeRuntime.recordEntry(modId, registryName, fullName, value);
        return value;
    }

    public int registeredCount() {
        return registeredCount;
    }

    @Override
    public String toString() {
        return "RegisterEvent[" + registryName + " mod=" + modId + "]";
    }
}
