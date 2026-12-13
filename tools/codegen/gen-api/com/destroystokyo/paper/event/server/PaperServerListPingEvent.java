package com.destroystokyo.paper.event.server;

public class PaperServerListPingEvent extends org.bukkit.event.server.ServerListPingEvent implements org.bukkit.event.Cancellable {
    private final com.destroystokyo.paper.network.StatusClient client = null;
    private int numPlayers = 0;
    private boolean hidePlayers = false;
    private final java.util.List<com.destroystokyo.paper.event.server.PaperServerListPingEvent.ListedPlayerInfo> listedPlayers = null;
    private final io.papermc.paper.util.TransformingRandomAccessList<com.destroystokyo.paper.event.server.PaperServerListPingEvent.ListedPlayerInfo, com.destroystokyo.paper.profile.PlayerProfile> playerSample = null;
    private java.lang.String version = null;
    private int protocolVersion = 0;
    private org.bukkit.util.CachedServerIcon favicon = null;
    private boolean cancelled = false;
    private boolean originalPlayerCount = false;
    private java.lang.Object[] players = null;
    public PaperServerListPingEvent() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
    public com.destroystokyo.paper.network.StatusClient getClient() { throw new UnsupportedOperationException("stub"); }
    public int getNumPlayers() { throw new UnsupportedOperationException("stub"); }
    public void setNumPlayers(int p0) { throw new UnsupportedOperationException("stub"); }
    public int getMaxPlayers() { throw new UnsupportedOperationException("stub"); }
    public boolean shouldHidePlayers() { throw new UnsupportedOperationException("stub"); }
    public void setHidePlayers(boolean p0) { throw new UnsupportedOperationException("stub"); }
    public java.util.List<com.destroystokyo.paper.event.server.PaperServerListPingEvent.ListedPlayerInfo> getListedPlayers() { throw new UnsupportedOperationException("stub"); }
    public java.util.List<com.destroystokyo.paper.profile.PlayerProfile> getPlayerSample() { throw new UnsupportedOperationException("stub"); }
    public java.lang.String getVersion() { throw new UnsupportedOperationException("stub"); }
    public void setVersion(java.lang.String p0) { throw new UnsupportedOperationException("stub"); }
    public int getProtocolVersion() { throw new UnsupportedOperationException("stub"); }
    public void setProtocolVersion(int p0) { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.util.CachedServerIcon getServerIcon() { throw new UnsupportedOperationException("stub"); }
    public void setServerIcon(org.bukkit.util.CachedServerIcon p0) { throw new UnsupportedOperationException("stub"); }
    public boolean isCancelled() { throw new UnsupportedOperationException("stub"); }
    public void setCancelled(boolean p0) { throw new UnsupportedOperationException("stub"); }
    public java.util.Iterator<org.bukkit.entity.Player> iterator() { throw new UnsupportedOperationException("stub"); }
    protected java.lang.Object[] getOnlinePlayers() { throw new UnsupportedOperationException("stub"); }
    protected org.bukkit.entity.Player getBukkitPlayer(java.lang.Object p0) { throw new UnsupportedOperationException("stub"); }
    public final class PlayerIterator implements java.util.Iterator<org.bukkit.entity.Player> {
        private int next = 0;
        private int current = 0;
        private org.bukkit.entity.Player player = null;
        public PlayerIterator() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
        public boolean hasNext() { throw new UnsupportedOperationException("stub"); }
        public org.bukkit.entity.Player next() { throw new UnsupportedOperationException("stub"); }
        public void remove() { throw new UnsupportedOperationException("stub"); }
    }
    public static record ListedPlayerInfo(java.lang.String name, java.util.UUID id) {
        public final java.lang.String toString() { throw new UnsupportedOperationException("stub"); }
        public final int hashCode() { throw new UnsupportedOperationException("stub"); }
        public final boolean equals(java.lang.Object p0) { throw new UnsupportedOperationException("stub"); }
    }
    public static final class UncheckedPlayerProfile implements com.destroystokyo.paper.profile.PlayerProfile {
        private java.lang.String name = null;
        private java.util.UUID uuid = null;
        public UncheckedPlayerProfile() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
        public java.util.UUID getUniqueId() { throw new UnsupportedOperationException("stub"); }
        public java.lang.String getName() { throw new UnsupportedOperationException("stub"); }
        public java.lang.String setName(java.lang.String p0) { throw new UnsupportedOperationException("stub"); }
        public java.util.UUID getId() { throw new UnsupportedOperationException("stub"); }
        public java.util.UUID setId(java.util.UUID p0) { throw new UnsupportedOperationException("stub"); }
        public org.bukkit.profile.PlayerTextures getTextures() { throw new UnsupportedOperationException("stub"); }
        public void setTextures(org.bukkit.profile.PlayerTextures p0) { throw new UnsupportedOperationException("stub"); }
        public java.util.Set<com.destroystokyo.paper.profile.ProfileProperty> getProperties() { throw new UnsupportedOperationException("stub"); }
        public boolean hasProperty(java.lang.String p0) { throw new UnsupportedOperationException("stub"); }
        public void setProperty(com.destroystokyo.paper.profile.ProfileProperty p0) { throw new UnsupportedOperationException("stub"); }
        public void setProperties(java.util.Collection<com.destroystokyo.paper.profile.ProfileProperty> p0) { throw new UnsupportedOperationException("stub"); }
        public boolean removeProperty(java.lang.String p0) { throw new UnsupportedOperationException("stub"); }
        public void clearProperties() { throw new UnsupportedOperationException("stub"); }
        public boolean isComplete() { throw new UnsupportedOperationException("stub"); }
        public boolean completeFromCache() { throw new UnsupportedOperationException("stub"); }
        public boolean completeFromCache(boolean p0) { throw new UnsupportedOperationException("stub"); }
        public boolean completeFromCache(boolean p0, boolean p1) { throw new UnsupportedOperationException("stub"); }
        public boolean complete(boolean p0) { throw new UnsupportedOperationException("stub"); }
        public boolean complete(boolean p0, boolean p1) { throw new UnsupportedOperationException("stub"); }
        public java.util.concurrent.CompletableFuture<com.destroystokyo.paper.profile.PlayerProfile> update() { throw new UnsupportedOperationException("stub"); }
        public com.destroystokyo.paper.profile.PlayerProfile clone() { throw new UnsupportedOperationException("stub"); }
        public java.util.Map<java.lang.String, java.lang.Object> serialize() { throw new UnsupportedOperationException("stub"); }
    }
}
