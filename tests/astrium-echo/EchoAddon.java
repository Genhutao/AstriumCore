package fixture.echo;

import java.util.Arrays;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.plugin.messaging.Messenger;

public final class EchoAddon extends JavaPlugin {
    @Override
    public void onEnable() {
        Messenger messenger = Bukkit.getMessenger();
        messenger.registerOutgoingPluginChannel(this, EchoBytes.CHANNEL);
        messenger.registerIncomingPluginChannel(this, EchoBytes.CHANNEL, this::receive);
        getLogger().info("[astrium-echo-server] READY channel=" + EchoBytes.CHANNEL);
    }

    private void receive(String channel, Player player, byte[] bytes) {
        if (!EchoBytes.CHANNEL.equals(channel) || !EchoBytes.PLAYER.equals(player.getName())) {
            return;
        }
        boolean listening = player.getListeningPluginChannels().contains(channel);
        boolean primary = Bukkit.isPrimaryThread();
        String details = "player=" + player.getName() + " channel=" + channel
                + " listening=" + listening + " primary=" + primary + " " + EchoBytes.describe(bytes);
        getLogger().info("[astrium-echo-server] RECEIVE " + details);
        if (!listening || !primary || !Arrays.equals(bytes, EchoBytes.challenge())) {
            getLogger().warning("[astrium-echo-server] FAIL invalid registration, callback thread or bytes");
            return;
        }
        player.sendPluginMessage(this, channel, bytes);
        getLogger().info("[astrium-echo-server] ECHO " + details);
    }
}
