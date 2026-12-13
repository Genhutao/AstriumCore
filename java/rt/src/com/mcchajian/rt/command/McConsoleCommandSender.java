package com.mcchajian.rt.command;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import net.kyori.adventure.audience.MessageType;
import net.kyori.adventure.identity.Identity;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;

import org.bukkit.Bukkit;
import org.bukkit.Server;
import org.bukkit.command.CommandSender;
import org.bukkit.command.ConsoleCommandSender;
import org.bukkit.conversations.Conversation;
import org.bukkit.conversations.ConversationAbandonedEvent;
import org.bukkit.permissions.Permission;
import org.bukkit.permissions.PermissionAttachment;
import org.bukkit.permissions.PermissionAttachmentInfo;
import org.bukkit.plugin.Plugin;

/**
 * task-124：<b>真实控制台命令发送者</b>（{@code org.bukkit.command.ConsoleCommandSender} 的实现）。
 *
 * <p>这是 "CommandSender 已有壳 → 补真实实现" 的落地：消息真实输出到宿主 stdout，
 * 并保留最近 {@value #CAPTURE_MAX} 条供诊断/探针核对。
 *
 * <p><b>权限语义（真实数据源，见 {@code org.bukkit.permissions}）</b>：
 * <ul>
 *   <li>Bukkit 的固定语义是"控制台 = OP，恒有权限"——本类据此让
 *       {@code hasPermission}/{@code isPermissionSet} 恒 true，{@code isOp} 恒 true；</li>
 *   <li>权限附件（{@code addAttachment}/{@code removeAttachment}/
 *       {@code getEffectivePermissions}）委托给真实
 *       {@link org.bukkit.permissions.PermissibleBase}（内建 vanilla 命令权限表 +
 *       OP 默认桶），返回的是真实计算出的条目，不是空集/编造值；</li>
 *   <li>{@code setOp} 与 Bukkit 一致：控制台的 OP 状态不可变更（明确 UOE，不是缺数据源）；</li>
 *   <li>对话（Conversable）子系统未实现，相关方法抛 UOE / 空操作（{@code isConversing=false}）。</li>
 * </ul>
 */
public final class McConsoleCommandSender implements ConsoleCommandSender {

    /** 控制台发送者名字（Bukkit 惯例 "CONSOLE"）。 */
    public static final String DEFAULT_NAME = "CONSOLE";

    /** 诊断用消息环形缓存容量。 */
    public static final int CAPTURE_MAX = 64;

    private final String name;
    private final List<String> captured = new ArrayList<>();
    private final CommandSender.Spigot spigot = new CommandSender.Spigot(this);

    public McConsoleCommandSender() {
        this(DEFAULT_NAME);
    }

    public McConsoleCommandSender(final String name) {
        this.name = (name == null || name.trim().isEmpty()) ? DEFAULT_NAME : name.trim();
    }

    // ---------------------------------------------------------------- 消息

    @Override
    public void sendMessage(final String message) {
        if (message == null) {
            return;
        }
        synchronized (captured) {
            captured.add(message);
            if (captured.size() > CAPTURE_MAX) {
                captured.remove(0);
            }
        }
        // 真实控制台输出（宿主 stdout；宿主后续可接 stdin 命令输入再分发到这里）
        System.out.println(message);
    }

    @Override
    public void sendMessage(final String... messages) {
        if (messages == null) {
            return;
        }
        for (final String message : messages) {
            sendMessage(message);
        }
    }

    @Override
    public void sendMessage(final UUID sender, final String message) {
        sendMessage(message);
    }

    @Override
    public void sendMessage(final UUID sender, final String... messages) {
        sendMessage(messages);
    }

    /** Adventure 组件消息：保留 § 颜色码后走文本路径（无客户端聊天包渲染）。 */
    @Override
    public void sendMessage(final Identity source, final Component message, final MessageType type) {
        if (message == null) {
            return;
        }
        sendMessage(LegacyComponentSerializer.legacySection().serialize(message));
    }

    // ---------------------------------------------------------------- 身份

    @Override
    public Server getServer() {
        return Bukkit.getServer();
    }

    @Override
    public String getName() {
        return name;
    }

    @Override
    public Component name() {
        return Component.text(name);
    }

    @Override
    public CommandSender.Spigot spigot() {
        return spigot;
    }

    // ---------------------------------------------------------------- 权限（控制台=OP 固定语义）
    //
    // 控制台在 Bukkit 的固定语义：isOp()=true、hasPermission/isPermissionSet 恒 true
    // （这是"控制台=OP"的语义，不是伪造数据源）。权限附件仍按真实 PermissibleBase 存储，
    // 因此 getEffectivePermissions() 返回的是真实计算出的默认权限 + 附件，不是空集/编造。

