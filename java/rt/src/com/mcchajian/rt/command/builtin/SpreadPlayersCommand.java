package com.mcchajian.rt.command.builtin;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;

import com.mcchajian.rt.BlockRegistry;
import com.mcchajian.rt.NativeBridge;
import com.mcchajian.rt.command.CommandResults;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Server;
import org.bukkit.World;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.scoreboard.Scoreboard;
import org.bukkit.scoreboard.Team;

/**
 * Spread players or teams onto loaded surfaces in the execution dimension.
 * Ground checks and horizontal separation precede all teleport requests.
 */
public final class SpreadPlayersCommand implements BuiltinCommand {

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
                + " [under <maxHeight>] <respectTeams> <targets>";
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
        final Location origin = ExecuteCommand.commandOrigin(sender);
        final Double centerX = center(args[0], origin, true);
        final Double centerZ = center(args[1], origin, false);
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
        if (maxRange == null || maxRange <= 0.0d || maxRange > 30000000) {
            return CommandSupport.error(sender, "Invalid max range: " + args[3]
                    + " (expected a number > 0 and <= 30000000)");
        }
        if (spread.doubleValue() > maxRange.doubleValue()) {
            return CommandSupport.error(sender, "Spread distance (" + spread
                    + ") must not be greater than max range (" + maxRange + ")");
        }
        final int dimension = ExecuteCommand.commandDimension(sender);
        if (dimension < 0 || dimension > 2) return CommandSupport.error(sender, "Player dimension unavailable");
        final boolean under = "under".equalsIgnoreCase(args[4]);
        final int respectIndex = under ? 6 : 4;
        if (args.length <= respectIndex + 1) return CommandSupport.usage(sender, this);
        final int limit = dimension == 0 ? 318 : 254;
        final int minimum = dimension == 0 ? -63 : 1;
        int ceiling = limit;
        if (under) {
            final Integer requested = CommandSupport.parseInt(args[5]);
            if (requested == null || requested < minimum) {
                return CommandSupport.error(sender, "Invalid maximum height: " + args[5]
                        + " (minimum " + minimum + ")");
            }
            ceiling = Math.min(limit, requested);
        }
        final String respectToken = CommandSupport.lower(args[respectIndex]);
        final boolean respectTeams;
        if ("true".equals(respectToken)) {
            respectTeams = true;
        } else if ("false".equals(respectToken)) {
            respectTeams = false;
        } else {
            return CommandSupport.error(sender, "Invalid respectTeams value: " + args[respectIndex]
                    + " (expected true|false)");
        }
        // <targets> 可为一个选择器，或直接列多个玩家名（最后一参数位起全部消费）。
        final int first = respectIndex + 1;
        final Map<String, Player> targets = new LinkedHashMap<>();
        for (int i = first; i < args.length; i++) {
            try {
                for (Player selected : CommandSupport.playerTargets(sender, args[i])) {
                    final Player target = CommandSupport.targetPlayer(selected);
                    targets.putIfAbsent(target.getName(), target);
                }
            } catch (IllegalArgumentException ex) {
                return CommandSupport.error(sender, ex.getMessage());
            }
        }
        if (targets.isEmpty()) {
            if (args.length == first + 1 && !args[first].startsWith("@")) {
                return CommandSupport.error(sender, "Player not found: " + args[first]);
            }
            return CommandSupport.error(sender, "No player was found matching " + join(args, first));
        }

        final Server server = CommandSupport.server(sender);
        Scoreboard board = null;
        if (respectTeams && server != null && server.getScoreboardManager() != null) {
            board = server.getScoreboardManager().getMainScoreboard();
        }
        // 分组：respectTeams=true 时同队成员共享落点；否则每人独立。
        final Map<String, List<Player>> groups = new LinkedHashMap<>();
        for (final Player player : targets.values()) {
            String key = "player:" + player.getName();
            if (respectTeams) {
                final Team team = (board == null) ? null : board.getEntryTeam(player.getName());
                if (team != null) {
                    key = "team:" + team.getName();
                }
            }
            groups.computeIfAbsent(key, k -> new ArrayList<>()).add(player);
        }

