package com.mcchajian.rt.chat;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import net.kyori.adventure.audience.Audience;
import net.kyori.adventure.text.Component;

import io.papermc.paper.chat.ChatRenderer;

import org.bukkit.Server;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.AsyncChatEvent;
import org.bukkit.event.player.AsyncPlayerChatEvent;
import org.bukkit.event.player.PlayerChatEvent;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.player.PlayerEvent;
import org.bukkit.plugin.Plugin;

import com.mcchajian.rt.bukkit.BukkitBridge;
import com.mcchajian.rt.bukkit.McPluginManager;

/**
 * 聊天事件类 + 派发管线的<b>可执行自测</b>（无测试框架依赖；{@code main} 直接跑）。
 *
 * <p>运行：
 * <pre>
 *   java -cp "java/rt/build/classes;&lt;deps-cp.txt&gt;" com.mcchajian.rt.chat.ChatSelfTest
 * </pre>
 * 全部通过打印 {@code [chat-selftest] RESULT: PASS (n/n)} 且 exit 0；失败打印
 * {@code FAIL} 明细并 exit 1。
 *
 * <p>覆盖判据：getter/setter/cancel/recipients（legacy）、Component message /
 * setRenderer / viewers（现代）、PlayerCommandPreprocessEvent 校验、异步标志、
 * 无监听器时“广播原消息”、取消不广播、改写、recipients/viewers 移除、
 * viewer-aware 逐接收者文本、ChatBridge 协议编解码、命令预处理取消/改写。
 */
public final class ChatSelfTest {

    private static int total;
    private static int passed;
    private static final List<String> FAILURES = new ArrayList<String>();

    private ChatSelfTest() {
    }

    /** 自测入口。 */
    public static void main(final String[] args) {
        System.out.println("[chat-selftest] start");
        testEventClasses();
        testPlayerHandles();
        try {
            testDispatchPipeline();
            testProtocol();
        } finally {
            clearCaseListeners();
            ChatBridge.clearPending();
            BukkitBridge.installRuntime(null, null);
        }
        System.out.println("[chat-selftest] RESULT: "
                + (passed == total ? "PASS" : "FAIL")
                + " (" + passed + "/" + total + ")");
        if (passed != total) {
            for (final String f : FAILURES) {
                System.out.println("[chat-selftest] FAIL " + f);
            }
            System.exit(1);
        }
    }

    // ==================================================================
    // 1) 事件类 API（getter/setter/cancel/recipients）
    // ==================================================================

