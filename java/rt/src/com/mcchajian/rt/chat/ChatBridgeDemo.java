package com.mcchajian.rt.chat;

import net.kyori.adventure.text.Component;

import org.bukkit.Server;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.AsyncChatEvent;
import org.bukkit.event.player.AsyncPlayerChatEvent;
import org.bukkit.plugin.Plugin;

import com.mcchajian.rt.bukkit.BukkitBridge;
import com.mcchajian.rt.bukkit.McPluginManager;

/**
 * 聊天通道<b>可执行演示</b>：在进程内模拟 native 侧“连接线程调 {@link ChatBridge}
 * → tick 线程派发事件 → 回传协议串 → 调用方按结果广播”的完整链路。
 *
 * <p>用途（问题 3）：C++ 通道尚未接线，真实客户端收包无法在本轮观测；本 demo 用
 * <b>真实 Bukkit 事件派发 + 真实协议编码</b>给出三种插件行为的输出，作为
 * “Java 侧已就绪”的可复现证据。真实客户端验证待 native 接线后补。
 *
 * <p>运行：
 * <pre>
 *   java -cp "java/rt/build/classes;&lt;deps-cp.txt&gt;" com.mcchajian.rt.chat.ChatBridgeDemo
 * </pre>
 */
public final class ChatBridgeDemo {

    /** 插件监听器：取消聊天。 */
    public static final class CancelPlugin implements Listener {
        @EventHandler
        public void onChat(final AsyncPlayerChatEvent event) {
            event.setCancelled(true);
        }
    }

    /** 插件监听器：改写聊天。 */
    public static final class RewritePlugin implements Listener {
        @EventHandler
        public void onChat(final AsyncPlayerChatEvent event) {
            event.setMessage(event.getMessage().toUpperCase(java.util.Locale.ROOT));
            event.setFormat("%1$s says %2$s");
        }
    }

    /** 插件监听器：viewer-aware 现代渲染器。 */
    public static final class ViewerPlugin implements Listener {
        @EventHandler
        public void onChat(final AsyncChatEvent event) {
            event.renderer(new io.papermc.paper.chat.ChatRenderer() {
                @Override
                public Component render(final Player source, final Component sourceDisplayName,
                                        final Component message,
                                        final net.kyori.adventure.audience.Audience viewer) {
                    final String who = (viewer instanceof ChatParticipant)
                            ? ((ChatParticipant) viewer).participantName() : "?";
                    return Component.text(who + " sees " + DefaultChatRenderer.plain(message));
                }
            });
        }
    }

    private ChatBridgeDemo() {
    }

    /** 演示入口。 */
    public static void main(final String[] args) {
        System.out.println("[chat-demo] java=" + System.getProperty("java.version"));
        final String recipients = "1:Steve;2:Bob";
        show("no-listener（无插件监听 → 原样广播）", newPm(), recipients);
        show("cancel（插件 setCancelled(true) → 不广播）", register(new CancelPlugin()), recipients);
        show("rewrite（插件 setMessage/ setFormat → 广播改写文本）", register(new RewritePlugin()),
                recipients);
        show("viewer-aware（现代 AsyncChatEvent 渲染器 → 逐接收者文本）",
                register(new ViewerPlugin()), recipients);
    }

    private static void show(final String title, final McPluginManager pm,
                             final String recipientsCsv) {
        BukkitBridge.installRuntime(pm, null);
        final String[] reply = new String[1];
        final Thread caller = new Thread(new Runnable() {
            @Override
            public void run() {
                reply[0] = ChatBridge.handleChat(1L, "Steve", "hello", recipientsCsv);
            }
        }, "chat-native-sim");
        caller.start();
        final long deadline = System.currentTimeMillis() + 2000L;
        while (ChatBridge.pendingCount() == 0 && System.currentTimeMillis() < deadline) {
            Thread.yield();
        }
        // = Bootstrap.onTick 里的那一行（反复调用直到本 tick 真的处理到请求）
        while (ChatBridge.processPending() == 0 && System.currentTimeMillis() < deadline) {
            Thread.yield();
        }
        try {
            caller.join(3000L);
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
        }
        System.out.println("[chat-demo] " + title);
        System.out.println("[chat-demo]   reply=\"" + reply[0] + "\"");
        System.out.println("[chat-demo]   broadcast=" + describe(reply[0]));
    }

    private static String describe(final String reply) {
        if (reply == null) {
            return "fallback-legacy（调用方原样广播）";
        }
        if (reply.startsWith(ChatBridge.REPLY_CANCELLED)) {
            return "NONE（不广播）";
        }
        if (reply.startsWith(ChatBridge.REPLY_NOT_READY)) {
            return "fallback-legacy（调用方原样广播）";
        }
        if (reply.startsWith(ChatBridge.REPLY_BROADCAST_PER_VIEWER)) {
            return "per-viewer System Chat（逐接收者）";
        }
        if (reply.startsWith(ChatBridge.REPLY_BROADCAST)) {
            return "System Chat（统一文本）";
        }
        return "?";
    }

    private static McPluginManager newPm() {
        return new McPluginManager();
    }

    private static McPluginManager register(final Listener listener) {
        final McPluginManager pm = new McPluginManager();
        final Server server = BukkitBridge.createServer(pm, "chat-demo");
        final Plugin plugin = BukkitBridge.createPlugin("ChatDemo", server);
        pm.registerEvents(listener, plugin);
        return pm;
    }
}
