package org.bukkit.plugin.messaging;

import java.util.Objects;
import org.bukkit.plugin.Plugin;

public final class PluginMessageListenerRegistration {
    private final Messenger messenger;
    private final Plugin plugin;
    private final String channel;
    private final PluginMessageListener listener;

    public PluginMessageListenerRegistration(Messenger messenger, Plugin plugin, String channel,
                                             PluginMessageListener listener) {
        this.messenger = required(messenger, "Messenger");
        this.plugin = required(plugin, "Plugin");
        this.channel = required(channel, "Channel");
        this.listener = required(listener, "Listener");
    }

    private static <T> T required(T value, String name) {
        if (value == null) throw new IllegalArgumentException(name + " cannot be null");
        return value;
    }

    public String getChannel() { return channel; }
    public PluginMessageListener getListener() { return listener; }
    public Plugin getPlugin() { return plugin; }
    public boolean isValid() { return messenger.isRegistrationValid(this); }

    @Override
    public boolean equals(Object other) {
        return other instanceof PluginMessageListenerRegistration entry
                && messenger.equals(entry.messenger) && plugin.equals(entry.plugin)
                && channel.equals(entry.channel) && listener.equals(entry.listener);
    }

    @Override
    public int hashCode() { return Objects.hash(messenger, plugin, channel, listener); }
}