    private static void testEventClasses() {
        final Player steve = ChatPlayer.create(1L, "Steve");
        final Player bob = ChatPlayer.create(2L, "Bob");

        // ---- AsyncPlayerChatEvent（legacy）----
        final Set<Player> recipients = new LinkedHashSet<Player>(Arrays.asList(steve, bob));
        final AsyncPlayerChatEvent legacy =
                new AsyncPlayerChatEvent(true, steve, "hello", recipients);
        check("legacy isAsynchronous", legacy.isAsynchronous());
        check("legacy extends PlayerEvent", legacy instanceof PlayerEvent);
        check("legacy getPlayer", legacy.getPlayer() == steve);
        check("legacy getMessage", "hello".equals(legacy.getMessage()));
        legacy.setMessage("hi");
        check("legacy setMessage", "hi".equals(legacy.getMessage()));
        check("legacy default format", AsyncPlayerChatEvent.DEFAULT_FORMAT.equals(legacy.getFormat()));
        legacy.setFormat("%1$s says %2$s");
        check("legacy setFormat", "%1$s says %2$s".equals(legacy.getFormat()));
        check("legacy recipients size", legacy.getRecipients().size() == 2);
        check("legacy recipients remove", legacy.getRecipients().remove(bob)
                && legacy.getRecipients().size() == 1);
        check("legacy cancelled default false", !legacy.isCancelled());
        legacy.setCancelled(true);
        check("legacy setCancelled", legacy.isCancelled());
        legacy.setCancelled(false);
        check("legacy uncancel", !legacy.isCancelled());
        checkThrows("legacy setFormat(null) → NPE", new Runnable() {
            @Override
            public void run() {
                legacy.setFormat(null);
            }
        }, NullPointerException.class);
        checkThrows("legacy setFormat(bad) → IllegalFormatException", new Runnable() {
            @Override
            public void run() {
                legacy.setFormat("%s %s %s");
            }
        }, java.util.IllegalFormatException.class);

        // ---- PlayerChatEvent（deprecated，但仍需类存在 + 语义真实）----
        @SuppressWarnings("deprecation")
        final PlayerChatEvent sync = new PlayerChatEvent(steve, "legacy-sync");
        check("PlayerChatEvent sync", !sync.isAsynchronous());
        check("PlayerChatEvent message", "legacy-sync".equals(sync.getMessage()));
        sync.setMessage("x");
        check("PlayerChatEvent setMessage", "x".equals(sync.getMessage()));
        sync.setFormat("%s>%s");
        check("PlayerChatEvent setFormat", "%s>%s".equals(sync.getFormat()));
        final Player alex = ChatPlayer.create(3L, "Alex");
        sync.setPlayer(alex);
        check("PlayerChatEvent setPlayer", sync.getPlayer() == alex);
        sync.getRecipients().add(bob);
        check("PlayerChatEvent recipients", sync.getRecipients().size() == 1);
        sync.setCancelled(true);
        check("PlayerChatEvent cancel", sync.isCancelled());

        // ---- PlayerCommandPreprocessEvent ----
        final PlayerCommandPreprocessEvent cmd =
                new PlayerCommandPreprocessEvent(steve, "/help");
        check("preprocess message", "/help".equals(cmd.getMessage()));
        cmd.setMessage("/home");
        check("preprocess setMessage", "/home".equals(cmd.getMessage()));
        checkThrows("preprocess setMessage(no slash) → IAE", new Runnable() {
            @Override
            public void run() {
                cmd.setMessage("home");
            }
        }, IllegalArgumentException.class);
        checkThrows("preprocess setMessage(null) → IAE", new Runnable() {
            @Override
            public void run() {
                cmd.setMessage(null);
            }
        }, IllegalArgumentException.class);
        checkThrows("preprocess setPlayer(null) → IAE", new Runnable() {
            @Override
            public void run() {
                cmd.setPlayer(null);
            }
        }, IllegalArgumentException.class);
        cmd.setCancelled(true);
        check("preprocess cancel", cmd.isCancelled());
        check("preprocess not async", !cmd.isAsynchronous());

        // ---- AsyncChatEvent（Adventure 现代）----
        final Set<Audience> viewers = new LinkedHashSet<Audience>();
        final ChatViewer steveViewer = ChatViewer.of(steve);
        final ChatViewer bobViewer = ChatViewer.of(bob);
        viewers.add(steveViewer);
        viewers.add(bobViewer);
        final Component msg = Component.text("modern");
        final AsyncChatEvent chat = new AsyncChatEvent(true, steve, viewers,
                DefaultChatRenderer.INSTANCE, msg, msg, null);
        check("modern async", chat.isAsynchronous());
        check("modern message", msg.equals(chat.message()));
        final Component rewritten = Component.text("rewritten");
        chat.message(rewritten);
        check("modern message(Component)", rewritten.equals(chat.message()));
        check("modern originalMessage", msg.equals(chat.originalMessage()));
        check("modern signedMessage null", chat.signedMessage() == null);
        check("modern default renderer", chat.renderer() == DefaultChatRenderer.INSTANCE);
        check("modern viewers size", chat.viewers().size() == 2);
        check("modern viewers remove", chat.viewers().remove(bobViewer)
                && chat.viewers().size() == 1);
        final ChatRenderer custom = new ChatRenderer() {
            @Override
            public Component render(final Player source, final Component sourceDisplayName,
                                    final Component message, final Audience viewer) {
                return Component.text("custom");
            }
        };
        chat.renderer(custom);
        check("modern setRenderer", chat.renderer() == custom);
        checkThrows("modern renderer(null) → NPE", new Runnable() {
            @Override
            public void run() {
                chat.renderer(null);
            }
        }, NullPointerException.class);
        chat.setCancelled(true);
        check("modern cancel", chat.isCancelled());

        // ---- 默认渲染器真实输出 ----
        final Component rendered = DefaultChatRenderer.INSTANCE.render(
                steve, Component.text("Steve"), Component.text("yo"), bobViewer);
        check("default renderer text", "Steve: yo".equals(DefaultChatRenderer.plain(rendered)));

        // ---- 继承链（真实 Paper：无 AsyncEvent 类；AsyncPlayerChatEvent → PlayerEvent → Event）----
        check("inheritance Event", legacy instanceof org.bukkit.event.Event);
    }

