package com.mcchajian.rt.permission;

import java.util.UUID;

import org.bukkit.permissions.ServerOperator;

/**
 * 以 {@link OpsJsonSource}（{@code ops.json}）为数据源的 {@link ServerOperator}。
 *
 * <p>玩家/控制台等 {@link org.bukkit.permissions.Permissible} 通过它把
 * {@code isOp()} 委托给真实的 OP 数据源；{@code setOp} 写入进程内 OP 表
 * （持久化边界见 {@link OpsJsonSource#setOp(String, UUID, boolean)}）。
 *
 * <p>手写真实实现（P<em>权限系统</em>）。
 */
public final class OpsOperator implements ServerOperator {

    private final String name;
    private final String lookupName;
    private final UUID uuid;

    /**
     * @param name 玩家名（用于按名字匹配 ops.json；可为 null 表示仅按 UUID）
     * @param uuid 玩家 UUID（可为 null 表示仅按名字）
     */
    public OpsOperator(final String name, final UUID uuid) {
        this.name = name;
        this.lookupName = name == null ? null : name.toLowerCase(java.util.Locale.ROOT);
        this.uuid = uuid;
    }

    public String getName() {
        return name;
    }

    public UUID getUniqueId() {
        return uuid;
    }

    @Override
    public boolean isOp() {
        return PermissionService.ops().isOpCanonical(lookupName, uuid);
    }

    @Override
    public void setOp(final boolean value) {
        PermissionService.setOp(name, uuid, value);
    }

    @Override
    public String toString() {
        return "OpsOperator{name=" + name + ", uuid=" + uuid + "}";
    }
}
