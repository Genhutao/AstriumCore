package net.neoforged.neoforge.registries;

import java.util.function.Supplier;

/**
 * 延迟注册对象（NeoForge 侧 {@code DeferredHolder<R, T extends R>} 最小实现）。
 *
 * <p>真实语义：{@link #get()} 在 RegisterEvent 派发前返回 null，派发后返回实例。</p>
 *
 * @param <R> 注册表条目上界
 * @param <T> 实际注册类型
 */
public class DeferredHolder<R, T extends R> implements Supplier<T> {

    private final DeferredRegister<R> owner;
    private final String name;
    private T value;

    DeferredHolder(final DeferredRegister<R> owner, final String name) {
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

    /** 注册名（{@code modid:name}；真实 NeoForge 的 getKey() 返回 ResourceKey，本实现为扩展）。 */
    public String getName() {
        return name;
    }

    public DeferredRegister<R> getOwner() {
        return owner;
    }

    @SuppressWarnings("unchecked")
    void bind(final Object registered) {
        this.value = (T) registered;
    }

    @Override
    public String toString() {
        return "DeferredHolder[" + name + "]";
    }
}
