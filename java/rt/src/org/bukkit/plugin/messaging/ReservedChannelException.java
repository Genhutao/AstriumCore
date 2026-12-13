package org.bukkit.plugin.messaging;

public class ReservedChannelException extends RuntimeException {
    public ReservedChannelException() { super("Plugin channel is reserved"); }
    public ReservedChannelException(String channel) { super("Plugin channel is reserved: " + channel); }
}
