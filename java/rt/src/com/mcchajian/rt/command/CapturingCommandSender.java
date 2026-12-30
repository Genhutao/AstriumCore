package com.mcchajian.rt.command;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.ComponentLike;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;

import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

/**
 * 网络命令执行用的<b>回执捕获</b>发送者（JNI 命令通道的 Java 侧工具）。
 *
 * <p><b>为什么需要它</b>：C++ 连接线程不能直接执行命令（命令体会写世界/查实体池；
 * Java→C++ 直写通知环是<b>单生产者 tick 线程</b>契约，见 {@code docs/contracts/cmd-ring-v1.md}）。
 * 因此 {@link CommandBridge#executeFromNetwork(long, String)} 把命令入队到 tick 线程派发，
 * 并把命令的<b>真实输出</b>回给 C++，由 C++ 用 {@code Clientbound System Chat(0x77)}
 * 只发给执行者连接（vanilla「回执只给执行者」语义）。
 *
 * <p><b>为什么用 {@link Proxy} 而不是普通包装类</b>：命令执行器（
 * {@code CommandSupport#senderPlayer}、{@code GameModeCommand}、{@code TeleportCommand}…）
 * 通过 {@code sender instanceof Player} 判定"执行者是玩家"，玩家命令（
 * {@code /gamemode <mode>}、{@code /tp x y z}、{@code /spawnpoint}…）才作用到自己身上。
 * 若把 sender 包成非 Player 的发送者，这些命令会退化成"控制台缺目标玩家"。因此本类
 * 生成一个 <b>实现 {@link Player} 接口的动态代理</b>：{@code instanceof Player} 为真，
 * 除 {@code sendMessage} 家族外的所有方法<b>原样委托</b>给真实 {@code McPlayer}（权限、
 * 世界、实体池坐标、背包都是真实数据源），只有消息输出被捕获而不下发。
 *
 * <p><b>线程</b>：只在 tick 线程（{@link CommandBridge#processPending(long)}）创建/使用；
 * 直接执行插件命令时临时将当前回执绑定到真实玩家，退出回调即恢复此前的绑定。
 *
 * <p><b>回执上限</b>：单条 {@value #MAX_LINE_CHARS} 字符、最多 {@value #MAX_LINES} 行、
 * 合计 {@value #MAX_TOTAL_CHARS} 字符（超出明确截断标记 {@code ...(truncated)}）——
 * 防止插件用巨量输出撑爆 System Chat 包（每条回执独立成包）。
 */
public final class CapturingCommandSender implements InvocationHandler {

    /** 单条回执上限（字符）。 */
    static final int MAX_LINE_CHARS = 4096;
    /** 回执行数上限。 */
    static final int MAX_LINES = 64;
    /** 回执总字符上限。 */
    static final int MAX_TOTAL_CHARS = 32768;

    private static final ThreadLocal<CapturingCommandSender> ACTIVE_PLUGIN = new ThreadLocal<>();
    private final CommandSender base;
    private boolean network;
    /**
     * 捕获到的输出行。用同步包装：命令体可能把 sender 交给异步任务（插件常见），
     * 异步回调里的 sendMessage 也必须是安全的（tick 线程之外的追加不破坏列表）。
     */
    private final List<String> lines =
            java.util.Collections.synchronizedList(new ArrayList<String>());
    private int totalChars = 0;
    private boolean truncated = false;
    private CommandSender proxy;

    private CapturingCommandSender(final CommandSender base) {
        this.base = base;
    }

    /**
     * 为给定真实发送者创建捕获器（{@link #proxy()} 是命令执行器实际收到的 sender）。
     *
     * @param base 真实发送者（玩家 → Player 动态代理；控制台 → CommandSender 动态代理）
     * @return 捕获器（永不为 null）
     */
    public static CapturingCommandSender of(final CommandSender base) {
        if (base == null) {
            throw new IllegalArgumentException("CapturingCommandSender.of: base 不能为 null");
        }
        final CapturingCommandSender handler = new CapturingCommandSender(base);
        final boolean player = base instanceof Player;
        final Class<?> iface = player ? Player.class : CommandSender.class;
        handler.proxy = newProxy(iface, handler);
        return handler;
    }

    static CapturingCommandSender forNetwork(CommandSender base) {
        var capture = of(base);
        capture.network = true;
        return capture;
    }

    /**
     * Plugins retain the sender, use identity comparisons and pass it to other APIs.
     * Bind synchronous replies only for a direct network dispatch. In particular,
     * keep execution contexts with substituted location or permissions intact.
     */
    public static boolean executePlugin(CommandExecutor target, CommandSender sender,
                                        Command command, String label, String[] args) {
        if (!(sender instanceof Player) || !Proxy.isProxyClass(sender.getClass())
                || !(Proxy.getInvocationHandler(sender) instanceof CapturingCommandSender capture)
                || !capture.network || !(capture.base instanceof com.mcchajian.rt.bukkit.McPlayer)) {
            return target.onCommand(sender, command, label, args);
        }
        CapturingCommandSender previous = ACTIVE_PLUGIN.get();
        ACTIVE_PLUGIN.set(capture);
        try {
            return target.onCommand(capture.base, command, label, args);
        } finally {
            if (previous == null) ACTIVE_PLUGIN.remove();
            else ACTIVE_PLUGIN.set(previous);
        }
    }

