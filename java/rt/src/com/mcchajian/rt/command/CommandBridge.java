package com.mcchajian.rt.command;

import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

import com.mcchajian.rt.player.PlayerRegistry;

/**
 * 命令子系统的 <b>JNI 接线点</b>（两个方向都在这一个类）：
 * <ol>
 *   <li><b>补全</b>：网络层收到 {@code Serverbound Command Suggestion} 后调用
 *       {@link #suggestionsPayload(int, int, String)}，拿到 {@code Clientbound Command
 *       Suggestions} 的 payload 字节；</li>
 *   <li><b>执行</b>（P0 用户实测 bug：真实客户端打任何 {@code /命令} 都只回
 *       "命令子系统未就绪"）：网络层收到 {@code Serverbound Chat Command(0x06)} /
 *       {@code '/'} 开头的聊天后调用 {@link #executeFromNetwork(long, String)}，
 *       在 <b>tick 线程</b>派发真实命令并把回执文本回给 C++（见该类注释）。</li>
 * </ol>
 *
 * <p><b>为什么需要这个类</b>：{@link CommandSuggestions} 的编码产物需要经 JNI 交给
 * C++ 网络层；把"取 sender + 计算 + 编码 + 失败兜底"收敛成一个静态方法，native 侧
 * 只做一次 {@code FindClass/GetStaticMethodID/CallStaticObjectMethod}（与
 * {@code com.mcchajian.rt.inventory.InventoryBridge} 同一套 JNI upcall 模式）。
 * 本类的存在不改变默认输出：不被调用时零日志、零副作用。
 *
 * <p><b>协议依据（实测，不是猜的）</b>：{@code paper-1.21.11.jar}（protocol=774）
 * 的 {@code GameProtocols.details().listPackets} dump + {@code javap -p -c} +
 * 真实 {@code STREAM_CODEC} golden bytes，证据见
 * {@code build/tmp/tab-complete/ids_result.txt} / {@code suggest_golden.txt}：
 * <pre>
 *   clientbound 0x0F clientbound/minecraft:command_suggestions
 *   serverbound 0x0E serverbound/minecraft:command_suggestion
 *
 *   serverbound payload = VarInt id + String text        （readUtf(2048)）
 *   clientbound payload = 本类返回值（见 CommandSuggestions#payload）
 * </pre>
 *
 * <p><b>native 侧接线（acceptor.cpp，属 native 写域，本任务不改）</b>：
 * <ol>
 *   <li>{@code play_state.h} 加包 ID 常量：
 *       {@code kPlayClientboundCommandSuggestions = 0x0F}、
 *       {@code kPlayServerboundCommandSuggestion = 0x0E}；</li>
 *   <li>{@code play_state.cpp} 加解析：{@code parse_play_command_suggestion(packet, id, text, why)}
 *       = {@code VarInt id + String(2048)}（严格 UTF-8；非法长度/截断 → false）；</li>
 *   <li>{@code acceptor.cpp} 的 {@code handle_play_packet} 分发 0x0E：解析成功后
 *       <b>JNI upcall</b> {@code com/mcchajian/rt/command/CommandBridge} 的静态方法
 *       {@code suggestionsPayload(int, int, String)}（签名
 *       {@code (IILjava/lang/String;)[B}；第 2 个 int = 该连接的
 *       {@code PlaySlot::entity_id}，Java 侧据此取真实玩家权限视角）
 *       ——附加当前线程（{@code AttachCurrentThread}，与 InventoryBridge 相同的
 *       缓存 global class ref 方式），取回 {@code byte[]}，</li>
 *   <li>把 payload 写成完整帧：{@code VarInt(0x0F) + payload}，再按现有
 *       {@code WriteBuffer::append_frame}（外层 VarInt 帧长）发给该连接；</li>
 *   <li>失败策略：类/方法找不到或 Java 抛异常 → 记一次日志
 *       {@code "[command] command_suggestions NOT WIRED: <reason>"} 并<b>忽略该请求</b>
 *       （不崩连接、不伪造建议）。{@code CommandBridge} 内部已把 Java 侧异常吞掉并
 *       返回合法的空建议 payload，因此正常情况下总有合法回包。</li>
 *   <li>限流（可选但建议）：vanilla 用独立的 tab-complete 线程 + spam 限流；
 *       本运行时可在连接线程内同步执行（单次计算是命令表/权限表的 O(n) 扫描，
 *       上限 1000 条（与 Paper 同量级），微秒级），若担心刷包可按连接做 20 次/秒的简单计数。</li>
 * </ol>
 *
 * <p><b>已知限制（2026-12-11 已收敛）</b>：网络补全的 sender 现在按连接的
 * {@code entity_id} 从 {@link com.mcchajian.rt.player.PlayerRegistry} 取真实
 * {@code McPlayer}（与命令树的权限裁剪同源）；只有连接尚未登记（JVM 启动竞态）时
 * 才返回合法空建议。{@code suggestionsPayload(int, String)} 是控制台视角的
 * 单测/诊断入口，<b>不</b>用于网络。
 *
 * <p>线程安全：静态方法无状态；内部只读命令表与权限表的并发结构。
 */
