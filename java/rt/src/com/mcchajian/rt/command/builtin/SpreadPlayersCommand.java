package com.mcchajian.rt.command.builtin;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;

import org.bukkit.Location;
import org.bukkit.Server;
import org.bukkit.World;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.scoreboard.Scoreboard;
import org.bukkit.scoreboard.Team;

/**
 * {@code /spreadplayers <centerX> <centerZ> <spreadDistance> <maxRange>
 * <respectTeams> <targets>} —— 把目标玩家真实传送到随机散布点。
 *
 * <p><b>真实路径</b>：{@link Player#teleport(Location)}（{@code McPlayer} 写实体池坐标
 * 并下发 Synchronize Player Position 0x46）；落点高度来自
 * {@link World#getHighestBlockYAt(int, int)}+1（真实方块高度扫描，不是固定 y）。
 *
 * <p>散布算法：在中心 ±maxRange 的方形内随机取点，尽量保证不同组间距 ≥ spreadDistance
 * （最多 64 次尝试）；{@code respectTeams=true} 时同一计分板队伍的成员共享同一落点
 * （通过主计分板 {@code getEntryTeam} 判定）。坐标只取已装载区域，越界落点由
 * {@code teleport} 真实结果决定。
 *
 * <p>权限：{@code minecraft.command.spreadplayers}（默认 OP）。
 */
public final class SpreadPlayersCommand implements BuiltinCommand {

    private static final int PLACEMENT_ATTEMPTS = 64;

    @Override
    public String name() {
        return "spreadplayers";
    }

    @Override
    public String permission() {
        return "minecraft.command.spreadplayers";
    }

    @Override
    public List<String> aliases() {
        return List.of();
    }

    @Override
    public String usage() {
        return "/spreadplayers <centerX> <centerZ> <spreadDistance> <maxRange>"
                + " <respectTeams> <targets>";
    }

    @Override
    public String description() {
        return "把玩家真实传送到随机散布点（可保持同队同点）";
    }

