package net.neoforged.neoforge.registries;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Supplier;

import net.neoforged.bus.api.IEventBus;

/**
 * 延迟注册器（NeoForge 侧最小实现）。
 *
 * <pre>
 *   static final DeferredRegister&lt;Object&gt; BLOCKS =
 *       DeferredRegister.create(NeoForgeRegistries.BLOCKS, MODID);
 *   static final DeferredHolder&lt;Object, MyBlock&gt; RUBY =
 *       BLOCKS.register("ruby_block", MyBlock::new);
 *   // mod 构造器里：
 *   BLOCKS.register(modBus);
 * </pre>
 *
 * <p>第一版<b>只记录 + 日志，不接入本站方块系统</b>。</p>
 */
public final class DeferredRegister<R> {

    private final String registryName;
    private final String modId;
    private final Map<String, Supplier<? extends R>> entries =
            new LinkedHashMap<String, Supplier<? extends R>>();
    private final List<DeferredHolder<R, ?>> holders = new ArrayList<DeferredHolder<R, ?>>();
    private boolean hooked;

    private DeferredRegister(final String registryName, final String modId) {
        this.registryName = registryName;
        this.modId = modId;
    }

    /**
     * 创建延迟注册器（本站扩展签名；真实 NeoForge 第一参数是 ResourceKey）。
     *
     * @param registry 注册表句柄（{@link RegistryHandle} 或注册表名字符串）
     */
    public static <B> DeferredRegister<B> create(final Object registry, final String modId) {
        Objects.requireNonNull(modId, "modId");
        return new DeferredRegister<B>(com.mcchajian.rt.mod.forge.ForgeRuntime.registryNameOf(registry), modId);
    }

    public <T extends R> DeferredHolder<R, T> register(final String name, final Supplier<? extends T> supplier) {
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(supplier, "supplier");
        if (entries.containsKey(name)) {
            throw new IllegalArgumentException("注册表 " + registryName + " 里已经登记过条目 " + name);
        }
        entries.put(name, supplier);
        final DeferredHolder<R, T> holder = new DeferredHolder<R, T>(this, modId + ":" + name);
        holders.add(holder);
        return holder;
    }

    public void register(final IEventBus bus) {
        Objects.requireNonNull(bus, "bus");
        if (hooked) {
            throw new IllegalStateException("DeferredRegister 已经注册到事件总线（注册表 " + registryName + "）");
        }
        hooked = true;
        com.mcchajian.rt.mod.forge.ForgeRuntime.noteDeferredRegister(modId, registryName);
        bus.addListener(RegisterEvent.class, this::onRegister);
    }

    private void onRegister(final RegisterEvent event) {
        if (!registryName.equals(event.getRegistryName())) {
            return;
        }
        final List<String> names = new ArrayList<String>(entries.keySet());
        for (int i = 0; i < names.size(); i++) {
            final String name = names.get(i);
            final Object value = event.register(name, entries.get(name));
            holders.get(i).bind(value);
        }
    }

    public String getRegistryName() {
        return registryName;
    }

    public String getModId() {
        return modId;
    }

    @Override
    public String toString() {
        return "DeferredRegister[" + registryName + " mod=" + modId + " entries=" + entries.size() + "]";
    }
}