    // ==================================================================
    // 2) 连接级 Player 句柄
    // ==================================================================

    private static void testPlayerHandles() {
        final Player alice = ChatPlayer.create(7L, "Alice");
        check("handle getName", "Alice".equals(alice.getName()));
        check("handle isOnline", alice.isOnline());
        check("handle getPlayer", alice.getPlayer() == alice);
        check("handle uniqueId",
                ChatPlayer.offlineUuid("Alice").equals(alice.getUniqueId()));
        check("handle identity component name",
                "Alice".equals(DefaultChatRenderer.plain(alice.displayName())));
        check("handle equals other handle same id",
                alice.equals(ChatPlayer.create(7L, "Alice")));
        check("handle not equals other id",
                !alice.equals(ChatPlayer.create(8L, "Alice")));
        check("handle hash stable",
                alice.hashCode() == ChatPlayer.create(7L, "Alice").hashCode());
        check("viewer equals player", ChatViewer.of(alice).equals(alice));
        check("player equals viewer", alice.equals(ChatViewer.of(alice)));
        check("viewer player()", ChatViewer.of(alice).player().getName().equals("Alice"));
        checkThrows("handle sendMessage → UOE", new Runnable() {
            @Override
            public void run() {
                alice.sendMessage("x");
            }
        }, UnsupportedOperationException.class);
        checkThrows("handle getLocation → UOE（无该数据源）", new Runnable() {
            @Override
            public void run() {
                alice.getLocation();
            }
        }, UnsupportedOperationException.class);
    }

    // ==================================================================
    // 3) 派发管线（SimplePluginManager 真实派发）
    // ==================================================================

    /** 监听器：取消 legacy 聊天。 */
    public static final class CancelLegacy implements Listener {
        public int calls;

        @EventHandler
        public void onChat(final AsyncPlayerChatEvent event) {
            calls++;
            event.setCancelled(true);
        }
    }

    /** 监听器：改写 legacy 消息 + 格式。 */
    public static final class RewriteLegacy implements Listener {
        @EventHandler
        public void onChat(final AsyncPlayerChatEvent event) {
            event.setMessage(event.getMessage().toUpperCase(java.util.Locale.ROOT));
            event.setFormat("%1$s says %2$s");
        }
    }

    /** 监听器：从 recipients 移除 Bob。 */
    public static final class RemoveBob implements Listener {
        @EventHandler
        public void onChat(final AsyncPlayerChatEvent event) {
            event.getRecipients().removeIf(p -> "Bob".equals(p.getName()));
        }
    }

    /** 监听器：现代事件改写 message。 */
    public static final class ModernRewrite implements Listener {
        @EventHandler
        public void onChat(final AsyncChatEvent event) {
            event.message(Component.text("modern: " + DefaultChatRenderer.plain(event.message())));
        }
    }

    /** 监听器：现代事件取消。 */
    public static final class ModernCancel implements Listener {
        @EventHandler
        public void onChat(final AsyncChatEvent event) {
            event.setCancelled(true);
        }
    }

    /** 监听器：viewer-aware 渲染器（每个接收者文本不同）。 */
    public static final class ViewerAwareRenderer implements Listener {
        @EventHandler
        public void onChat(final AsyncChatEvent event) {
            event.renderer(new ChatRenderer() {
                @Override
                public Component render(final Player source, final Component sourceDisplayName,
                                        final Component message, final Audience viewer) {
                    final String who = (viewer instanceof ChatParticipant)
                            ? ((ChatParticipant) viewer).participantName() : "?";
                    return Component.text(who + " sees " + DefaultChatRenderer.plain(message));
                }
            });
        }
    }

