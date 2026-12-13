package org.bukkit.command;

public interface ProxiedCommandSender extends org.bukkit.command.CommandSender, net.kyori.adventure.audience.ForwardingAudience.Single {
    org.bukkit.command.CommandSender getCaller();
    org.bukkit.command.CommandSender getCallee();
    default void sendMessage(net.kyori.adventure.identity.Identity p0, net.kyori.adventure.text.Component p1, net.kyori.adventure.audience.MessageType p2) { throw new UnsupportedOperationException("stub"); }
    default net.kyori.adventure.audience.Audience audience() { throw new UnsupportedOperationException("stub"); }
}
