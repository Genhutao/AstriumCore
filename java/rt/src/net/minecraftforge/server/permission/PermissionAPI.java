package net.minecraftforge.server.permission;

/**
 * 权限 API（真实 Forge 类名 {@code net.minecraftforge.server.permission.PermissionAPI}）。
 *
 * <p>真实 Forge 形态：静态 {@code setPermissionHandler(IPermissionHandler)} /
 * {@code getPermissionHandler()} / {@code checkPermission(PermissionNode, IPlayerContext)}
 * 委托给可插拔 handler。本实现没有 {@code PermissionNode}/{@code IPlayerContext} 影子类，
 * 因此以"节点字符串 + 玩家句柄"做等价最小面：handler 未注册时按 defaultValue 返回，
 * <b>不伪造</b>"有权限"。</p>
 *
 * <p>与 Bukkit 权限系统（{@code Permissible}）的语义差异属平台差异（见
 * {@code docs/比对范围界定-三端交集.md} §5.2 #9）；本类只提供 Forge 侧查询入口。</p>
 */
public final class PermissionAPI {

    /** 权限判定 handler（真实 Forge {@code IPermissionHandler} 的等价最小面）。 */
    public interface PermissionHandler {

        /**
         * 判定某玩家是否拥有权限节点。
         *
         * @param node         权限节点（如 {@code minecraft.command.gamemode}）
         * @param player       玩家句柄（可为 null = 控制台/无上下文）
         * @param defaultValue 无 handler/无结论时的默认值
         * @return 判定结果
         */
        boolean checkPermission(String node, Object player, boolean defaultValue);
    }

    private static volatile PermissionHandler handler;

    private PermissionAPI() {
    }

    /** 注册/替换权限 handler（真实 Forge 同语义）。 */
    public static void setPermissionHandler(final PermissionHandler permissionHandler) {
        handler = permissionHandler;
    }

    /** 当前 handler；未注册返回 null（真实 Forge 会返回默认 handler，本实现如实返回 null）。 */
    public static PermissionHandler getPermissionHandler() {
        return handler;
    }

    /** 判定权限；未注册 handler 时返回 defaultValue（不伪造有权限）。 */
    public static boolean checkPermission(final Object player, final String node,
                                          final boolean defaultValue) {
        if (node == null) {
            return defaultValue;
        }
        final PermissionHandler current = handler;
        if (current == null) {
            return defaultValue;
        }
        return current.checkPermission(node, player, defaultValue);
    }

    /** 判定权限（默认 false）。 */
    public static boolean checkPermission(final Object player, final String node) {
        return checkPermission(player, node, false);
    }
}
