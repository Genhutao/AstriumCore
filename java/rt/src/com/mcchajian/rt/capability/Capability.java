package com.mcchajian.rt.capability;

/**
 * 兼容层能力（Capability）—— 只在<b>被请求</b>时才加载/激活的插件生态入口。
 *
 * <p>背景：Bukkit 插件、Fabric/Forge 模组、影子类树、Astrium 原生插件都不是宿主核心
 * 功能。默认运行（无 {@code --plugins}/{@code --mods}/{@code --astrium-plugins}）时它们
 * 必须<b>全部不激活</b>：不加 classpath、不 RegisterNatives、不扫描目录、不打印任何日志。</p>
 *
 * <p>约定：</p>
 * <ul>
 *   <li>{@link #isRequested()} 只回答"环境变量/系统属性是否显式请求了该能力"，<b>不得</b>
 *       产生副作用、不得触发其它能力类的类加载（它是懒加载的判定入口）。</li>
 *   <li>{@link #activate()} 才真正做事（加载插件/模组、解析影子类树……）。失败可抛异常，
 *       由 {@link CapabilityRegistry} 记日志后继续，绝不阻断宿主。</li>
 *   <li>未被请求的能力{@link #activate()} 不会被调用，因此不得输出任何日志。</li>
 *   <li>能力之间的依赖顺序由 {@link CapabilityRegistry#register(Capability, String...)}
 *       声明的依赖决定（例如 {@code fabric-mods} 依赖 {@code shadow-layer}）。</li>
 * </ul>
 */
public interface Capability {

    /** 能力标识，稳定字符串，用于诊断行与依赖声明。 */
    String id();

    /** 环境变量/系统属性是否请求该能力（纯查询，无副作用）。 */
    boolean isRequested();

    /** 真正加载该能力。失败抛异常（注册表记日志后继续）。 */
    void activate();

    /** 卸载该能力；未激活时不会被调用。 */
    void deactivate();

    /** 供诊断使用的一行状态（不要求稳定格式）。 */
    String status();
}
