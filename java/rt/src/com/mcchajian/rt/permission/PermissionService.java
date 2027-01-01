package com.mcchajian.rt.permission;

import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 权限系统的接线门面：把 OP 数据源（{@code ops.json}）与权限组（{@code permissions.yml}）
 * 连到运行时。
 *
 * <p>职责单一：<b>OP 数据源与权限组的懒加载/缓存/写回入口</b>。权限注册表/附件/继承都在
 * {@code org.bukkit.permissions} 里，数据源只在第一次需要时读取（默认运行不产生任何
 * {@code [perm]} 日志，既有默认输出不变）。
 *
 * <p>写回：{@link #setOp}/{@link #addOp}/{@link #removeOp} 都落到
 * {@link OpsJsonSource#setOp} —— 原子写 {@code ops.json}、保留未知字段、跨实例 mutex。
 *
 * <p>手写真实实现（P<em>权限系统</em> / L-P2-06）。
 */
public final class PermissionService {

    private static final Object LOCK = new Object();

    private static volatile OpsJsonSource ops;
    private static volatile PermissionsYml groups;

    /** Senders exposing this stamp can invalidate cached command lists immediately. */
    public interface Revisioned {
        long commandPermissionRevision();
    }

    private PermissionService() {
    }

    // ------------------------------------------------------------------
    // OP 数据源
    // ------------------------------------------------------------------

    /**
     * 当前 OP 数据源（懒加载：系统属性 → 环境变量 → 默认 {@code ./ops.json}）。
     *
     * <p>文件不存在时返回 {@link OpsJsonSource.Status#UNCONFIGURED} 数据源并打印一次
     * 明确日志；文件存在但非法时抛 {@link OpsJsonSource.OpsJsonException}（不静默）。
     */
    public static OpsJsonSource ops() {
        OpsJsonSource local = ops;
        if (local == null) {
            synchronized (LOCK) {
                local = ops;
                if (local == null) {
                    local = OpsJsonSource.loadFromConfiguration();
                    ops = local;
                }
            }
        }
        return local;
    }

    /** 重新加载 OP 数据源（运维改完 ops.json 后调用；解析失败会抛异常且保留旧实例）。 */
    public static OpsJsonSource reload() {
        final OpsJsonSource fresh = OpsJsonSource.loadFromConfiguration();
        synchronized (LOCK) {
            ops = fresh;
        }
        return fresh;
    }

    /** 注入/替换 OP 数据源（测试与宿主接线用）。 */
    public static void install(final OpsJsonSource source) {
        if (source == null) {
            throw new IllegalArgumentException("OpsJsonSource cannot be null");
        }
        synchronized (LOCK) {
            ops = source;
        }
    }

    /** OP 数据源是否已配置（真实 ops.json 存在且加载成功）。 */
    public static boolean isConfigured() {
        return ops().isConfigured();
    }

    /** 是否为 OP（真实查询 {@code ops.json}；未配置时 false 且已有日志说明）。 */
    public static boolean isOp(final String name, final UUID uuid) {
        return ops().isOp(name, uuid);
    }

    /** 设置 OP 并<b>原子写回</b> {@code ops.json}（进程内与磁盘同时生效）。 */
    public static void setOp(final String name, final UUID uuid, final boolean value) {
        ops().setOp(name, uuid, value);
    }

    /** 加入管理员名单（level 4，写回 {@code ops.json}）。 */
    public static void addOp(final String name, final UUID uuid) {
        ops().addOp(name, uuid);
    }

    /** 从管理员名单移除（写回 {@code ops.json}）。 */
    public static void removeOp(final String name, final UUID uuid) {
        ops().removeOp(name, uuid);
    }

    /** 当前全部 OP 条目（真实 {@code ops.json} 快照；供 {@code Server#getOperators}）。 */
    public static List<OpsJsonSource.Entry> getOpEntries() {
        return ops().getEntries();
    }

    // ------------------------------------------------------------------
    // permissions.yml 权限组
    // ------------------------------------------------------------------

    /**
     * 当前权限组数据源（懒加载：系统属性 → 环境变量 → 默认 {@code ./permissions.yml}）。
     *
     * <p>默认路径文件不存在时<b>静默</b>返回未配置数据源（不产生日志，保证默认输出不变）；
     * 存在但语法/继承非法时抛 {@link IllegalStateException}（不静默降级）。
     */
    public static PermissionsYml permissionsYml() {
        PermissionsYml local = groups;
        if (local == null) {
            synchronized (LOCK) {
                local = groups;
                if (local == null) {
                    local = PermissionsYml.loadFromConfiguration();
                    groups = local;
                }
            }
        }
        return local;
    }

    /** 重新加载 {@code permissions.yml}（解析失败抛异常并保留旧实例）。 */
    public static PermissionsYml reloadPermissionsYml() {
        final PermissionsYml fresh = PermissionsYml.loadFromConfiguration();
        synchronized (LOCK) {
            groups = fresh;
        }
        return fresh;
    }

    /** 注入/替换权限组数据源（测试与宿主接线用）。 */
    public static void installPermissionsYml(final PermissionsYml source) {
        if (source == null) {
            throw new IllegalArgumentException("PermissionsYml cannot be null");
        }
        synchronized (LOCK) {
            groups = source;
        }
    }

    /**
     * 按组名取权限组（懒加载 {@code permissions.yml}）。
     *
     * @param name 组名（大小写不敏感；null → null）
     * @return 组；未定义/未配置返回 {@code null}
     */
    public static PermissionGroup getGroup(final String name) {
        return permissionsYml().getGroup(name);
    }

    /** 全部权限组（只读视图）。 */
    public static Map<String, PermissionGroup> getGroups() {
        return permissionsYml().getGroups();
    }

    /** 已加载的权限组数量。 */
    public static int getGroupCount() {
        return permissionsYml().size();
    }

    /**
     * {@code default: true} 组件的有效权限合并（供 {@link org.bukkit.permissions.PermissibleBase}
     * 注入；只读、已缓存）。
     *
     * <p>热路径约束：首次访问会触发 {@code permissions.yml} 懒加载（只读一次文件）；
     * 之后返回缓存的不可变 Map。
     *
     * @return 权限名（小写）→ 布尔值；未配置 permissions.yml 时为空 Map
     */
    public static Map<String, Boolean> defaultGroupPermissions() {
        final PermissionsYml local = groups;
        if (local != null) {
            return local.getDefaultPermissions();
        }
        return loadedGroupDefaults();
    }

    /** 懒加载并返回默认组权限（避免 recalculate 热路径反复读 volatile 两次）。 */
    private static Map<String, Boolean> loadedGroupDefaults() {
        return permissionsYml().getDefaultPermissions();
    }

    /** 未配置时使用的空表（避免每次分配）。 */
    static final Map<String, Boolean> EMPTY_GROUP_PERMISSIONS =
            Collections.<String, Boolean>emptyMap();
}
