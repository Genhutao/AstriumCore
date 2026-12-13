package org.bukkit.plugin.messaging;

public class MessageTooLargeException extends RuntimeException {
    public MessageTooLargeException() { super("Plugin message is too large"); }
    public MessageTooLargeException(byte[] data) { this(data.length); }
    public MessageTooLargeException(int length) { this("Plugin message is too large: " + length + " bytes"); }
    public MessageTooLargeException(String message) { super(message); }
}
