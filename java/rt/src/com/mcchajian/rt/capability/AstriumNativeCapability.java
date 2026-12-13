package com.mcchajian.rt.capability;

/**
 * {@code astrium-native}：Astrium 原生 C++ 插件生态的<b>预留入口</b>。
 *
 * <p>原生插件由 C++ 宿主侧实现（CLI {@code --astrium-plugins} 与 {@code native/src/astrium/**}
 * 归原生 SDK 负责）。Java 侧注册表只登记能力、参与诊断与顺序管理，不做加载：</p>
 * <ul>
 *   <li>{@link #isRequested()} 读 {@code MCCHAJIAN_ASTRIUM_PLUGINS} 环境变量；未设置时本能力
 *       完全不激活（默认运行零输出）。</li>
 *   <li>{@link #activate()} 只标记"已请求"，真正的加载/卸载由原生侧完成后经最终整合接线。</li>
 * </ul>
 */
public final class AstriumNativeCapability implements Capability {

    /** 能力标识。 */
    public static final String ID = "astrium-native";
    /** 原生插件目录环境变量（原生侧 CLI 注入；Java 侧只做请求判定）。 */
    public static final String ENV_ASTRIUM_PLUGINS = "MCCHAJIAN_ASTRIUM_PLUGINS";

    private volatile boolean active;

    @Override
    public String id() {
        return ID;
    }

    @Override
    public boolean isRequested() {
        final String env = System.getenv(ENV_ASTRIUM_PLUGINS);
        return env != null && !env.trim().isEmpty();
    }

    @Override
    public void activate() {
        // 预留：原生侧拥有加载实现（native/src/astrium/**）。Java 侧不重复加载。
        active = true;
    }

    @Override
    public void deactivate() {
        active = false;
    }

    @Override
    public String status() {
        return active ? "active(reserved,native-side-owned)" : "inactive";
    }
}