    /** 懒初始化的真实权限对象（构造期可能早于 Bukkit.setServer，故延迟到首次使用）。 */
    private volatile org.bukkit.permissions.PermissibleBase permissible;

    private org.bukkit.permissions.PermissibleBase permissible() {
        org.bukkit.permissions.PermissibleBase local = permissible;
        if (local == null) {
            synchronized (this) {
                local = permissible;
                if (local == null) {
                    local = new org.bukkit.permissions.PermissibleBase(new ConsoleOperator());
                    permissible = local;
                }
            }
        }
        return local;
    }

    /** 控制台的 {@link org.bukkit.permissions.ServerOperator}：恒为 OP，且不可变更。 */
    private static final class ConsoleOperator implements org.bukkit.permissions.ServerOperator {
        @Override
        public boolean isOp() {
            return true;
        }

        @Override
        public void setOp(final boolean value) {
            throw new UnsupportedOperationException(
                    "Cannot change operator status of server console");
        }
    }

    @Override
    public boolean isPermissionSet(final String name) {
        return true;
    }

    @Override
    public boolean isPermissionSet(final Permission perm) {
        return true;
    }

    @Override
    public boolean hasPermission(final String name) {
        // Bukkit 固定语义：控制台 = OP，恒有权限（不是伪造的权限数据源）。
        return true;
    }

    @Override
    public boolean hasPermission(final Permission perm) {
        return true;
    }

    @Override
    public PermissionAttachment addAttachment(final Plugin plugin, final String name,
                                              final boolean value) {
        return permissible().addAttachment(plugin, name, value);
    }

    @Override
    public PermissionAttachment addAttachment(final Plugin plugin) {
        return permissible().addAttachment(plugin);
    }

    @Override
    public PermissionAttachment addAttachment(final Plugin plugin, final String name,
                                              final boolean value, final int ticks) {
        return permissible().addAttachment(plugin, name, value, ticks);
    }

    @Override
    public PermissionAttachment addAttachment(final Plugin plugin, final int ticks) {
        return permissible().addAttachment(plugin, ticks);
    }

    @Override
    public void removeAttachment(final PermissionAttachment attachment) {
        permissible().removeAttachment(attachment);
    }

    @Override
    public void recalculatePermissions() {
        permissible().recalculatePermissions();
    }

    @Override
    public Set<PermissionAttachmentInfo> getEffectivePermissions() {
        return permissible().getEffectivePermissions();
    }

    @Override
    public boolean isOp() {
        return true;
    }

    @Override
    public void setOp(final boolean value) {
        // 与 Bukkit 一致：控制台的 OP 状态不可变更
        throw new UnsupportedOperationException(
                "Cannot change operator status of server console");
    }

    // ---------------------------------------------------------------- 对话（Conversable）

    @Override
    public boolean isConversing() {
        return false;
    }

    @Override
    public void acceptConversationInput(final String input) {
        throw notImplementedConversation("acceptConversationInput");
    }

    @Override
    public boolean beginConversation(final Conversation conversation) {
        throw notImplementedConversation("beginConversation");
    }

    @Override
    public void abandonConversation(final Conversation conversation) {
        // 控制台从不进入对话 → 无可放弃，空操作正确。
    }

    @Override
    public void abandonConversation(final Conversation conversation,
                                    final ConversationAbandonedEvent details) {
        abandonConversation(conversation);
    }

    @Override
    public void sendRawMessage(final String message) {
        sendMessage(message);
    }

    @Override
    public void sendRawMessage(final UUID sender, final String message) {
        sendMessage(sender, message);
    }

    private static UnsupportedOperationException notImplementedConversation(final String what) {
        return new UnsupportedOperationException(
                "not implemented: ConsoleCommandSender." + what
                        + "（缺对话（Conversation）子系统）");
    }

    // ---------------------------------------------------------------- 诊断

    /**
     * 最近捕获的消息快照（诊断/探针用；只读，最多 {@value #CAPTURE_MAX} 条，按时间顺序）。
     *
     * <p>不是 Bukkit API；只给运行时探针核对"命令真的把消息发出来了"。
     */
    public List<String> capturedMessages() {
        synchronized (captured) {
            return Collections.unmodifiableList(new ArrayList<>(captured));
        }
    }

    /** 清空捕获缓存（诊断用）。 */
    public void clearCapturedMessages() {
        synchronized (captured) {
            captured.clear();
        }
    }

    @Override
    public String toString() {
        return "McConsoleCommandSender{" + name + "}";
    }
}
