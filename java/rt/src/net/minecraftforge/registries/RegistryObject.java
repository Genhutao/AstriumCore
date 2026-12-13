package net.minecraftforge.registries;

import java.util.function.Supplier;

/**
 * 延迟注册对象（Forge 侧 {@code RegistryObject} 最小实现）。
 *
 * <p>真实语义：{@link #get()} 在 RegisterEvent 派发前返回 null，派发后返回实例。</p>
 */
public final class RegistryObject<T> implements Supplier<T> {

    private final DeferredRegister<?> owner;
    private final String name;
    private T value;

    RegistryObject(final DeferredRegister<?> owner, final String name) {
        this.owner = owner;
        this.name = name;
    }

    @Override
    public T get() {
        return value;
    }

    public boolean isPresent() {
        return value != null;
    }

    /** 注册名（{@code modid:name}；真实 Forge 的 getId() 返回 ResourceLocation，此处为扩展）。 */
    public String getName() {
        return name;
    }

    public DeferredRegister<?> getOwner() {
        return owner;
    }

    @SuppressWarnings("unchecked")
    void bind(final Object registered) {
        this.value = (T) registered;
    }

    @Override
    public String toString() {
        return "RegistryObject[" + name + "]";
    }
}
