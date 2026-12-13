package org.bukkit.event.player;

public class PlayerTeleportEvent extends org.bukkit.event.player.PlayerMoveEvent {
    private static final org.bukkit.event.HandlerList HANDLER_LIST = null;
    private final java.util.Set<io.papermc.paper.entity.TeleportFlag.Relative> teleportFlags = null;
    private org.bukkit.event.player.PlayerTeleportEvent.TeleportCause cause = null;
    public PlayerTeleportEvent() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.player.PlayerTeleportEvent.TeleportCause getCause() { throw new UnsupportedOperationException("stub"); }
    public java.util.Set<io.papermc.paper.entity.TeleportFlag.Relative> getRelativeTeleportationFlags() { throw new UnsupportedOperationException("stub"); }
    public boolean willDismountPlayer() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.HandlerList getHandlers() { throw new UnsupportedOperationException("stub"); }
    public static org.bukkit.event.HandlerList getHandlerList() { throw new UnsupportedOperationException("stub"); }
    public static enum TeleportCause {
        ENDER_PEARL, COMMAND, PLUGIN, NETHER_PORTAL, END_PORTAL, SPECTATE, END_GATEWAY, CONSUMABLE_EFFECT, DISMOUNT, EXIT_BED, UNKNOWN;
        public static final org.bukkit.event.player.PlayerTeleportEvent.TeleportCause CHORUS_FRUIT = null;
    }
}
