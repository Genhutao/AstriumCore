package org.bukkit.permissions;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * 权限的默认值：当一个 {@link Permissible} 没有通过附件/子权限显式设置该权限时，
 * 用这里的规则按"是否 OP"求值。
 *
 * <p>语义与 Bukkit 一致：
 * <ul>
 *   <li>{@link #TRUE} / {@link #FALSE}：与 OP 状态无关；</li>
 *   <li>{@link #OP}：OP 为 {@code true}，非 OP 为 {@code false}；</li>
 *   <li>{@link #NOT_OP}：非 OP 为 {@code true}，OP 为 {@code false}。</li>
 * </ul>
 *
 * <p>手写真实实现（替代 codegen 生成壳），已登记在 {@code tools/codegen/skip-runtime.txt}。
 */
public enum PermissionDefault {

    TRUE("true"),
    FALSE("false"),
    OP("op", "operator"),
    NOT_OP("not op", "not_operator");

    private final String[] names;
    private static final Map<String, PermissionDefault> LOOKUP = new HashMap<>();

    static {
        for (final PermissionDefault value : values()) {
            for (final String name : value.names) {
                LOOKUP.put(name.toLowerCase(Locale.ROOT), value);
            }
        }
    }

    PermissionDefault(final String... names) {
        this.names = names;
    }

    /**
     * 按 OP 状态求该默认值。
     *
     * @param op 该 {@link Permissible} 是否为 OP（来自 {@code ops.json} 的真实值）
     * @return 求值结果
     */
    public boolean getValue(final boolean op) {
        switch (this) {
            case TRUE:
                return true;
            case FALSE:
                return false;
            case OP:
                return op;
            case NOT_OP:
                return !op;
            default:
                // 不可达（enum 穷尽）；抛错而不是返回编造值。
                throw new IllegalStateException("未知 PermissionDefault: " + this);
        }
    }

    /**
     * 按名称解析默认值（不区分大小写；支持 {@code op/operator/not op/not_operator/true/false}）。
     *
     * @param name 名称
     * @return 对应枚举；无法识别返回 {@code null}（与 Bukkit 语义一致，由调用方报错）
     */
    public static PermissionDefault getByName(final String name) {
        if (name == null) {
            return null;
        }
        return LOOKUP.get(name.toLowerCase(Locale.ROOT));
    }

    /** 规范名称（枚举的小写形式，如 {@code "op"} / {@code "not op"}）。 */
    @Override
    public String toString() {
        return names[0];
    }
}
