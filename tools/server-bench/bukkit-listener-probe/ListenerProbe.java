package probe;

import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.player.AsyncPlayerChatEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.plugin.java.JavaPlugin;

/** Third-party-style plugin: listener registration + plugin.yml command + config. */
public final class ListenerProbe extends JavaPlugin implements Listener {
    @Override
    public void onEnable() {
        saveDefaultConfig();
        getServer().getPluginManager().registerEvents(this, this);
        getLogger().info("LP_ENABLE config=" + getConfig().getString("marker", "missing"));
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        getLogger().info("LP_JOIN " + event.getPlayer().getName());
    }

    @EventHandler
    public void onChat(AsyncPlayerChatEvent event) {
        getLogger().info("LP_CHAT " + event.getPlayer().getName() + ":" + event.getMessage());
    }

    @EventHandler
    public void onBreak(BlockBreakEvent event) {
        getLogger().info("LP_BREAK " + event.getPlayer().getName() + " " + event.getBlock().getType());
    }

    @EventHandler
    public void onPlace(BlockPlaceEvent event) {
        getLogger().info("LP_PLACE " + event.getPlayer().getName() + " " + event.getBlock().getType());
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        sender.sendMessage("LP_CMD " + label + " args=" + args.length + " marker="
                + getConfig().getString("marker", "missing"));
        return true;
    }
}