public final class CommandBridge {

    /** serverbound {@code String text} 的 readUtf 上限（字符数，774 实测）。 */
    private static final int MAX_REQUEST_CHARS = 2048;

    /** 失败日志只打一次（同 InventoryBridge 的 once 语义，避免刷屏）。 */
    private static final AtomicBoolean failureLogged = new AtomicBoolean(false);

    /** 未知连接身份的补全请求日志（只打一次；空建议而不是全量）。 */
    private static final AtomicBoolean unknownSenderLogged = new AtomicBoolean(false);

    private CommandBridge() {
    }

    /**
     * 网络补全入口（JNI；<b>按连接的真实 sender 权限裁剪</b>）。
     *
     * <p>P0 安全（{@code tab_complete} 泄露 OP 命令名）：携带 {@code entityId} 的补全请求
     * 必须用该连接对应的 {@link com.mcchajian.rt.player.PlayerRegistry} 玩家作为权限视角
     * —— 与 {@code declare_commands} 树同源（同一份 {@code canUse} 判定）。身份未知时
     * 返回<b>合法空建议</b>，绝不回退到控制台/全量列表。
     *
     * @param requestId serverbound 请求里的 id（原样回显）
     * @param entityId 该连接的 {@code PlaySlot::entity_id}（&gt;0）
     * @param text 原始输入文本（客户端发送的输入框内容，可带前导 '/'）
     * @return {@code Clientbound Command Suggestions} 的 payload（永不为 null）
     */
    public static byte[] suggestionsPayload(final int requestId, final int entityId,
                                            final String text) {
        final String request = normalize(text);
        final CommandSender sender = (entityId > 0) ? PlayerRegistry.get(entityId) : null;
        if (sender == null) {
            // 未知身份（连接尚未登记进 PlayerRegistry）→ 空建议；不按"未知 = 全量"泄露。
            if (unknownSenderLogged.compareAndSet(false, true)) {
                System.out.println("[command] WARN command suggestions for unknown entity_id="
                        + entityId + " -> empty suggestions (no full-list fallback)");
            }
            return CommandSuggestions.empty(request).payload(requestId);
        }
        try {
            return CommandSuggestions.compute(sender, request).payload(requestId);
        } catch (final Throwable failure) {
            logFailureOnce(failure);
            // 兜底：合法的空建议（range 与正常补全一致），客户端只会清空建议。
            return CommandSuggestions.empty(request).payload(requestId);
        }
    }

    /**
     * 控制台视角的补全 payload（<b>仅供单测/诊断</b>；控制台恒有权限 = 全量列表）。
     *
     * <p><b>不要</b>用于网络连接：那会把 OP 命令名泄露给非 OP 客户端。网络路径必须用
     * {@link #suggestionsPayload(int, int, String)}（按 entityId 取真实玩家）。
     *
     * @param requestId 回显 id
     * @param text 原始输入文本
     * @return payload（永不为 null）
     */
    public static byte[] suggestionsPayload(final int requestId, final String text) {
        final String request = normalize(text);
        try {
            final CommandSender sender = CommandRegistry.consoleSender();
            return CommandSuggestions.compute(sender, request).payload(requestId);
        } catch (final Throwable failure) {
            logFailureOnce(failure);
            return CommandSuggestions.empty(request).payload(requestId);
        }
    }

