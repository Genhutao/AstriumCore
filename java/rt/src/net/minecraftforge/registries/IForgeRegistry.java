package net.minecraftforge.registries;

/**
 * 注册表句柄（Forge 侧最小实现）。
 *
 * <p>真实 Forge 的 {@code IForgeRegistry} 以 {@code ResourceLocation/ResourceKey} 为键、
 * 覆盖查找/遍历/同步等大量方法；本实现只提供注册事件与日志记录所需的"注册表身份"。
 * 查询类方法（getValue/getKey/entrySet 等）属于 Minecraft 类型体系，本实现未覆盖 ——
 * 调用会因方法不存在明确失败，而不是返回假数据。</p>
 */
public interface IForgeRegistry<T> {

    /** 注册表名（如 {@code blocks}、{@code items}）；真实 Forge 返回 ResourceLocation。 */
    String registryName();
}
