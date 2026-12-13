package net.minecraftforge.fml;

import net.minecraftforge.eventbus.api.IEventBus;

/**
 * 单个 Forge mod 的容器（元数据 + 实例 + 事件总线）。
 *
 * <p>真实 Forge 的 {@code ModContainer} 是抽象类且带完整 {@code IModInfo}；本实现只提供
 * mod 启动路径真正会用到的最小访问面，未覆盖的方法（如 {@code getModInfo()}）不存在 ——
 * 调用会明确失败而不是返回假数据。</p>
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

    /** 展示名（真实 Forge 在 IModInfo#getDisplayName；本实现直接给出）。 */
    public String getModName() {
        return name;
    }

    public String getVersion() {
        return version;
    }

    /** mod 主类实例（构造完成前为 null）。 */
    public Object getMod() {
        return mod;
    }

    public IEventBus getEventBus() {
        return eventBus;
    }

    // ---- 供本站加载器写入（真实 Forge 内部 API；此处 public 以便 ForgeRuntime 接线）----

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