    @Override
    public boolean execute(final CommandSender sender, final String label, final String[] args) {
        if (args == null || args.length < 6) {
            return CommandSupport.usage(sender, this);
        }
        final Double centerX = CommandSupport.parseDouble(args[0]);
        final Double centerZ = CommandSupport.parseDouble(args[1]);
        final Double spread = CommandSupport.parseDouble(args[2]);
        final Double maxRange = CommandSupport.parseDouble(args[3]);
        if (centerX == null || centerZ == null) {
            return CommandSupport.error(sender, "Invalid center coordinate: "
                    + (centerX == null ? args[0] : args[1]));
        }
        if (spread == null || spread.doubleValue() < 0.0d) {
            return CommandSupport.error(sender, "Invalid spread distance: " + args[2]
                    + " (expected a number >= 0)");
        }
        if (maxRange == null || maxRange.doubleValue() <= 0.0d) {
            return CommandSupport.error(sender, "Invalid max range: " + args[3]
                    + " (expected a number > 0)");
        }
        if (spread.doubleValue() > maxRange.doubleValue()) {
            return CommandSupport.error(sender, "Spread distance (" + spread
                    + ") must not be greater than max range (" + maxRange + ")");
        }
        final String respectToken = CommandSupport.lower(args[4]);
        final boolean respectTeams;
        if ("true".equals(respectToken)) {
            respectTeams = true;
        } else if ("false".equals(respectToken)) {
            respectTeams = false;
        } else {
            return CommandSupport.error(sender, "Invalid respectTeams value: " + args[4]
                    + " (expected true|false)");
        }
        // <targets> 可为一个选择器，或直接列多个玩家名（最后一参数位起全部消费）。
        final String targetText = join(args, 5);
        final List<Player> targets = new ArrayList<>();
        for (int i = 5; i < args.length; i++) {
            try {
                targets.addAll(CommandSupport.playerTargets(sender, args[i]));
            } catch (IllegalArgumentException ex) {
                return CommandSupport.error(sender, ex.getMessage());
            }
        }
        if (targets.isEmpty()) {
            if (args.length == 6 && !args[5].startsWith("@")) {
                return CommandSupport.error(sender, "Player not found: " + args[5]);
            }
            return CommandSupport.error(sender, "No player was found matching " + targetText);
        }

        final Server server = CommandSupport.server(sender);
        Scoreboard board = null;
        if (respectTeams && server != null && server.getScoreboardManager() != null) {
            board = server.getScoreboardManager().getMainScoreboard();
        }
        // 分组：respectTeams=true 时同队成员共享落点；否则每人独立。
        final Map<String, List<Player>> groups = new LinkedHashMap<>();
        for (final Player player : targets) {
            String key = "player:" + player.getName();
            if (respectTeams) {
                final Team team = (board == null) ? null : board.getEntryTeam(player.getName());
                if (team != null) {
                    key = "team:" + team.getName();
                }
            }
            groups.computeIfAbsent(key, k -> new ArrayList<>()).add(player);
        }

        final ThreadLocalRandom random = ThreadLocalRandom.current();
        final List<double[]> placed = new ArrayList<>();
        int teleported = 0;
        final double cx = centerX.doubleValue();
        final double cz = centerZ.doubleValue();
        final double range = maxRange.doubleValue();
        final double minDistance = spread.doubleValue();
        for (final List<Player> group : groups.values()) {
            double bestX = cx;
            double bestZ = cz;
            double bestMinDist = -1.0d;
            for (int attempt = 0; attempt < PLACEMENT_ATTEMPTS; attempt++) {
                final double px = Math.round(cx + (random.nextDouble() * 2.0d - 1.0d) * range);
                final double pz = Math.round(cz + (random.nextDouble() * 2.0d - 1.0d) * range);
                double nearest = Double.MAX_VALUE;
                for (final double[] p : placed) {
                    final double dx = p[0] - px;
                    final double dz = p[1] - pz;
                    nearest = Math.min(nearest, Math.sqrt(dx * dx + dz * dz));
                }
                if (nearest > bestMinDist) {
                    bestMinDist = nearest;
                    bestX = px;
                    bestZ = pz;
                }
                if (nearest >= minDistance) {
                    break;
                }
            }
            placed.add(new double[] {bestX, bestZ});
            final int bx = (int) Math.floor(bestX);
            final int bz = (int) Math.floor(bestZ);
            for (final Player player : group) {
                final World world = player.getWorld();
                if (world == null) {
                    CommandSupport.error(sender, "Player " + player.getName()
                            + " has no world to teleport in.");
                    continue;
                }
                final Location current = player.getLocation();
                final int topY = world.getHighestBlockYAt(bx, bz);
                final int y = Math.max(topY + 1, world.getMinHeight() + 1);
                final Location destination = new Location(world, bx + 0.5d, y, bz + 0.5d,
                        current == null ? 0.0f : current.getYaw(),
                        current == null ? 0.0f : current.getPitch());
                try {
                    if (player.teleport(destination)) {
                        teleported++;
                    } else {
                        CommandSupport.error(sender, "Teleport failed for " + player.getName());
                    }
                } catch (RuntimeException ex) {
                    CommandSupport.error(sender, "Teleport failed for " + player.getName()
                            + ": " + ex.getMessage());
                }
            }
        }
        if (teleported == 0) {
            return CommandSupport.error(sender, "No players were spread");
        }
        CommandSupport.send(sender, "Spread " + teleported + " player(s) around "
                + format(cx) + ", " + format(cz)
                + (respectTeams ? " (respecting teams)" : ""));
        return true;
    }

    private static String join(final String[] args, final int from) {
        final StringBuilder sb = new StringBuilder();
        for (int i = from; i < args.length; i++) {
            if (i > from) {
                sb.append(' ');
            }
            sb.append(args[i] == null ? "" : args[i]);
        }
        return sb.toString();
    }

    private static String format(final double value) {
        if (value == Math.rint(value)) {
            return Long.toString((long) value);
        }
        return String.format(java.util.Locale.ROOT, "%.3f", value);
    }

    @Override
    public List<String> tabComplete(final CommandSender sender, final String[] args) {
        if (args == null || args.length == 0) {
            return List.of();
        }
        if (args.length == 5) {
            return List.of("true", "false");
        }
        if (args.length >= 6) {
            return CommandSupport.tabPlayerTargets(sender);
        }
        return List.of();
    }
}