        final World world = CommandSupport.world(sender);
        if (world == null) return CommandSupport.error(sender, "No world is available.");
        final List<Location> positions;
        try {
            positions = new Terrain(dimension, ceiling).plan(world, groups.size(), centerX, centerZ,
                    maxRange, spread);
        } catch (LinkageError | UnsupportedOperationException unavailable) {
            return CommandSupport.error(sender, "Spread terrain is unavailable.");
        }
        if (positions.size() != groups.size()) {
            return CommandSupport.error(sender, "Could not spread players: no safe loaded positions"
                    + " satisfying the requested distance and height");
        }
        int teleported = 0, complete = 0, index = 0;
        for (final List<Player> group : groups.values()) {
            final Location destination = positions.get(index++);
            boolean accepted = true;
            for (final Player player : group) {
                try {
                    if (TeleportCommand.move(player, destination, dimension, false)) {
                        ++teleported;
                        continue;
                    }
                } catch (RuntimeException unavailable) {
                    // A disconnected player or plugin veto can still refuse a prepared move.
                }
                accepted = false;
                CommandSupport.send(sender, "Teleport failed for " + player.getName() + ".");
            }
            if (accepted) ++complete;
        }
        CommandResults.report(complete);
        if (teleported == 0) return CommandSupport.error(sender, "No players were spread");
        CommandSupport.send(sender, "Spread " + teleported + " player(s) around "
                + TeleportCommand.format(centerX) + ", " + TeleportCommand.format(centerZ)
                + (respectTeams ? " (respecting teams)" : ""));
        return complete > 0;
    }

    /** Scan only loaded columns and reserve all destinations before moving anyone. */
    private static final class Terrain {
        private static final int ABSENT = Integer.MIN_VALUE;
        private static final int MAX_COLUMNS = 1024;
        private final int dimension;
        private final int bottom;
        private final int height;
        private final long[] column;
        private final Map<Long, Integer> heights = new HashMap<>();
        private int comparisons = 262144;

        Terrain(int dimension, int ceiling) {
            this.dimension = dimension;
            bottom = dimension == 0 ? -64 : 0;
            // ceiling is the highest permitted feet position. Read its head cell too.
            height = ceiling + 2 - bottom;
            column = new long[2 * height];
        }

        private int feet(int x, int z) {
            final long key = ((long) x << 32) | (z & 0xffffffffL);
            final Integer cached = heights.get(key);
            if (cached != null) return cached;
            if (heights.size() == MAX_COLUMNS) return ABSENT;
            int result = ABSENT;
            if (NativeBridge.worldReadCommandBlocks(dimension, x, bottom, z, 1, height, 1, column)
                    == height) {
                for (int i = height - 1; i >= 0; --i) {
                    final int state = (int) column[2 * i];
                    if (BlockStates.isAir(state)) continue;
                    if (i + 2 < height && safeFloor(state)) result = bottom + i + 1;
                    // Never search through a fluid, hazardous surface or solid roof.
                    break;
                }
            }
            heights.put(key, result);
            return result;
        }

        private static boolean safeFloor(int state) {
            final Material material = BlockRegistry.materialOfState(state);
            if (material == null || !material.isSolid()) return false;
            return switch (material) {
                case CACTUS, MAGMA_BLOCK, CAMPFIRE, SOUL_CAMPFIRE, FIRE, SOUL_FIRE,
                        POWDER_SNOW, SWEET_BERRY_BUSH, WITHER_ROSE, POINTED_DRIPSTONE,
                        LAVA, WATER, BUBBLE_COLUMN -> false;
                case GLASS, TINTED_GLASS, ICE, PACKED_ICE, BLUE_ICE -> true;
                default -> material.isOccluding() || material.name().endsWith("_STAINED_GLASS");
            };
        }

        private boolean farEnough(List<Location> reserved, double x, double z, double minimumSquared) {
            if (minimumSquared == 0) return true;
            for (Location previous : reserved) {
                if (--comparisons < 0) return false;
                double dx = previous.getX() - x, dz = previous.getZ() - z;
                if (dx * dx + dz * dz < minimumSquared) return false;
            }
            return true;
        }

        List<Location> plan(World world, int groups, double cx, double cz, double radius, double spread) {
            // Test the actual half-block centres, including on the negative side of zero.
            int x0 = (int) Math.max(-30000000, Math.ceil(cx - radius - 0.5));
            int z0 = (int) Math.max(-30000000, Math.ceil(cz - radius - 0.5));
            int x1 = (int) Math.min(29999999, Math.floor(cx + radius - 0.5));
            int z1 = (int) Math.min(29999999, Math.floor(cz + radius - 0.5));
            if (x1 < x0 || z1 < z0) return List.of();
            final int width = x1 - x0 + 1;
            final long area = (long) width * (z1 - z0 + 1);
            if (spread > 0 && groups > area) return List.of();
            final ThreadLocalRandom rng = ThreadLocalRandom.current();
            final int size = (int) Math.min(area, MAX_COLUMNS);
            final long[] candidates = new long[size];
            // Small squares are exhaustive. Large squares use a bounded random sample.
            for (int i = 0; i < size; ++i) candidates[i] = size == area ? i : rng.nextLong(area);
            final List<Location> reserved = new ArrayList<>(groups);
            final double minimumSquared = spread * spread;
            for (int attempt = 0; attempt < 4; ++attempt) {
                reserved.clear();
                for (int i = 0; i < size; ++i) {
                    final int j = rng.nextInt(i, size);
                    final long index = candidates[j];
                    candidates[j] = candidates[i];
                    candidates[i] = index;
                    final int x = x0 + (int) (index % width), z = z0 + (int) (index / width);
                    if (comparisons < 0) return List.of();
                    if (!farEnough(reserved, x + 0.5, z + 0.5, minimumSquared)) continue;
                    final int y = feet(x, z);
                    if (y == ABSENT) continue;
                    reserved.add(new Location(world, x + 0.5, y, z + 0.5));
                    if (reserved.size() == groups) return reserved;
                }
                if (reserved.isEmpty()) return List.of();
                if (spread == 0) {
                    while (reserved.size() < groups) reserved.add(reserved.get(rng.nextInt(reserved.size())));
                    return reserved;
                }
            }
            return List.of();
        }
    }

    private static Double center(String token, Location origin, boolean x) {
        final boolean relative = token.startsWith("~");
        if (relative && origin == null) return null;
        final Double value = "~".equals(token) ? Double.valueOf(0)
                : CommandSupport.parseDouble(relative ? token.substring(1) : token);
        if (value == null) return null;
        final double result = value + (relative ? (x ? origin.getX() : origin.getZ()) : 0);
        return result >= -30000000 && result < 30000000 ? result : null;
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

    @Override
    public List<String> tabComplete(final CommandSender sender, final String[] args) {
        if (args == null || args.length == 0) {
            return List.of();
        }
        if (args.length == 5) return List.of("true", "false", "under");
        if (args.length >= 6 && "under".equalsIgnoreCase(args[4])) {
            if (args.length == 6) return List.of();
            if (args.length == 7) return List.of("true", "false");
        }
        if (args.length >= 6) return CommandSupport.tabPlayerTargets(sender);
        return List.of();
    }
}
