package net.neoforged.fml;

import net.neoforged.bus.api.IEventBus;

/**
 * 单个 NeoForge mod 的容器（元数据 + 实例 + 事件总线）。
 *
 * <p>只提供启动路径真正会用到的最小访问面；未覆盖的方法（如 config 注册）不存在。</p>
 */
public class ModContainer {

    private final String modId;
    private final String namespace;
    private final String name;
    private final String version;
    private Object mod;
    private IEventBus eventBus;

    public ModContainer(final String modId, final String namespace, final String name, final String version) {
        this.modId = modId;
        this.namespace = namespace;
        this.name = name;
        this.version = version;
    }

    public String getModId() {
        return modId;
    }

    public String getNamespace() {
        return namespace;
    }

    public String getModName() {
        return name;
    }

    public String getVersion() {
        return version;
    }

    public Object getMod() {
        return mod;
    }

    public IEventBus getEventBus() {
        return eventBus;
    }

    // ---- 供本站加载器写入（NeoForge 内部 API；此处 public 以便 ForgeRuntime 接线）----

    public void setMod(final Object mod) {
        this.mod = mod;
    }

    public void setEventBus(final IEventBus eventBus) {
        this.eventBus = eventBus;
    }

    @Override
    public String toString() {
        return "ModContainer[" + modId + " version=" + version + "]";
    }
}
