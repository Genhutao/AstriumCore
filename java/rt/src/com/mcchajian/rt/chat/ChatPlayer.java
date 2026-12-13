package com.mcchajian.rt.chat;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.util.UUID;

import net.kyori.adventure.identity.Identity;
import net.kyori.adventure.text.Component;

import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.permissions.PermissibleBase;
import org.bukkit.permissions.Permission;

import com.mcchajian.rt.permission.OpsOperator;

/**
 * 连接级 {@link Player} 句柄（聊天事件专用真实句柄）。
 *
 * <p><b>来源</b>：C++ native 在派发聊天时把“发送者 + 接收者”的
 * {@code (entity_id, name)} 传入 {@link ChatBridge}，本类据此创建句柄。身份、名字、
 * 离线 UUID（{@code UUID.nameUUIDFromBytes("OfflinePlayer:" + name)}，真实 Bukkit 的
 * 离线玩家 UUID 算法）、OP/权限查询都是<b>真实数据</b>。
 *
 * <p><b>能力边界（不伪造）</b>：没有网络写通道，故 {@code sendMessage/kick/...}
 * 抛 {@link UnsupportedOperationException}（消息写明缺什么）；坐标/背包等 per-connection
 * 状态 Java 侧无数据源，同样抛 UOE。身份类方法（{@code getName/getUniqueId/isOnline/
 * getPlayer/displayName/name/identity/权限}）真实可用，足以支撑聊天事件监听器
 * 的常规用法（改名、按名过滤、按权限过滤、从 recipients/viewers 移除）。
 *
 * <p>本类不是 {@code McPlayer}（全局合成玩家）：{@code McPlayer} 构造会向 C++ 实体池
 * 分配槽位且名字固定，不能代表“每个真实连接”。聊天句柄只做连接级视图，
 * 不占用实体池。
 */
public final class ChatPlayer implements ChatParticipant {

    private final long id;
    private final String name;
    private final UUID uuid;
    private final Player proxy;
    /** 真实权限对象（懒初始化；数据源 ops.json）。 */
    private volatile PermissibleBase permissible;

    private ChatPlayer(final long id, final String name) {
        this.id = id;
        this.name = name;
        this.uuid = offlineUuid(name);
        this.proxy = newProxy(new Handler(this));
    }

    private static Player newProxy(InvocationHandler handler) {
        return (Player) Proxy.newProxyInstance(Player.class.getClassLoader(),
                new Class<?>[] {Player.class, ChatParticipant.class}, handler);
    }

    /** Resolve the proxy class and its method table before the first chat dispatch. */
    public static void prepareNetworkDispatch() {
        newProxy((proxy, method, args) -> { throw new AssertionError(method); });
    }

    /**
     * 创建一个连接级 Player 句柄。
     *
     * @param id   C++ {@code PlaySlot::entity_id}（身份键）
     * @param name C++ {@code PlaySlot::name}（真实玩家名）
     * @return 实现 {@link Player} 与 {@link ChatParticipant} 的句柄
     */
    public static Player create(final long id, final String name) {
        return wrap(id, name).proxy;
    }

    /** 包内：构造持有实例（不额外造 Player 代理语义差异；身份由连接键决定）。 */
    static ChatPlayer wrap(final long id, final String name) {
        return new ChatPlayer(id, (name == null) ? "" : name);
    }

    /** 包内：真实 {@link Player} 代理。 */
    Player asPlayer() {
        return proxy;
    }

    /** 取任意句柄的连接键；非聊天句柄回退 0（调用方据此判“无法比较身份”）。 */
    public static long idOf(final Object handle) {
        if (handle instanceof ChatParticipant) {
            return ((ChatParticipant) handle).chatId();
        }
        return 0L;
    }

    @Override
    public long chatId() {
        return id;
    }

    @Override
    public String participantName() {
        return name;
    }

    private PermissibleBase permissible() {
        PermissibleBase local = permissible;
        if (local == null) {
            synchronized (this) {
                local = permissible;
                if (local == null) {
                    local = new PermissibleBase(new OpsOperator(name, uuid));
                    permissible = local;
                }
            }
        }
        return local;
    }