    /** 监听器：命令预处理取消。 */
    public static final class CancelCommand implements Listener {
        @EventHandler
        public void onCommand(final PlayerCommandPreprocessEvent event) {
            event.setCancelled(true);
        }
    }

    /** 监听器：命令预处理改写。 */
    public static final class RewriteCommand implements Listener {
        @EventHandler
        public void onCommand(final PlayerCommandPreprocessEvent event) {
            event.setMessage("/home");
        }
    }

    private static McPluginManager caseManager;
    private static final List<Plugin> casePlugins = new ArrayList<>();

    private static void clearCaseListeners() {
        for (final Plugin plugin : casePlugins) {
            caseManager.unregisterPluginListeners(plugin);
        }
        casePlugins.clear();
    }

    private static McPluginManager newPm() {
        // Bukkit HandlerLists are shared by all managers in this JVM.
        clearCaseListeners();
        caseManager = new McPluginManager();
        return caseManager;
    }

    private static void register(final McPluginManager pm, final Listener listener) {
        final Server server = BukkitBridge.createServer(pm, "chat-selftest");
        final Plugin plugin = BukkitBridge.createPlugin("ChatSelfTest", server);
        pm.registerEvents(listener, plugin);
        casePlugins.add(plugin);
    }

    private static List<ChatDispatcher.Recipient> twoRecipients() {
        final List<ChatDispatcher.Recipient> rs = new ArrayList<ChatDispatcher.Recipient>();
        rs.add(new ChatDispatcher.Recipient(1L, "Steve"));
        rs.add(new ChatDispatcher.Recipient(2L, "Bob"));
        return rs;
    }

    private static void testDispatchPipeline() {
        // 3.1 无监听器：完全保持改造前行为（广播 "Steve: hello" 给所有人）
        final McPluginManager pm0 = newPm();
        final ChatDispatcher.Outcome o0 =
                ChatDispatcher.dispatch(pm0, 1L, "Steve", "hello", twoRecipients());
        check("dispatch no-listener not cancelled", !o0.cancelled);
        check("dispatch no-listener uniform", !o0.perRecipient);
        check("dispatch no-listener line unchanged", "Steve: hello".equals(o0.uniformLine));
        check("dispatch no-listener mask all", o0.mask == 0b11L);
        check("dispatch no-listener dispatched=1", pm0.dispatched() == 1
                && pm0.cancelled() == 0 && pm0.exceptions() == 0);

        // 3.2 取消 → 不广播
        final McPluginManager pm1 = newPm();
        final CancelLegacy cancel = new CancelLegacy();
        register(pm1, cancel);
        final ChatDispatcher.Outcome o1 =
                ChatDispatcher.dispatch(pm1, 1L, "Steve", "hello", twoRecipients());
        check("dispatch cancel calls listener", cancel.calls == 1);
        check("dispatch cancel outcome", o1.cancelled);
        check("dispatch cancel protocol", "0".equals(ChatBridge.encode(o1, twoRecipients())));
        check("dispatch cancel counters", pm1.cancelled() == 1 && pm1.exceptions() == 0);

        // 3.3 改写消息 + 格式
        final McPluginManager pm2 = newPm();
        register(pm2, new RewriteLegacy());
        final ChatDispatcher.Outcome o2 =
                ChatDispatcher.dispatch(pm2, 1L, "Steve", "hello", twoRecipients());
        check("dispatch rewrite line", "Steve says HELLO".equals(o2.uniformLine));
        check("dispatch rewrite not cancelled", !o2.cancelled);

        // 3.4 recipients.remove → 该玩家收不到
        final McPluginManager pm3 = newPm();
        register(pm3, new RemoveBob());
        final ChatDispatcher.Outcome o3 =
                ChatDispatcher.dispatch(pm3, 1L, "Steve", "hello", twoRecipients());
        check("dispatch recipients remove mask", o3.mask == 0b01L);

        // 3.5 现代事件改写
        final McPluginManager pm4 = newPm();
        register(pm4, new ModernRewrite());
        final ChatDispatcher.Outcome o4 =
                ChatDispatcher.dispatch(pm4, 1L, "Steve", "hello", twoRecipients());
        check("dispatch modern rewrite line",
                "Steve: modern: hello".equals(o4.uniformLine));

        // 3.6 现代事件取消
        final McPluginManager pm5 = newPm();
        register(pm5, new ModernCancel());
        final ChatDispatcher.Outcome o5 =
                ChatDispatcher.dispatch(pm5, 1L, "Steve", "hello", twoRecipients());
        check("dispatch modern cancel", o5.cancelled);

        // 3.7 viewer-aware 渲染器 → 逐接收者文本
        final McPluginManager pm6 = newPm();
        register(pm6, new ViewerAwareRenderer());
        final ChatDispatcher.Outcome o6 =
                ChatDispatcher.dispatch(pm6, 1L, "Steve", "hello", twoRecipients());
        check("dispatch viewer-aware per recipient", o6.perRecipient);
        check("dispatch viewer-aware mask", o6.mask == 0b11L);
        check("dispatch viewer-aware steve text",
                "Steve sees hello".equals(o6.perRecipientLines.get(1L)));
        check("dispatch viewer-aware bob text",
                "Bob sees hello".equals(o6.perRecipientLines.get(2L)));
        final String encoded6 = ChatBridge.encode(o6, twoRecipients());
        check("dispatch viewer-aware protocol", encoded6.startsWith("4:3:"));

        // 3.8 命令预处理：无监听器 / 取消 / 改写
        final McPluginManager pm7 = newPm();
        final ChatDispatcher.CommandOutcome c0 =
                ChatDispatcher.preprocessCommand(pm7, 1L, "Steve", "help");
        check("preprocess no-listener keeps", !c0.cancelled && "/help".equals(c0.message));
        final McPluginManager pm8 = newPm();
        register(pm8, new CancelCommand());
        final ChatDispatcher.CommandOutcome c1 =
                ChatDispatcher.preprocessCommand(pm8, 1L, "Steve", "/help");
        check("preprocess cancel", c1.cancelled);
        final McPluginManager pm9 = newPm();
        register(pm9, new RewriteCommand());
        final ChatDispatcher.CommandOutcome c2 =
                ChatDispatcher.preprocessCommand(pm9, 1L, "Steve", "/help");
        check("preprocess rewrite", !c2.cancelled && "/home".equals(c2.message));
    }

