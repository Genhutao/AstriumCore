package net.minecraftforge.registries;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Supplier;

import net.minecraftforge.eventbus.api.IEventBus;

import com.mcchajian.rt.mod.forge.ForgeRuntime;

/**
 * 延迟注册器（Forge 侧 {@code DeferredRegister} 最小实现）。
 *
 * <p>用法与真实 Forge 1.20.1 一致：</p>
 * <pre>
 *   static final DeferredRegister&lt;Object&gt; BLOCKS =
 *       DeferredRegister.create(ForgeRegistries.BLOCKS, MODID);
 *   static final RegistryObject&lt;MyBlock&gt; RUBY =
 *       BLOCKS.register("ruby_block", MyBlock::new);
 *   // mod 构造器里：
 *   BLOCKS.register(modEventBus);
 * </pre>
 *
 * <p>{@link #register(IEventBus)} 只是把监听挂上 mod 事件总线；真正的 supplier 调用发生在
 * 加载器派发的 {@link RegisterEvent} 里（第一版<b>只记录 + 日志，不接入本站方块系统</b>，
 * 详见 {@code ForgeRuntime#recordEntry}）。</p>
 */
public final class DeferredRegister<T> {

    private final IForgeRegistry<T> registry;
    private final String modId;
    private final Map<String, Supplier<? extends T>> entries =
            new LinkedHashMap<String, Supplier<? extends T>>();
    private final List<RegistryObject<?>> objects = new ArrayList<RegistryObject<?>>();
    private boolean hooked;

    private DeferredRegister(final IForgeRegistry<T> registry, final String modId) {
        this.registry = registry;
        this.modId = modId;
    }

    public static <B> DeferredRegister<B> create(final IForgeRegistry<B> registry, final String modid) {
        Objects.requireNonNull(registry, "registry");
        Objects.requireNonNull(modid, "modid");
        return new DeferredRegister<B>(registry, modid);
    }

    public <I extends T> RegistryObject<I> register(final String name, final Supplier<? extends I> supplier) {
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(supplier, "supplier");
        if (entries.containsKey(name)) {
            throw new IllegalArgumentException("注册表 " + registry.registryName()
                    + " 里已经登记过条目 " + name);
        }
        entries.put(name, supplier);
        final RegistryObject<I> object = new RegistryObject<I>(this, modId + ":" + name);
        objects.add(object);
        return object;
    }

    /** 挂到 mod 事件总线：RegisterEvent 派发时逐个执行 supplier。 */
    public void register(final IEventBus bus) {
        Objects.requireNonNull(bus, "bus");
        if (hooked) {
            throw new IllegalStateException("DeferredRegister 已经注册到事件总线（注册表 "
                    + registry.registryName() + "）");
        }
        hooked = true;
        ForgeRuntime.noteDeferredRegister(modId, registry.registryName());
        bus.addListener(RegisterEvent.class, this::onRegister);
    }

    private void onRegister(final RegisterEvent event) {
        if (!registry.registryName().equals(event.getRegistryName())) {
            return;
        }
        final List<String> names = new ArrayList<String>(entries.keySet());
        for (int i = 0; i < names.size(); i++) {
            final String name = names.get(i);
            final Object value = event.register(name, entries.get(name));
            objects.get(i).bind(value);
        }
    }

    public IForgeRegistry<T> getRegistry() {
        return registry;
    }

    public String getModId() {
        return modId;
    }

    @Override
    public String toString() {
        return "DeferredRegister[" + registry.registryName() + " mod=" + modId + " entries=" + entries.size() + "]";
    }
}
