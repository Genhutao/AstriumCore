package org.bukkit.plugin.messaging;

import io.papermc.paper.connection.PlayerConnection;
import io.papermc.paper.connection.PlayerGameConnection;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.logging.Level;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

public class StandardMessenger implements Messenger {
    private final Map<String, Set<PluginMessageListenerRegistration>> incoming = new HashMap<>();
    private final Map<String, Set<Plugin>> outgoing = new HashMap<>();

    static <T> T required(T value, String name) {
        if (value == null) throw new IllegalArgumentException(name + " cannot be null");
        return value;
    }

    public static void validateChannel(String channel) { validateAndCorrectChannel(channel); }

    public static String validateAndCorrectChannel(String channel) {
        required(channel, "Channel");
        if (channel.equals("BungeeCord")) return "bungeecord:main";
        if (channel.equals("bungeecord:main")) return "BungeeCord";
        if (channel.length() > MAX_CHANNEL_SIZE) {
            throw new ChannelNameTooLongException(channel.length(), channel.substring(0, Math.min(32, channel.length())));
        }
        int separator = channel.indexOf(':');
        if (separator <= 0 || separator >= channel.length() - 1) {
            throw new IllegalArgumentException("Channel must be a namespaced identifier");
        }
        for (int i = 0; i < channel.length(); i++) {
            if (i == separator) continue;
            char c = channel.charAt(i);
            if ((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '_' || c == '.'
                    || c == '-' || (c == '/' && i > separator)) continue;
            throw new IllegalArgumentException("Invalid channel identifier");
        }
        return channel;
    }

    /** Canonical key for matching both Bukkit's legacy alias and the wire identifier. */
    public static String channelKey(String channel) {
        String name = validateAndCorrectChannel(channel);
        return name.equals("BungeeCord") ? "bungeecord:main" : name;
    }

    @Override
    public boolean isReservedChannel(String channel) {
        return switch (channelKey(channel)) {
            case "minecraft:register", "minecraft:unregister" -> true;
            default -> false;
        };
    }

    private String registerableKey(Plugin plugin, String channel) {
        required(plugin, "Plugin");
        String key = channelKey(channel);
        if (isReservedChannel(key)) throw new ReservedChannelException(key);
        return key;
    }

    @Override
    public synchronized void registerOutgoingPluginChannel(Plugin plugin, String channel) {
        outgoing.computeIfAbsent(registerableKey(plugin, channel), ignored -> new LinkedHashSet<>()).add(plugin);
    }

    @Override
    public synchronized void unregisterOutgoingPluginChannel(Plugin plugin, String channel) {
        required(plugin, "Plugin");
        String key = channelKey(channel);
        Set<Plugin> plugins = outgoing.get(key);
        if (plugins != null && plugins.remove(plugin) && plugins.isEmpty()) outgoing.remove(key);
    }

    @Override
    public synchronized void unregisterOutgoingPluginChannel(Plugin plugin) {
        required(plugin, "Plugin");
        outgoing.values().removeIf(plugins -> plugins.remove(plugin) && plugins.isEmpty());
    }

    @Override
    public synchronized PluginMessageListenerRegistration registerIncomingPluginChannel(
            Plugin plugin, String channel, PluginMessageListener listener) {
        String key = registerableKey(plugin, channel);
        var registration = new PluginMessageListenerRegistration(this, plugin,
                validateAndCorrectChannel(channel), listener);
        Set<PluginMessageListenerRegistration> entries = incoming.get(key);
        if (entries == null) {
            entries = new LinkedHashSet<>();
            entries.add(registration);
            incoming.put(key, entries);
            incomingChannelsChanged(incoming.keySet().toArray(String[]::new));
        } else {
            for (var entry : entries) {
                if (entry.getPlugin().equals(plugin) && entry.getListener().equals(listener)) {
                    throw new IllegalArgumentException("Listener already registered for channel");
                }
            }
            entries.add(registration);
        }
        return registration;
    }

    /** Called only when a channel gains its first listener or loses its last. */
    protected void incomingChannelsChanged(String[] keys) {}

    @Override
    public synchronized void unregisterIncomingPluginChannel(Plugin plugin, String channel,
                                                              PluginMessageListener listener) {
        required(listener, "Listener");
        removeIncoming(plugin, channelKey(channel), listener);
    }

    @Override
    public synchronized void unregisterIncomingPluginChannel(Plugin plugin, String channel) {
        removeIncoming(plugin, channelKey(channel), null);
    }

    @Override
    public synchronized void unregisterIncomingPluginChannel(Plugin plugin) {
        required(plugin, "Plugin");
        if (incoming.values().removeIf(entries -> {
            entries.removeIf(entry -> entry.getPlugin().equals(plugin));
            return entries.isEmpty();
        })) incomingChannelsChanged(incoming.keySet().toArray(String[]::new));
    }

    private void removeIncoming(Plugin plugin, String key, PluginMessageListener listener) {
        required(plugin, "Plugin");
        var entries = incoming.get(key);
        if (entries == null) return;
        entries.removeIf(entry -> entry.getPlugin().equals(plugin) &&
                (listener == null || entry.getListener().equals(listener)));
        if (entries.isEmpty()) {
            incoming.remove(key);
            incomingChannelsChanged(incoming.keySet().toArray(String[]::new));
        }
    }

    @Override
    public synchronized Set<String> getOutgoingChannels() { return Set.copyOf(outgoing.keySet()); }

    @Override
    public synchronized Set<String> getOutgoingChannels(Plugin plugin) {
        required(plugin, "Plugin");
        Set<String> names = new LinkedHashSet<>();
        outgoing.forEach((key, plugins) -> { if (plugins.contains(plugin)) names.add(key); });
        return Set.copyOf(names);
    }

    @Override
    public synchronized Set<String> getIncomingChannels() { return Set.copyOf(incoming.keySet()); }

    @Override
    public synchronized Set<String> getIncomingChannels(Plugin plugin) {
        Set<String> names = new LinkedHashSet<>();
        for (var registration : getIncomingChannelRegistrations(plugin)) names.add(channelKey(registration.getChannel()));
        return Set.copyOf(names);
    }

    @Override
    public synchronized Set<PluginMessageListenerRegistration> getIncomingChannelRegistrations(Plugin plugin) {
        required(plugin, "Plugin");
        Set<PluginMessageListenerRegistration> registrations = new LinkedHashSet<>();
        for (var entries : incoming.values()) {
            for (var entry : entries) if (entry.getPlugin().equals(plugin)) registrations.add(entry);
        }
        return Set.copyOf(registrations);
    }

    @Override
    public synchronized Set<PluginMessageListenerRegistration> getIncomingChannelRegistrations(String channel) {
        var entries = incoming.get(channelKey(channel));
        return entries == null ? Set.of() : Set.copyOf(entries);
    }

    @Override
    public synchronized Set<PluginMessageListenerRegistration> getIncomingChannelRegistrations(Plugin plugin, String channel) {
        required(plugin, "Plugin");
        Set<PluginMessageListenerRegistration> registrations = new LinkedHashSet<>();
        for (var entry : getIncomingChannelRegistrations(channel)) {
            if (entry.getPlugin().equals(plugin)) registrations.add(entry);
        }
        return Set.copyOf(registrations);
    }

    @Override
    public synchronized boolean isRegistrationValid(PluginMessageListenerRegistration registration) {
        required(registration, "Registration");
        var entries = incoming.get(channelKey(registration.getChannel()));
        return entries != null && entries.contains(registration);
    }

    @Override
    public synchronized boolean isIncomingChannelRegistered(Plugin plugin, String channel) {
        required(plugin, "Plugin");
        var entries = incoming.get(channelKey(channel));
        if (entries == null) return false;
        for (var entry : entries) if (entry.getPlugin().equals(plugin)) return true;
        return false;
    }

    @Override
    public synchronized boolean isOutgoingChannelRegistered(Plugin plugin, String channel) {
        required(plugin, "Plugin");
        var plugins = outgoing.get(channelKey(channel));
        return plugins != null && plugins.contains(plugin);
    }

    @Override
    public void dispatchIncomingMessage(Player player, String channel, byte[] data) {
        required(player, "Player");
        dispatch(player, null, channel, data);
    }

    @Override
    public void dispatchIncomingMessage(PlayerConnection connection, String channel, byte[] data) {
        required(connection, "Connection");
        dispatch(connection instanceof PlayerGameConnection game ? game.getPlayer() : null,
                connection, channel, data);
    }

    private void dispatch(Player player, PlayerConnection connection, String channel, byte[] data) {
        required(data, "Message");
        String key = channelKey(channel);
        PluginMessageListenerRegistration[] snapshot;
        synchronized (this) {
            var entries = incoming.get(key);
            if (entries == null) return;
            snapshot = entries.toArray(PluginMessageListenerRegistration[]::new);
        }
        for (var registration : snapshot) {
            Plugin plugin = registration.getPlugin();
            if (!plugin.isEnabled() || !registration.isValid()) continue;
            try {
                PluginMessageListener listener = registration.getListener();
                if (connection != null) listener.onPluginMessageReceived(key, connection, data.clone());
                else listener.onPluginMessageReceived(key, player, data.clone());
            } catch (Throwable t) {
                plugin.getLogger().log(Level.SEVERE, "Plugin message listener failed on " + key, t);
            }
        }
    }

    public static void validatePluginMessage(Messenger messenger, Plugin source, String channel, byte[] data) {
        required(messenger, "Messenger");
        required(source, "Plugin source");
        if (!source.isEnabled()) throw new IllegalArgumentException("Plugin must be enabled to send messages");
        required(data, "Message");
        if (!messenger.isOutgoingChannelRegistered(source, channel)) throw new ChannelNotRegisteredException(channel);
        if (data.length > MAX_MESSAGE_SIZE) throw new MessageTooLargeException(data.length);
        validateChannel(channel);
    }
}
