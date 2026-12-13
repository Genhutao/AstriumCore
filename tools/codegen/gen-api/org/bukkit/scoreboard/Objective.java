package org.bukkit.scoreboard;

public interface Objective {
    java.lang.String getName();
    net.kyori.adventure.text.Component displayName();
    void displayName(net.kyori.adventure.text.Component p0);
    java.lang.String getDisplayName();
    void setDisplayName(java.lang.String p0);
    java.lang.String getCriteria();
    org.bukkit.scoreboard.Criteria getTrackedCriteria();
    boolean isModifiable();
    org.bukkit.scoreboard.Scoreboard getScoreboard();
    void unregister();
    void setDisplaySlot(org.bukkit.scoreboard.DisplaySlot p0);
    org.bukkit.scoreboard.DisplaySlot getDisplaySlot();
    void setRenderType(org.bukkit.scoreboard.RenderType p0);
    org.bukkit.scoreboard.RenderType getRenderType();
    org.bukkit.scoreboard.Score getScore(org.bukkit.OfflinePlayer p0);
    org.bukkit.scoreboard.Score getScore(java.lang.String p0);
    org.bukkit.scoreboard.Score getScoreFor(org.bukkit.entity.Entity p0) throws java.lang.IllegalArgumentException, java.lang.IllegalStateException;
    boolean willAutoUpdateDisplay();
    void setAutoUpdateDisplay(boolean p0);
    io.papermc.paper.scoreboard.numbers.NumberFormat numberFormat();
    void numberFormat(io.papermc.paper.scoreboard.numbers.NumberFormat p0);
}
