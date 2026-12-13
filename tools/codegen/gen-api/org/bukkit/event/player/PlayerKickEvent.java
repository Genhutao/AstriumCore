package org.bukkit.event.player;

public class PlayerKickEvent extends org.bukkit.event.player.PlayerEvent implements org.bukkit.event.Cancellable {
    private static final org.bukkit.event.HandlerList HANDLER_LIST = null;
    private net.kyori.adventure.text.Component kickReason = null;
    private net.kyori.adventure.text.Component leaveMessage = null;
    private final org.bukkit.event.player.PlayerKickEvent.Cause cause = null;
    private boolean cancelled = false;
    public PlayerKickEvent() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
    public net.kyori.adventure.text.Component reason() { throw new UnsupportedOperationException("stub"); }
    public void reason(net.kyori.adventure.text.Component p0) { throw new UnsupportedOperationException("stub"); }
    public java.lang.String getReason() { throw new UnsupportedOperationException("stub"); }
    public void setReason(java.lang.String p0) { throw new UnsupportedOperationException("stub"); }
    public net.kyori.adventure.text.Component leaveMessage() { throw new UnsupportedOperationException("stub"); }
    public void leaveMessage(net.kyori.adventure.text.Component p0) { throw new UnsupportedOperationException("stub"); }
    public java.lang.String getLeaveMessage() { throw new UnsupportedOperationException("stub"); }
    public void setLeaveMessage(java.lang.String p0) { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.player.PlayerKickEvent.Cause getCause() { throw new UnsupportedOperationException("stub"); }
    public boolean isCancelled() { throw new UnsupportedOperationException("stub"); }
    public void setCancelled(boolean p0) { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.HandlerList getHandlers() { throw new UnsupportedOperationException("stub"); }
    public static org.bukkit.event.HandlerList getHandlerList() { throw new UnsupportedOperationException("stub"); }
    public static enum Cause {
        PLUGIN, WHITELIST, BANNED, IP_BANNED, KICK_COMMAND, FLYING_PLAYER, FLYING_VEHICLE, TIMEOUT, IDLING, INVALID_VEHICLE_MOVEMENT, INVALID_PLAYER_MOVEMENT, INVALID_ENTITY_ATTACKED, INVALID_PAYLOAD, INVALID_COOKIE, SPAM, ILLEGAL_ACTION, ILLEGAL_CHARACTERS, OUT_OF_ORDER_CHAT, UNSIGNED_CHAT, CHAT_VALIDATION_FAILED, EXPIRED_PROFILE_PUBLIC_KEY, INVALID_PUBLIC_KEY_SIGNATURE, TOO_MANY_PENDING_CHATS, SELF_INTERACTION, DUPLICATE_LOGIN, RESOURCE_PACK_REJECTION, RESTART_COMMAND, UNKNOWN;
    }
}
