package org.bukkit.scoreboard;

public interface Score {
    org.bukkit.OfflinePlayer getPlayer();
    java.lang.String getEntry();
    org.bukkit.scoreboard.Objective getObjective();
    int getScore();
    void setScore(int p0);
    boolean isScoreSet();
    org.bukkit.scoreboard.Scoreboard getScoreboard();
    void resetScore() throws java.lang.IllegalStateException;
    boolean isTriggerable();
    void setTriggerable(boolean p0);
    net.kyori.adventure.text.Component customName();
    void customName(net.kyori.adventure.text.Component p0);
    io.papermc.paper.scoreboard.numbers.NumberFormat numberFormat();
    void numberFormat(io.papermc.paper.scoreboard.numbers.NumberFormat p0);
}
