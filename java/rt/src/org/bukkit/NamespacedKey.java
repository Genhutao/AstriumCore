package org.bukkit;

import java.util.Locale;
import java.util.Objects;
import java.util.Random;

/**
 * 命名空间键（{@code ns:key}）—— <b>手写真实实现</b>，取代生成器的 athrow 壳。
 *
 * <p>运行期真实数据源：字符串本身。配方（{@code RecipeRegistry}）、命令、权限等需要
 * 「稳定键」的 API 都可以用它构造真实键对象；{@link #equals(Object)} 按
 * {@code namespace + key} 比较，可安全用作 Map 键。
 *
 * <p>校验规则（与 Bukkit 一致的简化版）：
 * <ul>
 *   <li>namespace / key 均非空；</li>
 *   <li>namespace 允许 {@code [a-z0-9_.-]}；key 允许 {@code [a-z0-9_./-]}（Bukkit 对 key
 *       允许路径分隔符）；</li>
 *   <li>总长度 ≤ {@value #MAX_LENGTH}（与原版 32767 上限同量级）。</li>
 * </ul>
 * 非法输入抛 {@link IllegalArgumentException}（不静默接受、不猜测）。
 *
 * <p>{@link #fromString(String)}：{@code "ns:key"}；无冒号时按 Bukkit 习惯默认
 * {@code minecraft} 命名空间。
 *
 * <p>本类已登记 {@code tools/codegen/skip-runtime.txt}，生成器不会覆盖。
 */
public final class NamespacedKey implements net.kyori.adventure.key.Key,
        com.destroystokyo.paper.Namespaced {

    /** 原版命名空间。 */
    public static final String MINECRAFT = "minecraft";
    /** Bukkit 插件默认命名空间（保留常量，行为与上游一致）。 */
    public static final String BUKKIT = "bukkit";
    /** 键总长度上限。 */
    public static final int MAX_LENGTH = 32767;

    private static final String ALLOWED_NAMESPACE = "abcdefghijklmnopqrstuvwxyz0123456789_.-";
    private static final String ALLOWED_KEY = "abcdefghijklmnopqrstuvwxyz0123456789_./-";

    private static final Random RANDOM = new Random();

    private final String namespace;
    private final String key;

    /**
     * 以插件名作命名空间构造键。
     *
     * @param plugin 插件（非 null；命名空间 = {@code plugin.getName()} 小写）
     * @param key    键（非 null）
     * @throws IllegalArgumentException 插件名/键非法
     */
    public NamespacedKey(final org.bukkit.plugin.Plugin plugin, final String key) {
        if (plugin == null) {
            throw new IllegalArgumentException("plugin cannot be null");
        }
        this.namespace = checkNamespace(plugin.getName().toLowerCase(Locale.ROOT));
        this.key = checkKey(key);
    }

    /**
     * 以显式命名空间构造键。
     *
     * @param namespace 命名空间（非 null、小写合法字符）
     * @param key       键（非 null）
     * @throws IllegalArgumentException 任一非法
     */
    public NamespacedKey(final String namespace, final String key) {
        this.namespace = checkNamespace(namespace);
        this.key = checkKey(key);
    }

    /**
     * 解析 {@code "namespace:key"}；无冒号按 {@code minecraft} 命名空间。
     *
     * @param value 待解析串（非 null）
     * @return 键对象
     * @throws IllegalArgumentException 空串 / 多冒号 / 任一非法
     */
    public static NamespacedKey fromString(final String value) {
        if (value == null || value.isEmpty()) {
            throw new IllegalArgumentException("NamespacedKey.fromString: 不能为 null/空");
        }
        final int colon = value.indexOf(':');
        if (colon < 0) {
            return new NamespacedKey(MINECRAFT, value);
        }
        if (value.indexOf(':', colon + 1) >= 0) {
            throw new IllegalArgumentException("NamespacedKey.fromString: 只允许一个冒号: " + value);
        }
        return new NamespacedKey(value.substring(0, colon), value.substring(colon + 1));
    }

    /**
     * 旧签名：缺省命名空间时用插件名（没有冒号时）。
     *
     * @param value  待解析串
     * @param plugin 缺省命名空间来源（可为 null：退回 {@link #fromString(String)}）
     * @return 键对象
     * @throws IllegalArgumentException 非法
     */
    public static NamespacedKey fromString(final String value,
                                           final org.bukkit.plugin.Plugin plugin) {
        if (value != null && value.indexOf(':') < 0 && plugin != null) {
            return new NamespacedKey(plugin, value);
        }
        return fromString(value);
    }

    /** 随机键（{@code minecraft:<random>}）。 */
    public static NamespacedKey randomKey() {
        final StringBuilder sb = new StringBuilder(24);
        for (int i = 0; i < 24; ++i) {
            sb.append("abcdefghijklmnopqrstuvwxyz0123456789".charAt(
                    RANDOM.nextInt(36)));
        }
        return new NamespacedKey(MINECRAFT, sb.toString());
    }

    /** {@code minecraft:<key>}。 */
    public static NamespacedKey minecraft(final String key) {
        return new NamespacedKey(MINECRAFT, key);
    }

    @Override
    public String getNamespace() {
        return namespace;
    }

    @Override
    public String getKey() {
        return key;
    }

    @Override
    public String namespace() {
        return namespace;
    }

    @Override
    public String value() {
        return key;
    }

    @Override
    public String asString() {
        return namespace + ":" + key;
    }

    @Override
    public String toString() {
        return asString();
    }

    @Override
    public boolean equals(final Object obj) {
        if (this == obj) {
            return true;
        }
        if (!(obj instanceof NamespacedKey)) {
            return false;
        }
        final NamespacedKey other = (NamespacedKey) obj;
        return namespace.equals(other.namespace) && key.equals(other.key);
    }

    @Override
    public int hashCode() {
        return Objects.hash(namespace, key);
    }

    // ---------------------------------------------------------------- 校验

    private static String checkNamespace(final String namespace) {
        if (namespace == null || namespace.isEmpty()) {
            throw new IllegalArgumentException("命名空间不能为 null/空");
        }
        if (namespace.length() > MAX_LENGTH) {
            throw new IllegalArgumentException("命名空间过长: " + namespace.length());
        }
        for (int i = 0; i < namespace.length(); ++i) {
            if (ALLOWED_NAMESPACE.indexOf(namespace.charAt(i)) < 0) {
                throw new IllegalArgumentException(
                        "非法命名空间字符 '" + namespace.charAt(i) + "'（只允许 [a-z0-9_.-]）: "
                                + namespace);
            }
        }
        return namespace;
    }

    private static String checkKey(final String key) {
        if (key == null || key.isEmpty()) {
            throw new IllegalArgumentException("键不能为 null/空");
        }
        if (key.length() > MAX_LENGTH) {
            throw new IllegalArgumentException("键过长: " + key.length());
        }
        for (int i = 0; i < key.length(); ++i) {
            if (ALLOWED_KEY.indexOf(key.charAt(i)) < 0) {
                throw new IllegalArgumentException(
                        "非法键字符 '" + key.charAt(i) + "'（只允许 [a-z0-9_./-]）: " + key);
            }
        }
        return key;
    }
}
