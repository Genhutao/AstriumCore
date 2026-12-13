package org.bukkit.boss;

public interface BossBar {
    java.lang.String getTitle();
    void setTitle(java.lang.String p0);
    org.bukkit.boss.BarColor getColor();
    void setColor(org.bukkit.boss.BarColor p0);
    org.bukkit.boss.BarStyle getStyle();
    void setStyle(org.bukkit.boss.BarStyle p0);
    void removeFlag(org.bukkit.boss.BarFlag p0);
    void addFlag(org.bukkit.boss.BarFlag p0);
    boolean hasFlag(org.bukkit.boss.BarFlag p0);
    void setProgress(double p0);
    double getProgress();
    void addPlayer(org.bukkit.entity.Player p0);
    void removePlayer(org.bukkit.entity.Player p0);
    void removeAll();
    java.util.List<org.bukkit.entity.Player> getPlayers();
    void setVisible(boolean p0);
    boolean isVisible();
    void show();
    void hide();
}