    @Override
    public boolean equals(final Object other) {
        return other instanceof ChatParticipant && ((ChatParticipant) other).chatId() == id;
    }

    @Override
    public int hashCode() {
        return Long.hashCode(id);
    }

    @Override
    public String toString() {
        return name + "(chat:" + id + ")";
    }

    /** 真实 Bukkit 离线玩家 UUID 算法（可自测）。 */
    static UUID offlineUuid(final String name) {
        return UUID.nameUUIDFromBytes(
                ("OfflinePlayer:" + name).getBytes(StandardCharsets.UTF_8));
    }

    /** {@link Player} 代理的调用处理器：真实身份/权限 + 其余 UOE。 */
    private static final class Handler implements InvocationHandler {

        private static final Method NAME;
        private static final Method DISPLAY_NAME;
        private static final Method IDENTITY;

        static {
            try {
                NAME = Player.class.getMethod("name");
                DISPLAY_NAME = Player.class.getMethod("displayName");
                IDENTITY = Player.class.getMethod("identity");
            } catch (ReflectiveOperationException e) {
                throw new ExceptionInInitializerError(e);
            }
        }

        private final ChatPlayer owner;

        Handler(final ChatPlayer owner) {
            this.owner = owner;
        }

        @Override
        public Object invoke(final Object proxy, final Method method, final Object[] args)
                throws Throwable {
            final String m = method.getName();
            switch (m) {
                case "equals":
                    return args != null && args.length == 1 && owner.equals(args[0]);
                case "hashCode":
                    return owner.hashCode();
                case "toString":
                    return owner.toString();
                case "chatId":
                    return owner.id;
                case "participantName":
                case "getName":
                    return owner.name;
                case "getUniqueId":
                    return owner.uuid;
                case "getPlayer":
                    return proxy;
                case "isOnline":
                    return Boolean.TRUE;
                case "isOp":
                    return owner.permissible().isOp();
                case "hasPermission":
                    if (args != null && args.length >= 1 && args[0] instanceof String) {
                        return owner.permissible().hasPermission((String) args[0]);
                    }
                    if (args != null && args.length >= 1 && args[0] instanceof Permission) {
                        return owner.permissible().hasPermission((Permission) args[0]);
                    }
                    throw new UnsupportedOperationException(
                            "chat recipient handle: hasPermission argument unsupported");
                case "isPermissionSet":
                    if (args != null && args.length >= 1 && args[0] instanceof String) {
                        return owner.permissible().isPermissionSet((String) args[0]);
                    }
                    if (args != null && args.length >= 1 && args[0] instanceof Permission) {
                        return owner.permissible().isPermissionSet((Permission) args[0]);
                    }
                    throw new UnsupportedOperationException(
                            "chat recipient handle: isPermissionSet argument unsupported");
                case "getServer":
                    return Bukkit.getServer();
                case "sendMessage":
                case "sendRawMessage":
                    throw new UnsupportedOperationException(
                            "not implemented: chat recipient Player.sendMessage"
                                    + "（缺 Java→网络发送通道：聊天广播由 C++ System Chat 统一发送）");
                default:
                    break;
            }
            if (method.equals(NAME) || method.equals(DISPLAY_NAME)) {
                return Component.text(owner.name);
            }
            if (method.equals(IDENTITY)) {
                return Identity.identity(owner.uuid);
            }
            // 接口 default 方法：执行真实默认实现（Java 16+ InvocationHandler.invokeDefault）。
            if (method.isDefault()) {
                try {
                    return InvocationHandler.invokeDefault(proxy, method, args);
                } catch (final UnsupportedOperationException uoe) {
                    // 生成壳里的 default 方法本身是 athrow stub：如实抛出原始异常
                    throw uoe;
                } catch (final Throwable ignored) {
                    // 默认实现不可用：落入下面的显式 UOE
                }
            }
            throw new UnsupportedOperationException(
                    "not implemented: chat recipient Player." + m
                            + "（连接级聊天句柄只提供身份/权限；该能力无 Java 侧数据源，"
                            + "不返回编造值）");
        }
    }
}
