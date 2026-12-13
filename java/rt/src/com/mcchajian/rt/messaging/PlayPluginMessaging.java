package com.mcchajian.rt.messaging;

import com.mcchajian.rt.NativeBridge;
import com.mcchajian.rt.bukkit.McPlayer;
import com.mcchajian.rt.bukkit.McServer;
import com.mcchajian.rt.player.PlayerRegistry;
import java.util.Set;
import org.bukkit.Bukkit;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.messaging.StandardMessenger;

/** The Bukkit view of the connection-owned PLAY channel state. */
public final class PlayPluginMessaging extends StandardMessenger {
    @Override
    protected void incomingChannelsChanged(String[] keys) {
        // Standalone Java probes can exercise the Messenger without loading a host.
        try {
            NativeBridge.setPlayPluginChannels(keys);
        } catch (UnsatisfiedLinkError standalone) {
            // No native connection can need advertising in a standalone VM.
        }
    }

    public static void unregisterPlugin(Plugin plugin) {
        if (Bukkit.getServer() instanceof McServer server) server.unregisterPluginMessages(plugin);
    }

    /** Host tick thread only. The native inbox owns a copy until JNI creates this byte array. */
    public static void receive(int target, String channel, byte[] bytes) {
        McPlayer player = PlayerRegistry.get(target);
        if (player != null && player.isOnline() && Bukkit.getServer() instanceof McServer server) {
            server.getMessenger().dispatchIncomingMessage(player, channel, bytes);
        }
    }

    public static Set<String> listeningChannels(McPlayer player) {
        int target = player.getNetworkEntityId();
        if (target <= 0 || PlayerRegistry.get(target) != player || !player.isOnline()) return Set.of();
        String[] names = NativeBridge.getPlayPluginChannels(target);
        return names == null ? Set.of() : Set.of(names);
    }

    public static void send(McPlayer player, String channel, byte[] bytes) {
        int target = player.getNetworkEntityId();
        if (target > 0 && PlayerRegistry.get(target) == player && player.isOnline()) {
            NativeBridge.sendPlayPluginMessage(target, channelKey(channel), bytes);
        }
    }
}
