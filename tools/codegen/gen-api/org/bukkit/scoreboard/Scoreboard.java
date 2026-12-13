package org.bukkit.scoreboard;

public interface Scoreboard {
    default org.bukkit.scoreboard.Objective registerNewObjective(java.lang.String p0, java.lang.String p1) { throw new UnsupportedOperationException("stub"); }
    default org.bukkit.scoreboard.Objective registerNewObjective(java.lang.String p0, java.lang.String p1, net.kyori.adventure.text.Component p2) { throw new UnsupportedOperationException("stub"); }
    org.bukkit.scoreboard.Objective registerNewObjective(java.lang.String p0, java.lang.String p1, net.kyori.adventure.text.Component p2, org.bukkit.scoreboard.RenderType p3) throws java.lang.IllegalArgumentException;
    default org.bukkit.scoreboard.Objective registerNewObjective(java.lang.String p0, org.bukkit.scoreboard.Criteria p1, net.kyori.adventure.text.Component p2) throws java.lang.IllegalArgumentException { throw new UnsupportedOperationException("stub"); }
    org.bukkit.scoreboard.Objective registerNewObjective(java.lang.String p0, org.bukkit.scoreboard.Criteria p1, net.kyori.adventure.text.Component p2, org.bukkit.scoreboard.RenderType p3) throws java.lang.IllegalArgumentException;
    default org.bukkit.scoreboard.Objective registerNewObjective(java.lang.String p0, java.lang.String p1, java.lang.String p2) { throw new UnsupportedOperationException("stub"); }
    org.bukkit.scoreboard.Objective registerNewObjective(java.lang.String p0, java.lang.String p1, java.lang.String p2, org.bukkit.scoreboard.RenderType p3);
    default org.bukkit.scoreboard.Objective registerNewObjective(java.lang.String p0, org.bukkit.scoreboard.Criteria p1, java.lang.String p2) { throw new UnsupportedOperationException("stub"); }
    default org.bukkit.scoreboard.Objective registerNewObjective(java.lang.String p0, org.bukkit.scoreboard.Criteria p1, java.lang.String p2, org.bukkit.scoreboard.RenderType p3) { throw new UnsupportedOperationException("stub"); }
    org.bukkit.scoreboard.Objective getObjective(java.lang.String p0);
    java.util.Set<org.bukkit.scoreboard.Objective> getObjectivesByCriteria(java.lang.String p0);
    java.util.Set<org.bukkit.scoreboard.Objective> getObjectivesByCriteria(org.bukkit.scoreboard.Criteria p0);
    java.util.Set<org.bukkit.scoreboard.Objective> getObjectives();
    org.bukkit.scoreboard.Objective getObjective(org.bukkit.scoreboard.DisplaySlot p0);
    java.util.Set<org.bukkit.scoreboard.Score> getScores(org.bukkit.OfflinePlayer p0);
    java.util.Set<org.bukkit.scoreboard.Score> getScores(java.lang.String p0);
    void resetScores(org.bukkit.OfflinePlayer p0);
    void resetScores(java.lang.String p0);
    org.bukkit.scoreboard.Team getPlayerTeam(org.bukkit.OfflinePlayer p0);
    org.bukkit.scoreboard.Team getEntryTeam(java.lang.String p0);
    org.bukkit.scoreboard.Team getTeam(java.lang.String p0);
    java.util.Set<org.bukkit.scoreboard.Team> getTeams();
    org.bukkit.scoreboard.Team registerNewTeam(java.lang.String p0);
    java.util.Set<org.bukkit.OfflinePlayer> getPlayers();
    java.util.Set<java.lang.String> getEntries();
    void clearSlot(org.bukkit.scoreboard.DisplaySlot p0);
    java.util.Set<org.bukkit.scoreboard.Score> getScoresFor(org.bukkit.entity.Entity p0) throws java.lang.IllegalArgumentException;
    void resetScoresFor(org.bukkit.entity.Entity p0) throws java.lang.IllegalArgumentException;
    org.bukkit.scoreboard.Team getEntityTeam(org.bukkit.entity.Entity p0) throws java.lang.IllegalArgumentException;
}