    // ==================================================================
    // 4) ChatBridge 协议（native 接线契约）
    // ==================================================================

    private static void testProtocol() {
        // 4.1 未就绪 → "2"（调用方保持改造前行为）
        BukkitBridge.installRuntime(null, null);
        check("bridge not ready",
                "2".equals(ChatBridge.handleChat(1L, "Steve", "x", "1:Steve")));
        check("bridge command not ready",
                "2".equals(ChatBridge.handleCommandPreprocess(1L, "Steve", "/x")));

        // 4.2 CSV 解析
        final List<ChatDispatcher.Recipient> parsed =
                ChatBridge.parseRecipients("1:Steve;2:Bob");
        check("csv parse size", parsed.size() == 2);
        check("csv parse id", parsed.get(1).id == 2L && "Bob".equals(parsed.get(1).name));
        checkThrows("csv parse bad → IAE", new Runnable() {
            @Override
            public void run() {
                ChatBridge.parseRecipients("oops");
            }
        }, IllegalArgumentException.class);
        check("csv empty", ChatBridge.parseRecipients("").isEmpty());

        // 4.3 统一广播编码（tick 线程消费队列）
        final McPluginManager pm0 = newPm();
        final String reply = callThroughTick(pm0, "1:Steve;2:Bob", "hello");
        check("protocol uniform prefix", reply.startsWith("1:3:"));
        check("protocol uniform line (reply=" + reply + ")", "1:3:Steve: hello".equals(reply));

        // 4.4 取消编码
        final McPluginManager pm1 = newPm();
        register(pm1, new CancelLegacy());
        check("protocol cancel", "0".equals(callThroughTick(pm1, "1:Steve;2:Bob", "hello")));

        // 4.5 逐接收者编码 + 转义
        final McPluginManager pm2 = newPm();
        register(pm2, new ViewerAwareRenderer());
        final String reply2 = callThroughTick(pm2, "1:Steve;2:Bob", "a;b:c%d");
        check("protocol per-viewer prefix", reply2.startsWith("4:3:0:"));
        check("protocol per-viewer escaped", reply2.contains("%3B") && reply2.contains("%3A")
                && reply2.contains("%25"));
        check("escape roundtrip chars", "%0A%0D%3B%3A%25".equals(ChatBridge.escapeField("\n\r;:%")));

        // 4.6 命令预处理协议
        BukkitBridge.installRuntime(newPm(), null);
        check("protocol command keep",
                "3:/help".equals(callCommandThroughTick("help")));
        final McPluginManager pm4 = newPm();
        register(pm4, new CancelCommand());
        BukkitBridge.installRuntime(pm4, null);
        check("protocol command cancel", "0".equals(callCommandThroughTick("/help")));
        final McPluginManager pm5 = newPm();
        register(pm5, new RewriteCommand());
        BukkitBridge.installRuntime(pm5, null);
        check("protocol command rewrite", "3:/home".equals(callCommandThroughTick("/help")));

        // 4.7 tick 未运行 → 超时回退 "2"（不派发、不假成功）
        BukkitBridge.installRuntime(newPm(), null);
        final long t0 = System.nanoTime();
        final String timeoutReply = ChatBridge.handleChat(1L, "Steve", "hello", "1:Steve");
        final long elapsedMs = (System.nanoTime() - t0) / 1_000_000L;
        check("protocol timeout fallback", "2".equals(timeoutReply));
        check("protocol timeout bounded", elapsedMs >= ChatBridge.TIMEOUT_MS
                && elapsedMs < ChatBridge.TIMEOUT_MS + 1000L);
        ChatBridge.clearPending();
        BukkitBridge.installRuntime(null, null);
    }

