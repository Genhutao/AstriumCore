package org.bukkit.command;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;

import org.bukkit.Location;

/**
 * task-124：Bukkit 命令基类（手写真实实现，替代 codegen 生成壳）。
 *
 * <p>字段/方法面对齐 Paper 1.21 的 {@code org.bukkit.command.Command} 公开签名，
 * 供按上游 API 编译的插件做二进制链接（{@link #getDescription()}、
 * {@link #getUsage()}、{@link #getPermission()}、{@link #getAliases()} 等）。
 *
 * <p><b>语义</b>（与 Bukkit 一致）：
 * <ul>
 *   <li>{@link #execute} 抽象，由子类实现；{@link #register}/{@link #unregister}
 *       管理 {@code commandMap} 归属，注册后 label/name/aliases 不再可变；</li>
 *   <li>{@link #testPermission} 用 {@code sender.hasPermission(...)} 判定；
 *       权限字符串可用 {@code ;} 分隔多选一；无权限时发默认/自定义提示并返回 false；</li>
 *   <li>{@code broadcastCommandMessage} 需要"服务器广播数据源"（在线玩家 + 控制台），
 *       本运行时没有该数据源，按铁律抛 UOE 说明缺什么（不静默丢弃消息）。</li>
 * </ul>
 *
 * <p><b>未实现</b>：Paper 的 timings 子系统（字段恒为 null，不假装计时；
 * 本运行时没有 Aikar timings 管理器）。
 */
public abstract class Command {

    private String name;
    private String nextLabel;
    private String label;
    private List<String> aliases;
    private List<String> activeAliases;
    private volatile CommandMap commandMap;
    protected String description = "";
    protected String usageMessage = "";
    private volatile String permission;
    private Component permissionMessage;
    /** Paper 的 timings 挂钩：本运行时无 timings 子系统，恒 null（不假装计时）。 */
    public co.aikar.timings.Timing timings;

    /** 无权限时的默认提示（Bukkit 原文）。 */
    private static final Component DEFAULT_PERMISSION_MESSAGE = Component.text(
            "I'm sorry, but you do not have permission to perform this command. "
                    + "Please contact the server administrators if you believe that this is in error.",
            NamedTextColor.RED);
    /** 显式"无提示"哨兵（setPermissionMessage("") 用）。 */
    private static final Component NULL_COMPONENT = Component.empty();

    protected Command(final String name) {
        this(name, "", "/" + name, new ArrayList<String>());
    }

    protected Command(final String name, final String description, final String usageMessage,
                      final List<String> aliases) {
        if (name == null || name.trim().isEmpty()) {
            throw new IllegalArgumentException("Command: name 不能为空");
        }
        this.name = name;
        this.description = (description == null) ? "" : description;
        this.usageMessage = (usageMessage == null) ? "" : usageMessage;
        final List<String> copy = new ArrayList<>();
        if (aliases != null) {
            for (final String alias : aliases) {
                if (alias != null && !alias.trim().isEmpty()) {
                    copy.add(alias);
                }
            }
        }
        this.aliases = copy;
        this.activeAliases = copy;
    }

    // ---------------------------------------------------------------- 执行

    /**
     * 执行命令。
     *
     * @param sender 发送者
     * @param commandLabel 实际输入的标签（别名也按用户输入传入）
     * @param args 参数（不含标签）
     * @return true = 已处理；false = 用法错误
     */
    public abstract boolean execute(CommandSender sender, String commandLabel, String[] args);

    /** Paper timings 名称；无 timings 子系统，返回命令名。 */
    public String getTimingName() {
        return getName();
    }

    /**
     * Tab 补全（基类默认无候选）。{@link PluginCommand} 会覆盖为委托 completer。
     */
    public List<String> tabComplete(final CommandSender sender, final String alias,
                                    final String[] args) throws IllegalArgumentException {
        return Collections.emptyList();
    }

    /** 带位置的补全：默认忽略位置，委托无位置版本。 */
    public List<String> tabComplete(final CommandSender sender, final String alias,
                                    final String[] args, final Location location)
            throws IllegalArgumentException {
        return tabComplete(sender, alias, args);
    }

    // ---------------------------------------------------------------- 名称/别名

    public String getName() {
        return name;
    }

    public boolean setName(final String name) {
        if (isRegistered()) {
            return false;
        }
        if (name == null || name.trim().isEmpty()) {
            throw new IllegalArgumentException("Command.setName: name 不能为空");
        }
        this.name = name;
        return true;
    }

    public String getPermission() {
        return permission;
    }

    public void setPermission(final String permission) {
        if (java.util.Objects.equals(this.permission, permission)) return;
        this.permission = permission;
        if (commandMap instanceof SimpleCommandMap map) map.invalidateCommands();
    }

