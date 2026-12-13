package io.papermc.paper.event.player;

public abstract class AbstractRespawnEvent extends org.bukkit.event.player.PlayerEvent {
    protected org.bukkit.Location respawnLocation = null;
    private final boolean isBedSpawn = false;
    private final boolean isAnchorSpawn = false;
    private final boolean missingRespawnBlock = false;
    private final org.bukkit.event.player.PlayerRespawnEvent.RespawnReason respawnReason = null;
    private final java.util.Set<org.bukkit.event.player.PlayerRespawnEvent.RespawnFlag> respawnFlags = null;
    public AbstractRespawnEvent() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.Location getRespawnLocation() { throw new UnsupportedOperationException("stub"); }
    public boolean isBedSpawn() { throw new UnsupportedOperationException("stub"); }
    public boolean isAnchorSpawn() { throw new UnsupportedOperationException("stub"); }
    public boolean isMissingRespawnBlock() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.player.PlayerRespawnEvent.RespawnReason getRespawnReason() { throw new UnsupportedOperationException("stub"); }
    public java.util.Set<org.bukkit.event.player.PlayerRespawnEvent.RespawnFlag> getRespawnFlags() { throw new UnsupportedOperationException("stub"); }
}