    /** 在后台线程走 native 入口 → 主线程模拟 tick 消费 → 返回协议串。 */
    private static String callThroughTick(final McPluginManager pm,
                                          final String recipientsCsv, final String message) {
        BukkitBridge.installRuntime(pm, null);
        final String[] out = new String[1];
        final Thread caller = new Thread(new Runnable() {
            @Override
            public void run() {
                out[0] = ChatBridge.handleChat(1L, "Steve", message, recipientsCsv);
            }
        }, "chat-bridge-caller");
        caller.start();
        awaitPending();
        tickUntilProcessed();
        joinQuietly(caller);
        return out[0];
    }

    /** 同上，走命令预处理入口。 */
    private static String callCommandThroughTick(final String command) {
        final String[] out = new String[1];
        final Thread caller = new Thread(new Runnable() {
            @Override
            public void run() {
                out[0] = ChatBridge.handleCommandPreprocess(1L, "Steve", command);
            }
        }, "chat-bridge-command-caller");
        caller.start();
        awaitPending();
        tickUntilProcessed();
        joinQuietly(caller);
        return out[0];
    }

    private static void awaitPending() {
        final long deadline = System.currentTimeMillis() + 2000L;
        while (ChatBridge.pendingCount() == 0 && System.currentTimeMillis() < deadline) {
            try {
                Thread.sleep(1L);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }

    /** 模拟 tick：轮询 processPending 直到本 tick 至少处理 1 条（防入队/轮询竞态）。 */
    private static void tickUntilProcessed() {
        final long deadline = System.currentTimeMillis() + 2000L;
        while (System.currentTimeMillis() < deadline) {
            if (ChatBridge.processPending() > 0) {
                return;
            }
            try {
                Thread.sleep(1L);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }

    private static void joinQuietly(final Thread thread) {
        try {
            thread.join(3000L);
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
        }
    }

    // ==================================================================
    // 断言工具
    // ==================================================================

    private static void check(final String name, final boolean ok) {
        total++;
        if (ok) {
            passed++;
        } else {
            FAILURES.add(name);
        }
    }

    private static void checkThrows(final String name, final Runnable action,
                                    final Class<? extends Throwable> expected) {
        total++;
        try {
            action.run();
            FAILURES.add(name + " (no exception)");
        } catch (Throwable t) {
            if (expected.isInstance(t)) {
                passed++;
            } else {
                FAILURES.add(name + " (got " + t.getClass().getName() + ")");
            }
        }
    }
}