    /**
     * 权限判定：无 permission 字段 = 人人可用；否则按 {@code ;} 分隔逐个问 sender。
     *
     * <p>数据源：sender 的 {@link org.bukkit.permissions.Permissible} 实现
     * （玩家 = {@code PermissibleBase} + {@code ops.json} OP 数据源；控制台恒有权限）。
     * 无权限时按 Bukkit 语义发送默认/自定义提示并返回 {@code false}。
     */
    public boolean testPermission(final CommandSender target) {
        if (testPermissionSilent(target)) {
            return true;
        }
        final Component message = permissionMessage;
        if (message == null) {
            target.sendMessage(DEFAULT_PERMISSION_MESSAGE);
        } else if (message != NULL_COMPONENT) {
            target.sendMessage(message);
        }
        return false;
    }

    /** 权限判定的静默版（不发送提示）。 */
    public boolean testPermissionSilent(final CommandSender target) {
        final String perm = permission;
        if (perm == null || perm.isEmpty()) {
            return true;
        }
        if (perm.indexOf(';') < 0) return target.hasPermission(perm);
        for (final String part : perm.split(";")) {
            if (target.hasPermission(part)) {
                return true;
            }
        }
        return false;
    }

    public String getLabel() {
        return label;
    }

    public boolean setLabel(final String name) {
        this.nextLabel = name;
        if (!isRegistered()) {
            this.label = name;
            return true;
        }
        return false;
    }

    /** 把命令注册到给定命令表（真实 Bukkit 由 SimpleCommandMap 调用）。 */
    public boolean register(final CommandMap commandMap) {
        if (commandMap == null) {
            throw new IllegalArgumentException("Command.register: commandMap 不能为 null");
        }
        if (!allowChangesFrom(commandMap)) {
            return false;
        }
        if (nextLabel != null) {
            label = nextLabel;
            nextLabel = null;
        }
        this.commandMap = commandMap;
        return true;
    }

    /** 从给定命令表注销。 */
    public boolean unregister(final CommandMap commandMap) {
        if (commandMap == null || !allowChangesFrom(commandMap)) {
            return false;
        }
        this.commandMap = null;
        return true;
    }

    private boolean allowChangesFrom(final CommandMap commandMap) {
        return this.commandMap == null || this.commandMap.equals(commandMap);
    }

    public boolean isRegistered() {
        return commandMap != null;
    }

    public List<String> getAliases() {
        return isRegistered() ? activeAliases : aliases;
    }

    /** 无权限提示（legacy 字符串）；null = 用默认提示。 */
    public String getPermissionMessage() {
        if (permissionMessage == null) {
            return null;
        }
        return LegacyComponentSerializer.legacySection().serialize(permissionMessage);
    }

    public String getDescription() {
        return description;
    }

    public String getUsage() {
        return usageMessage;
    }

    public Command setAliases(final List<String> aliases) {
        final List<String> copy = new ArrayList<>();
        if (aliases != null) {
            for (final String alias : aliases) {
                if (alias != null && !alias.trim().isEmpty()) {
                    copy.add(alias);
                }
            }
        }
        this.aliases = copy;
        if (!isRegistered()) {
            this.activeAliases = copy;
        }
        return this;
    }

    public Command setDescription(final String description) {
        this.description = (description == null) ? "" : description;
        return this;
    }

    public Command setPermissionMessage(final String permissionMessage) {
        if (permissionMessage == null || permissionMessage.isEmpty()) {
            this.permissionMessage = NULL_COMPONENT;
        } else {
            this.permissionMessage = LegacyComponentSerializer.legacySection().deserialize(permissionMessage);
        }
        return this;
    }

    public Command setUsage(final String usage) {
        this.usageMessage = (usage == null) ? "" : usage;
        return this;
    }

    /** Adventure 版无权限提示（null = 默认提示）。 */
    public Component permissionMessage() {
        return permissionMessage;
    }

    /** Adventure 版无权限提示设置（null = 默认提示；{@code Component.empty()} = 不提示）。 */
    public void permissionMessage(final Component permissionMessage) {
        this.permissionMessage = permissionMessage;
    }

    // ---------------------------------------------------------------- 广播（无数据源）

    public static void broadcastCommandMessage(final CommandSender source, final String message) {
        throw notImplementedBroadcast();
    }

    public static void broadcastCommandMessage(final CommandSender source, final String message,
                                               final boolean sendToSource) {
        throw notImplementedBroadcast();
    }

    public static void broadcastCommandMessage(final CommandSender source, final Component message) {
        throw notImplementedBroadcast();
    }

    public static void broadcastCommandMessage(final CommandSender source, final Component message,
                                               final boolean sendToSource) {
        throw notImplementedBroadcast();
    }

    private static UnsupportedOperationException notImplementedBroadcast() {
        return new UnsupportedOperationException(
                "not implemented: Command.broadcastCommandMessage（缺服务器广播数据源："
                        + "本运行时没有在线玩家/控制台注册表，无法构造 '[/cmd: message]' 广播）");
    }

    @Override
    public String toString() {
        final String currentLabel = getLabel();
        return (currentLabel != null) ? currentLabel : getName();
    }

    /** 是否允许被覆盖（Bukkit 默认 false；SimpleCommandMap 可覆盖）。 */
    public boolean canBeOverriden() {
        return false;
    }

    /** 内部：参数校验辅助（name/alias 非空）。 */
    static String requireText(final String value, final String what) {
        return Objects.requireNonNull(value, what + " 不能为 null");
    }
}
