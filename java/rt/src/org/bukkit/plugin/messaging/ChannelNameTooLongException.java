package org.bukkit.plugin.messaging;

public class ChannelNameTooLongException extends RuntimeException {
    public ChannelNameTooLongException() { super("Plugin channel name is too long"); }
    public ChannelNameTooLongException(int length, String name) {
        super("Plugin channel name is too long (" + length + "): " + name);
    }
}