    /**
     * 便捷入口（单测/诊断用）：直接返回候选文本。
     *
     * @param text 原始输入文本
     * @return 候选文本（不可变；可能为空）
     */
    public static java.util.List<String> suggestionsText(final String text) {
        return CommandSuggestions.compute(CommandRegistry.consoleSender(), normalize(text)).texts();
    }

    /** 请求文本规范化：null → ""；超过 readUtf(2048) 上限的部分截断（协议安全）。 */
    private static String normalize(final String text) {
        if (text == null) {
            return "";
        }
        if (text.length() <= MAX_REQUEST_CHARS) {
            return text;
        }
        return text.substring(0, MAX_REQUEST_CHARS);
    }

    private static void logFailureOnce(final Throwable failure) {
        if (!failureLogged.compareAndSet(false, true)) {
            return;
        }
        String message;
        try {
            message = String.valueOf(failure);
        } catch (final Throwable ignored) {
            message = failure.getClass().getName();
        }
        System.out.println("[command] WARN command suggestions failed, returning empty suggestions: "
                + message);
    }

    // ==================================================================
    //  P0：网络命令执行通道（C++ 连接线程 → Java tick 线程）
    //
    //  native 侧（acceptor.cpp 的 handle_play_chat_command_text）在收到 0x06 /
    //  '/' 开头聊天后调用 executeFromNetwork(entityId, commandLine)：
    //    1) 连接线程入队（本方法）→ 阻塞等待 tick 线程派发（上限 TIMEOUT_MS）；
    //    2) Bootstrap.onTick（tick 线程）调 processPending → 真实命令分发
    //       （SimpleCommandMap：内置执行器 + 插件命令 + 权限检查）；
    //    3) 命令输出被 CapturingCommandSender 捕获 → 回填给连接线程；
    //    4) 连接线程拿到文本 → C++ 用 Clientbound System Chat(0x77) 只发给执行者。
    //
    //  为什么绝不能在连接线程直接执行：命令体会写世界/实体池，而本运行时的
    //  Java→C++ 直写通知环是【单生产者 tick 线程】契约（docs/contracts/cmd-ring-v1.md §2）。
    //  tick 线程执行 = 与 ChatBridge 的聊天事件派发完全一致的线程模型。
    //
    //  返回值协议（native 逐字实现）：
    //    null   = 未执行（tick 线程未运行/超时/队列满）→ C++ 如实回"未执行"，不伪造
    //    ""     = 已执行但无输出（如 /say 只广播）→ C++ 不回执，也不假装执行
    //    "<lines>" = 已执行 + 回执文本（多行用 '\n' 分隔，C++ 每条一行 System Chat）
    // ==================================================================

    /** 连接线程等待 tick 线程执行命令的上限（毫秒）。 */
    static final long COMMAND_TIMEOUT_MS = 1000L;
    /** 超时后"已被消费者取走"时再等一点拿回结果的上限（毫秒）。
     *  第 158 轮（round 114）：1000→6000。长命令（如 /roguelike dungeon here 实测
     *  在负载下 ~1.2–2.5s，会跨越 1s 首等+1s 宽限）此前会在已被 tick 线程执行后仍
     *  返回 null（native 报"未执行"），客户端/探针重试导致同一命令执行两遍；放宽
     *  宽限，等正在执行的命令完成并返回真实回执。 */
    static final long COMMAND_LATE_GRACE_MS = 6000L;
    /** 未处理命令上限（防止 tick 长时间未运行导致无界堆积）。 */
    static final int COMMAND_MAX_PENDING = 128;
    /** 每个 tick 最多执行的命令数（限流；命令频率远低于聊天，32 足够）。 */
    static final int COMMAND_TICK_BATCH = 32;
    /** 明细日志条数上限（之后只计数，避免命令刷屏刷爆宿主 stdout）。 */
    static final int COMMAND_DETAIL_LOGS = 16;

