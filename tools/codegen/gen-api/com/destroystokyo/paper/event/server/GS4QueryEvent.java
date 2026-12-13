package com.destroystokyo.paper.event.server;

public final class GS4QueryEvent extends org.bukkit.event.Event {
    private static final org.bukkit.event.HandlerList HANDLER_LIST = null;
    private final com.destroystokyo.paper.event.server.GS4QueryEvent.QueryType queryType = null;
    private final java.net.InetAddress querierAddress = null;
    private com.destroystokyo.paper.event.server.GS4QueryEvent.QueryResponse response = null;
    public GS4QueryEvent() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
    public com.destroystokyo.paper.event.server.GS4QueryEvent.QueryType getQueryType() { throw new UnsupportedOperationException("stub"); }
    public java.net.InetAddress getQuerierAddress() { throw new UnsupportedOperationException("stub"); }
    public com.destroystokyo.paper.event.server.GS4QueryEvent.QueryResponse getResponse() { throw new UnsupportedOperationException("stub"); }
    public void setResponse(com.destroystokyo.paper.event.server.GS4QueryEvent.QueryResponse p0) { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.HandlerList getHandlers() { throw new UnsupportedOperationException("stub"); }
    public static org.bukkit.event.HandlerList getHandlerList() { throw new UnsupportedOperationException("stub"); }
    public static enum QueryType {
        BASIC, FULL;
    }
    public static final class QueryResponse {
        private final java.lang.String motd = null;
        private final java.lang.String gameVersion = null;
        private final java.lang.String map = null;
        private final int currentPlayers = 0;
        private final int maxPlayers = 0;
        private final java.lang.String hostname = null;
        private final int port = 0;
        private final java.util.Collection<java.lang.String> players = null;
        private final java.lang.String serverVersion = null;
        private final java.util.Collection<com.destroystokyo.paper.event.server.GS4QueryEvent.QueryResponse.PluginInformation> plugins = null;
        public QueryResponse() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
        public java.lang.String getMotd() { throw new UnsupportedOperationException("stub"); }
        public java.lang.String getGameVersion() { throw new UnsupportedOperationException("stub"); }
        public java.lang.String getMap() { throw new UnsupportedOperationException("stub"); }
        public int getCurrentPlayers() { throw new UnsupportedOperationException("stub"); }
        public int getMaxPlayers() { throw new UnsupportedOperationException("stub"); }
        public java.lang.String getHostname() { throw new UnsupportedOperationException("stub"); }
        public int getPort() { throw new UnsupportedOperationException("stub"); }
        public java.util.Collection<java.lang.String> getPlayers() { throw new UnsupportedOperationException("stub"); }
        public java.lang.String getServerVersion() { throw new UnsupportedOperationException("stub"); }
        public java.util.Collection<com.destroystokyo.paper.event.server.GS4QueryEvent.QueryResponse.PluginInformation> getPlugins() { throw new UnsupportedOperationException("stub"); }
        public com.destroystokyo.paper.event.server.GS4QueryEvent.QueryResponse.Builder toBuilder() { throw new UnsupportedOperationException("stub"); }
        public static com.destroystokyo.paper.event.server.GS4QueryEvent.QueryResponse.Builder builder() { throw new UnsupportedOperationException("stub"); }
        public static final class Builder {
            private java.lang.String motd = null;
            private java.lang.String gameVersion = null;
            private java.lang.String map = null;
            private java.lang.String hostname = null;
            private java.lang.String serverVersion = null;
            private int currentPlayers = 0;
            private int maxPlayers = 0;
            private int port = 0;
            private final java.util.List<java.lang.String> players = null;
            private final java.util.List<com.destroystokyo.paper.event.server.GS4QueryEvent.QueryResponse.PluginInformation> plugins = null;
            public Builder() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
            public com.destroystokyo.paper.event.server.GS4QueryEvent.QueryResponse.Builder motd(java.lang.String p0) { throw new UnsupportedOperationException("stub"); }
            public com.destroystokyo.paper.event.server.GS4QueryEvent.QueryResponse.Builder gameVersion(java.lang.String p0) { throw new UnsupportedOperationException("stub"); }
            public com.destroystokyo.paper.event.server.GS4QueryEvent.QueryResponse.Builder map(java.lang.String p0) { throw new UnsupportedOperationException("stub"); }
            public com.destroystokyo.paper.event.server.GS4QueryEvent.QueryResponse.Builder currentPlayers(int p0) { throw new UnsupportedOperationException("stub"); }
            public com.destroystokyo.paper.event.server.GS4QueryEvent.QueryResponse.Builder maxPlayers(int p0) { throw new UnsupportedOperationException("stub"); }
            public com.destroystokyo.paper.event.server.GS4QueryEvent.QueryResponse.Builder hostname(java.lang.String p0) { throw new UnsupportedOperationException("stub"); }
            public com.destroystokyo.paper.event.server.GS4QueryEvent.QueryResponse.Builder port(int p0) { throw new UnsupportedOperationException("stub"); }
            public com.destroystokyo.paper.event.server.GS4QueryEvent.QueryResponse.Builder players(java.util.Collection<java.lang.String> p0) { throw new UnsupportedOperationException("stub"); }
            public com.destroystokyo.paper.event.server.GS4QueryEvent.QueryResponse.Builder players(java.lang.String[] p0) { throw new UnsupportedOperationException("stub"); }
            public com.destroystokyo.paper.event.server.GS4QueryEvent.QueryResponse.Builder clearPlayers() { throw new UnsupportedOperationException("stub"); }
            public com.destroystokyo.paper.event.server.GS4QueryEvent.QueryResponse.Builder serverVersion(java.lang.String p0) { throw new UnsupportedOperationException("stub"); }
            public com.destroystokyo.paper.event.server.GS4QueryEvent.QueryResponse.Builder plugins(java.util.Collection<com.destroystokyo.paper.event.server.GS4QueryEvent.QueryResponse.PluginInformation> p0) { throw new UnsupportedOperationException("stub"); }
            public com.destroystokyo.paper.event.server.GS4QueryEvent.QueryResponse.Builder plugins(com.destroystokyo.paper.event.server.GS4QueryEvent.QueryResponse.PluginInformation[] p0) { throw new UnsupportedOperationException("stub"); }
            public com.destroystokyo.paper.event.server.GS4QueryEvent.QueryResponse.Builder clearPlugins() { throw new UnsupportedOperationException("stub"); }
            public com.destroystokyo.paper.event.server.GS4QueryEvent.QueryResponse build() { throw new UnsupportedOperationException("stub"); }
        }
        public static class PluginInformation {
            private java.lang.String name = null;
            private java.lang.String version = null;
            public PluginInformation() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
            public java.lang.String getName() { throw new UnsupportedOperationException("stub"); }
            public void setName(java.lang.String p0) { throw new UnsupportedOperationException("stub"); }
            public void setVersion(java.lang.String p0) { throw new UnsupportedOperationException("stub"); }
            public java.lang.String getVersion() { throw new UnsupportedOperationException("stub"); }
            public static com.destroystokyo.paper.event.server.GS4QueryEvent.QueryResponse.PluginInformation of(java.lang.String p0, java.lang.String p1) { throw new UnsupportedOperationException("stub"); }
        }
    }
}
