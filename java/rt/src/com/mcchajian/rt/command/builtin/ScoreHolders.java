package com.mcchajian.rt.command.builtin;

import java.util.ArrayList;
import java.util.List;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.scoreboard.Objective;
import org.bukkit.scoreboard.Score;
import org.bukkit.scoreboard.Scoreboard;
import com.mcchajian.rt.scoreboard.McObjective;
import com.mcchajian.rt.scoreboard.McScoreboard;

/** Command holder names are player names, non-player UUIDs or literal offline/fake names. */
final class ScoreHolders {
    private ScoreHolders() {}

    static List<String> tracked(Scoreboard board) {
        if (board instanceof McScoreboard live) return List.copyOf(live.scoredEntries());
        return board.getEntries().stream().filter(id -> !board.getScores(id).isEmpty()).toList();
    }

    static List<String> resolve(CommandSender sender, Scoreboard board, String token) {
        if (token == null || token.isEmpty()) throw new IllegalArgumentException("Target cannot be empty");
        if ("*".equals(token)) return tracked(board);
        if (!token.startsWith("@")) {
            if (token.length() == 36) {
                var players = CommandSupport.playerTargets(sender, token);
                if (!players.isEmpty()) return List.of(players.get(0).getName());
            }
            return List.of(token);
        }
        var found = EntityQueries.find(sender, token);
        var result = new ArrayList<String>(found.size());
        for (var entity : found) {
            result.add(entity instanceof Player ? entity.getName() : entity.getUniqueId().toString());
        }
        return result;
    }

    /** Reading a missing value must not grow a scoreboard on every selector match. */
    static Score existing(Objective objective, String entry) {
        Score score = objective instanceof McObjective live ? live.scoreOrNull(entry) : objective.getScore(entry);
        return score != null && score.isScoreSet() ? score : null;
    }
}