    /** 待执行命令队列（native 连接线程生产，tick 线程消费）。 */
    private static final ConcurrentLinkedQueue<NetworkCommand> COMMAND_PENDING =
            new ConcurrentLinkedQueue<NetworkCommand>();
    /** 队列长度（含正在等待的命令）。 */
    private static final AtomicInteger COMMAND_PENDING_COUNT = new AtomicInteger();
    /** 已执行命令总数（诊断/汇总）。 */
    private static final AtomicLong COMMAND_EXECUTED = new AtomicLong();
    /** 因超时/队列满而未执行的命令总数（诊断）。 */
    private static final AtomicLong COMMAND_NOT_EXECUTED = new AtomicLong();
    /** 明细日志条数（限流）。 */
    private static final AtomicLong COMMAND_LOGGED = new AtomicLong();

    /**
     * 执行一条网络命令——<b>native JNI 入口</b>（C++ 连接线程调用）。
     *
     * @param senderId    执行者 {@code PlaySlot::entity_id}（&gt;0 = 真实玩家；0 = 用控制台）
     * @param commandLine 命令行（<b>不含</b>前导 '/'；可含参数，如 {@code gamemode creative}）
     * @return null = 未执行（未就绪/超时）；"" = 已执行无输出；否则为回执文本（'\n' 分隔）
     */
    public static String executeFromNetwork(final long senderId, final String commandLine) {
        if (commandLine == null) {
            return null;
        }
        final String command = commandLine.trim();
        if (command.isEmpty()) {
            return null;
        }
        return submit(new NetworkCommand(senderId, command));
    }

    /**
     * 由 {@code Bootstrap.onTick} 在 <b>tick 线程</b>调用：派发本 tick 积压的网络命令
     * （最多 {@value #COMMAND_TICK_BATCH} 条；已超时的请求不再执行，避免"native 已回
     * 未执行、命令又迟到执行"的重复副作用）。
     *
     * @param tick 当前 tick（仅用于回执日志的线程证据）
     * @return 本 tick 处理（含超时丢弃）的命令数
     */
    public static int processPending(final long tick) {
        if (COMMAND_PENDING.isEmpty()) {
            return 0;  // 默认（无网络命令）路径：1 次 volatile 读 + isEmpty，0 输出
        }
        int processed = 0;
        for (int i = 0; i < COMMAND_TICK_BATCH; i++) {
            final NetworkCommand pending = COMMAND_PENDING.poll();
            if (pending == null) {
                break;
            }
            COMMAND_PENDING_COUNT.updateAndGet(v -> (v > 0) ? (v - 1) : 0);
            try {
                if (pending.expired()) {
                    // 连接线程已超时（C++ 已按"未执行"处理）：不再执行，避免迟到副作用。
                    COMMAND_NOT_EXECUTED.incrementAndGet();
                    pending.reply = null;
                } else {
                    pending.reply = pending.dispatch(tick);
                }
            } catch (final Throwable failure) {
                if (System.getenv("MCCHAJIAN_CMD_DEBUG") != null) {
                    failure.printStackTrace(System.out);
                }
                pending.reply = "Command failed: " + describe(failure);
            } finally {
                pending.latch.countDown();
            }
            processed++;
        }
        return processed;
    }

    /** 已执行命令总数（诊断/自测）。 */
    public static long executedCount() {
        return COMMAND_EXECUTED.get();
    }

    /** 因超时/队列满而未执行的命令总数（诊断/自测）。 */
    public static long notExecutedCount() {
        return COMMAND_NOT_EXECUTED.get();
    }

    /** 当前未处理命令数（诊断/自测）。 */
    static int pendingCommandCount() {
        return COMMAND_PENDING_COUNT.get();
    }

