package net.minecraftforge.registries;

import java.util.Objects;
import java.util.function.Supplier;

import net.minecraftforge.eventbus.api.Event;
import net.minecraftforge.fml.event.IModBusEvent;

import com.mcchajian.rt.mod.forge.ForgeRuntime;

/**
 * 注册事件（mod 事件总线上按注册表逐个派发）。
 *
 * <p>真实 Forge 的 {@code RegisterEvent#register(ResourceLocation, Supplier)} 依赖 Minecraft
 * 的 {@code ResourceLocation}；本实现改用 {@code String} 注册名（{@code modid:name}），
 * 由 {@link DeferredRegister} 内部调用。手工监听 RegisterEvent 并调用真实签名的方法属于
 * 未覆盖范围（会因方法不存在明确失败，而不是静默忽略）。</p>
 */
public class RegisterEvent extends Event implements IModBusEvent {

    private final String registryName;
    private final String modId;
    private int registeredCount;

    public RegisterEvent(final String registryName, final String modId) {
        this.registryName = Objects.requireNonNull(registryName, "registryName");
        this.modId = Objects.requireNonNull(modId, "modId");
    }

    /** 注册表名（扩展：真实 Forge 是 getRegistryKey()，返回 ResourceKey）。 */
    public String getRegistryName() {
        return registryName;
    }

    public String getModId() {
        return modId;
    }

    /**
     * 注册一个条目（扩展签名；仅供本站的 DeferredRegister 使用）。
     *
     * @return supplier 实际产出的实例
     */
    public Object register(final String name, final Supplier<?> supplier) {
        Objects.requireNonNull(supplier, "supplier");
        final String fullName = name.indexOf(':') >= 0 ? name : modId + ":" + name;
        final Object value = supplier.get();
        if (value == null) {
            throw new IllegalStateException("注册 " + registryName + "/" + fullName
                    + " 的 supplier 返回 null（Forge 不允许注册 null 条目）");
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