    public static boolean captureReply(Player sender, String message) {
        var active = ACTIVE_PLUGIN.get();
        if (active == null || active.base != sender) return false;
        active.add(message);
        return true;
    }

    public static boolean captureReply(Player sender, Component message) {
        var active = ACTIVE_PLUGIN.get();
        if (active == null || active.base != sender) return false;
        active.add(plain(message));
        return true;
    }

    /** Unwrap only our network reply wrapper when a command needs the target's native identity.
     * Keep using the original sender for replies, permissions and command execution. */
    public static Player unwrapPlayer(final Player player) {
        if (player != null && Proxy.isProxyClass(player.getClass())
                && Proxy.getInvocationHandler(player) instanceof CapturingCommandSender capture
                && capture.base instanceof Player base) return base;
        return player;
    }

    private static CommandSender newProxy(Class<?> type, InvocationHandler handler) {
        return (CommandSender) Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type}, handler);
    }

    /** Resolve both command sender proxy shapes before accepting network commands. */
    public static void prepareNetworkDispatch() {
        InvocationHandler unused = (proxy, method, args) -> { throw new AssertionError(method); };
        newProxy(Player.class, unused);
        newProxy(CommandSender.class, unused);
    }

    /** 命令执行器看到的 sender（{@code instanceof Player} 与真实发送者族一致）。 */
    public CommandSender proxy() {
        return this.proxy;
    }

    /** 捕获到的输出行（同步包装列表；tick 线程内顺序追加，异步回调可安全追加）。 */
    public List<String> lines() {
        return this.lines;
    }

    /**
     * 回执文本：捕获行以 {@code '\n'} 连接（无输出 = 空串）。
     *
     * @return UTF-8 文本（可能为空串，永不为 null）
     */
    public String reply() {
        synchronized (this.lines) {
            if (this.lines.isEmpty()) {
                return "";
            }
            final StringBuilder text =
                    new StringBuilder(this.totalChars + 8 * this.lines.size());
            for (int i = 0; i < this.lines.size(); i++) {
                if (i > 0) {
                    text.append('\n');
                }
                text.append(this.lines.get(i));
            }
            return text.toString();
        }
    }

    /** 是否触发了截断（诊断/日志）。 */
    boolean truncated() {
        return this.truncated;
    }

    /** 被委托的真实发送者（诊断/日志）。 */
    CommandSender base() {
        return this.base;
    }

    // ------------------------------------------------------------------
    //  动态代理：sendMessage 家族捕获，其余方法原样委托真实对象
    // ------------------------------------------------------------------

    @Override
    public Object invoke(final Object ignored, final Method method, final Object[] args)
            throws Throwable {
        if (method == null) {
            return null;
        }
        if ("sendMessage".equals(method.getName())) {
            capture(args);
            return null;  // 命令输出只回给 C++（由 native 发 System Chat），不在这里下发
        }
        try {
            return method.invoke(this.base, args);
        } catch (final InvocationTargetException wrapped) {
            throw wrapped.getCause();
        }
    }

    /** 从 sendMessage 的参数里取可读文本（String / String[] / Component / ComponentLike）。 */
    private void capture(final Object[] args) {
        if (args == null || args.length == 0) {
            return;
        }
        for (final Object arg : args) {
            if (arg instanceof String) {
                add((String) arg);
            } else if (arg instanceof String[]) {
                final String[] linesArg = (String[]) arg;
                for (final String line : linesArg) {
                    add(line);
                }
            } else if (arg instanceof Component) {
                add(plain((Component) arg));
            } else if (arg instanceof ComponentLike) {
                final Component component = ((ComponentLike) arg).asComponent();
                if (component != null) {
                    add(plain(component));
                }
            }
        }
    }

    private static String plain(final Component component) {
        return (component == null) ? null
                : PlainTextComponentSerializer.plainText().serialize(component);
    }

    /** 追加一行（超限截断并记录截断标记；null/空行忽略）。 */
    private void add(final String raw) {
        if (raw == null || raw.isEmpty()) {
            return;
        }
        synchronized (this.lines) {
            if (this.lines.size() >= MAX_LINES) {
                this.truncated = true;
                return;
            }
            String line = raw;
            if (line.length() > MAX_LINE_CHARS) {
                line = line.substring(0, MAX_LINE_CHARS) + "...(truncated)";
                this.truncated = true;
            }
            if (this.totalChars + line.length() > MAX_TOTAL_CHARS) {
                final int room = MAX_TOTAL_CHARS - this.totalChars;
                if (room <= 0) {
                    this.truncated = true;
                    return;
                }
                line = line.substring(0, room) + "...(truncated)";
                this.truncated = true;
            }
            this.lines.add(line);
            this.totalChars += line.length();
        }
    }
}