    /** 清空未处理命令（自测/关闭用）。 */
    static void clearPendingCommands() {
        NetworkCommand pending;
        while ((pending = COMMAND_PENDING.poll()) != null) {
            COMMAND_PENDING_COUNT.updateAndGet(v -> (v > 0) ? (v - 1) : 0);
            pending.reply = null;
            pending.latch.countDown();
        }
    }

    /** 一条待执行命令（native 连接线程 → tick 线程）。 */
    private static final class NetworkCommand {

        final CountDownLatch latch = new CountDownLatch(1);
        final long submittedNanos = System.nanoTime();
        final long deadlineNanos =
                this.submittedNanos + TimeUnit.MILLISECONDS.toNanos(COMMAND_TIMEOUT_MS);
        final long senderId;
        final String commandLine;
        /** null = 未执行；非 null = 已执行（可能为空串）。volatile 供等待线程读。 */
        volatile String reply = null;

        NetworkCommand(final long senderId, final String commandLine) {
            this.senderId = senderId;
            this.commandLine = commandLine;
        }

        boolean expired() {
            return System.nanoTime() > this.deadlineNanos;
        }

        /** tick 线程执行：解析真实发送者 → 捕获输出的 sender → 真实命令分发。 */
        String dispatch(final long tick) {
            final CommandSender base = resolveSender(this.senderId);
            if (base == null) {
                COMMAND_NOT_EXECUTED.incrementAndGet();
                return null;
            }
            final CapturingCommandSender capture = CapturingCommandSender.of(base);
            final String stateBefore = stateDigest(base);
            final long startNs = System.nanoTime();
            // wait_ns = 连接线程入队 → tick 线程开始执行（等一个 tick 边界 + 调度）。
            final long waitNs = startNs - this.submittedNanos;
            boolean handled = false;
            String failure = null;
            try {
                handled = CommandRegistry.dispatch(capture.proxy(), this.commandLine);
            } catch (final Throwable thrown) {
                if (System.getenv("MCCHAJIAN_CMD_DEBUG") != null) {
                    thrown.printStackTrace(System.out);
                }
                failure = describe(thrown);
            }
            final long elapsedNs = System.nanoTime() - startNs;
            COMMAND_EXECUTED.incrementAndGet();
            String text = capture.reply();
            if (failure != null) {
                // 命令体抛异常（已进入执行）：回执里明确写失败原因，不伪装成功。
                text = text.isEmpty() ? ("Command failed: " + failure)
                        : (text + "\nCommand failed: " + failure);
            }
            logExecution(tick, base, capture, this.commandLine, handled, elapsedNs, text,
                    stateBefore, waitNs);
            return text;
        }
    }

    /** Resolve an explicit console sender or a currently registered network identity. */
    private static CommandSender resolveSender(final long senderId) {
        if (senderId == 0L) {
            return CommandRegistry.consoleSender();
        }
        return senderId > 0L && senderId <= Integer.MAX_VALUE ? PlayerRegistry.get((int) senderId) : null;
    }

