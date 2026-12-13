package org.bukkit.command;

public interface RemoteConsoleCommandSender extends org.bukkit.command.CommandSender {
    java.net.SocketAddress getAddress();
}
