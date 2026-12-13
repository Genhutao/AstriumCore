package org.bukkit.scoreboard;

public interface Team extends net.kyori.adventure.audience.ForwardingAudience {
    java.lang.String getName();
    net.kyori.adventure.text.Component displayName();
    void displayName(net.kyori.adventure.text.Component p0);
    net.kyori.adventure.text.Component prefix();
    void prefix(net.kyori.adventure.text.Component p0);
    net.kyori.adventure.text.Component suffix();
    void suffix(net.kyori.adventure.text.Component p0);
    boolean hasColor();
    net.kyori.adventure.text.format.TextColor color();
    void color(net.kyori.adventure.text.format.NamedTextColor p0);
    java.lang.String getDisplayName();
    void setDisplayName(java.lang.String p0);
    java.lang.String getPrefix();
    void setPrefix(java.lang.String p0);
    java.lang.String getSuffix();
    void setSuffix(java.lang.String p0);
    org.bukkit.ChatColor getColor();
    void setColor(org.bukkit.ChatColor p0);
    boolean allowFriendlyFire();
    void setAllowFriendlyFire(boolean p0);
    boolean canSeeFriendlyInvisibles();
    void setCanSeeFriendlyInvisibles(boolean p0);
    org.bukkit.scoreboard.NameTagVisibility getNameTagVisibility();
    void setNameTagVisibility(org.bukkit.scoreboard.NameTagVisibility p0);
    java.util.Set<org.bukkit.OfflinePlayer> getPlayers();
    java.util.Set<java.lang.String> getEntries();
    int getSize();
    org.bukkit.scoreboard.Scoreboard getScoreboard();
    void addPlayer(org.bukkit.OfflinePlayer p0);
    void addEntry(java.lang.String p0);
    default void addEntities(org.bukkit.entity.Entity[] p0) { throw new UnsupportedOperationException("stub"); }
    void addEntities(java.util.Collection<org.bukkit.entity.Entity> p0) throws java.lang.IllegalStateException, java.lang.IllegalArgumentException;
    default void addEntries(java.lang.String[] p0) throws java.lang.IllegalStateException, java.lang.IllegalArgumentException { throw new UnsupportedOperationException("stub"); }
    void addEntries(java.util.Collection<java.lang.String> p0) throws java.lang.IllegalStateException, java.lang.IllegalArgumentException;
    boolean removePlayer(org.bukkit.OfflinePlayer p0);
    boolean removeEntry(java.lang.String p0);
    default boolean removeEntities(org.bukkit.entity.Entity[] p0) throws java.lang.IllegalStateException, java.lang.IllegalArgumentException { throw new UnsupportedOperationException("stub"); }
    boolean removeEntities(java.util.Collection<org.bukkit.entity.Entity> p0) throws java.lang.IllegalStateException, java.lang.IllegalArgumentException;
    default boolean removeEntries(java.lang.String[] p0) throws java.lang.IllegalStateException, java.lang.IllegalArgumentException { throw new UnsupportedOperationException("stub"); }
    boolean removeEntries(java.util.Collection<java.lang.String> p0) throws java.lang.IllegalStateException, java.lang.IllegalArgumentException;
    void unregister();
    boolean hasPlayer(org.bukkit.OfflinePlayer p0);
    boolean hasEntry(java.lang.String p0);
    org.bukkit.scoreboard.Team.OptionStatus getOption(org.bukkit.scoreboard.Team.Option p0);
    void setOption(org.bukkit.scoreboard.Team.Option p0, org.bukkit.scoreboard.Team.OptionStatus p1);
    void addEntity(org.bukkit.entity.Entity p0) throws java.lang.IllegalStateException, java.lang.IllegalArgumentException;
    boolean removeEntity(org.bukkit.entity.Entity p0) throws java.lang.IllegalStateException, java.lang.IllegalArgumentException;
    boolean hasEntity(org.bukkit.entity.Entity p0) throws java.lang.IllegalStateException, java.lang.IllegalArgumentException;
    enum OptionStatus {
        ALWAYS, NEVER, FOR_OTHER_TEAMS, FOR_OWN_TEAM;
    }
    enum Option {
        NAME_TAG_VISIBILITY, DEATH_MESSAGE_VISIBILITY, COLLISION_RULE;
    }
}