    /** 入队并阻塞等待 tick 线程处理；超时返回 null（调用方按"未执行"处理）。 */
    private static String submit(final NetworkCommand pending) {
        // 先入队再计数：避免 tick 线程在"计数已加、请求未入队"的窗口里 poll 到空。
        COMMAND_PENDING.add(pending);
        if (COMMAND_PENDING_COUNT.incrementAndGet() > COMMAND_MAX_PENDING) {
            if (COMMAND_PENDING.remove(pending)) {
                COMMAND_PENDING_COUNT.decrementAndGet();
            }
            COMMAND_NOT_EXECUTED.incrementAndGet();
            logOnce("[command] network command queue full (" + COMMAND_MAX_PENDING
                    + ") -> command NOT executed");
            return null;
        }
        try {
            if (pending.latch.await(COMMAND_TIMEOUT_MS, TimeUnit.MILLISECONDS)) {
                return pending.reply;
            }
        } catch (final InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
        // 超时：若还留在队列里 = 没有被 tick 线程取走 → 撤回并按"未执行"返回。
        if (COMMAND_PENDING.remove(pending)) {
            COMMAND_PENDING_COUNT.decrementAndGet();
            COMMAND_NOT_EXECUTED.incrementAndGet();
            return null;
        }
        // 已被取走（正在执行）：再给一点宽限拿结果；拿不到也按"未执行"返回。
        try {
            if (pending.latch.await(COMMAND_LATE_GRACE_MS, TimeUnit.MILLISECONDS)) {
                return pending.reply;
            }
        } catch (final InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
        COMMAND_NOT_EXECUTED.incrementAndGet();
        return null;
    }

    /** 执行明细日志（前 {@value #COMMAND_DETAIL_LOGS} 条；线程名/tick 是"tick 线程执行"的证据）。 */
    private static void logExecution(final long tick, final CommandSender base,
                                     final CapturingCommandSender capture,
                                     final String commandLine, final boolean handled,
                                     final long elapsedNs, final String text,
                                     final String stateBefore, final long waitNs) {
        if (COMMAND_LOGGED.incrementAndGet() > COMMAND_DETAIL_LOGS) {
            return;
        }
        System.out.println("[command] net tick=" + tick + " thread=\""
                + Thread.currentThread().getName() + "\" sender=" + senderDigest(base)
                + " cmd=\"/" + commandLine + "\" handled=" + handled
                + " wait_ns=" + waitNs + " exec_ns=" + elapsedNs
                + " reply_lines=" + capture.lines().size()
                + (capture.truncated() ? " (truncated)" : "")
                + " reply=\"" + preview(capture.lines()) + "\""
                + " state_before=[" + stateBefore + "]"
                + " state_after=[" + stateDigest(base) + "]"
                + " text_chars=" + text.length());
    }

    /** 发送者摘要（玩家名/控制台）。 */
    private static String senderDigest(final CommandSender base) {
        try {
            return (base instanceof Player)
                    ? ("player:" + ((Player) base).getName()) : "console";
        } catch (final Throwable ignored) {
            return "unknown";
        }
    }

    /** 执行后状态摘要：直接证据（/gamemode → gamemode 变化；/tp → 坐标变化；/time → 世界时间）。 */
    private static String stateDigest(final CommandSender base) {
        if (!(base instanceof Player)) {
            return "sender=console";
        }
        try {
            final Player player = (Player) base;
            final org.bukkit.Location location = player.getLocation();
            String worldTime = "";
            try {
                final org.bukkit.World world = player.getWorld();
                if (world != null) {
                    worldTime = " world_time=" + world.getTime();
                }
            } catch (final Throwable ignored) {
                worldTime = " world_time=unavailable";
            }
            return "gamemode=" + player.getGameMode()
                    + " pos=(" + location.getX() + "," + location.getY() + ","
                    + location.getZ() + ")" + worldTime;
        } catch (final Throwable ignored) {
            return "unavailable";
        }
    }

    /** 日志用回执预览（最多 160 字符，换行转 '|'）。 */
    private static String preview(final java.util.List<String> lines) {
        if (lines == null || lines.isEmpty()) {
            return "";
        }
        final StringBuilder text = new StringBuilder();
        for (final String line : lines) {
            if (text.length() > 0) {
                text.append(" | ");
            }
            text.append(line);
            if (text.length() > 160) {
                break;
            }
        }
        final String joined = text.toString();
        return joined.length() <= 160 ? joined : joined.substring(0, 160) + "...";
    }

    /** 异常链最内层消息（null 安全）。 */
    private static String describe(final Throwable thrown) {
        Throwable current = thrown;
        while (current.getCause() != null && current.getCause() != current) {
            current = current.getCause();
        }
        final String message = current.getMessage();
        return (message != null && !message.isEmpty())
                ? message : current.getClass().getName();
    }

    /** 诊断日志只打一次（避免命令刷屏时日志洪水）。 */
    private static void logOnce(final String message) {
        if (NETWORK_COMMAND_WARNED.compareAndSet(false, true)) {
            System.out.println(message);
        }
    }

    private static final AtomicBoolean NETWORK_COMMAND_WARNED = new AtomicBoolean(false);
}
