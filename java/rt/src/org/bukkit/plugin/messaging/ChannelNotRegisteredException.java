package org.bukkit.plugin.messaging;

public class ChannelNotRegisteredException extends RuntimeException {
    public ChannelNotRegisteredException() { super("Plugin channel is not registered"); }
    public ChannelNotRegisteredException(String channel) { super("Plugin channel is not registered: " + channel); }
}
