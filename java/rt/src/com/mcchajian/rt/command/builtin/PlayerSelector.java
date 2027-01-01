package com.mcchajian.rt.command.builtin;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;
import java.util.regex.Pattern;

import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Server;
import org.bukkit.World;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.scoreboard.Objective;
import org.bukkit.scoreboard.Score;
import org.bukkit.scoreboard.Scoreboard;
import org.bukkit.scoreboard.Team;
import org.bukkit.util.BoundingBox;

import com.mcchajian.rt.command.CommandResults;
import com.mcchajian.rt.command.CommandFunctions;
import com.mcchajian.rt.command.RegistryTags;
import com.mcchajian.rt.command.Snbt;

/**
 * Shared selector parser. Player commands require a positive player type for @e / @n.
 * Read-only entity queries allow live non-player candidates, with a separate parse cache key.
 * Parse every clause up front, even when nobody is online or an earlier filter excludes everyone.
 */
final class PlayerSelector {
    private static final Pattern NUMBER = Pattern.compile("-?(?:[0-9]+(?:\\.[0-9]*)?|\\.[0-9]+)");
    private static final int MAX_OPTIONS = 64;

    private record Text(String value, boolean inverted) {
        boolean matches(String actual) { return value.equals(actual) != inverted; }
    }

    private record TypeTest(Set<String> ids, boolean inverted) {
        boolean matches(String actual) { return ids.contains(actual) != inverted; }
    }

    private record Range(double min, double max) {
        boolean contains(double n) { return min <= n && n <= max; }
        boolean angle(double n) {
            double low = Double.isInfinite(min) ? -180 : wrap(min);
            double high = Double.isInfinite(max) ? 180 : wrap(max);
            double angle = wrap(n);
            return low <= high ? angle >= low && angle <= high : angle >= low || angle <= high;
        }
        private static double wrap(double n) {
            n %= 360;
            return n >= 180 ? n - 360 : n < -180 ? n + 360 : n;
        }
    }

    // The sign of key encodes nearest/furthest. Keep input order on ties,
    // including the cutoff where a bounded heap replaces its worst element.
    private record Hit<T>(T entity, double key, int order) implements Comparable<Hit<T>> {
        @Override public int compareTo(Hit<T> other) {
            int compared = Double.compare(key, other.key);
            return compared != 0 ? compared : Integer.compare(order, other.order);
        }
    }

    private final char type;
    private final Set<String> unique = new HashSet<>();
    private final Set<String> negative = new HashSet<>();
    private final List<Text> names = new ArrayList<>();
    private final List<Text> tags = new ArrayList<>();
    private final List<Text> teams = new ArrayList<>();
    private final List<Text> modes = new ArrayList<>();
    private final Map<String, int[]> scores = new LinkedHashMap<>();
    private List<String> predicates;
    private List<TypeTest> entityTypes;
    private EntityNbtFilter nbt;
    private AdvancementSelector advancements;
    private Class<? extends Entity> family;
    private boolean playerType;
    private String sort;
    private int limit;
    private Double x, y, z, dx, dy, dz;
    private Range distance, pitch, yaw;
    private int[] level;

    private PlayerSelector(char type) {
        this.type = type;
        sort = switch (type) {
            case 'p', 'n' -> "nearest";
            case 'r' -> "random";
            default -> "arbitrary";
        };
        limit = type == 'a' || type == 'e' ? Integer.MAX_VALUE : 1;
    }

    private static final class Cache {
        final Map<String, PlayerSelector> selectors = new HashMap<>();
        int characters;
    }

    static PlayerSelector parse(String target) {
        return parse(target, false);
    }

    static List<? extends Entity> entities(CommandSender sender, String target) {
        PlayerSelector selector = parse(target, true);
        if (selector.playersOnly()) return selector.select(sender);
        return selector.query(sender, EntityQueries.candidates(sender, selector.spatial(),
                selector.includesPlayers(), selector.family));
    }

    private boolean includesPlayers() {
        if (entityTypes == null) return true;
        for (TypeTest type : entityTypes) if (!type.matches("minecraft:player")) return false;
        return true;
    }

    private boolean playersOnly() {
        return playerType || level != null || advancements != null || !modes.isEmpty();
    }

    private static PlayerSelector parse(String target, boolean entityRead) {
        // Only the parsed options are stable across forks. Candidate players, permissions,
        // positions, scores and live predicate results must be resolved for each branch.
        Cache cache = CommandResults.forkLocal(Cache.class, Cache::new);
        if (cache == null) return read(target, entityRead);
        String cacheKey = entityRead ? "entities:" + target : target;
        if (target.indexOf('#') >= 0) cacheKey = CommandFunctions.resourceGeneration() + ":" + cacheKey;
        PlayerSelector prior = cache.selectors.get(cacheKey);
        if (prior != null) return prior;
        PlayerSelector parsed = read(target, entityRead);
        if (cache.selectors.size() < 32 && cache.characters + target.length() <= 32768) {
            cache.selectors.put(cacheKey, parsed);
            cache.characters += target.length();
        }
        return parsed;
    }

    private static PlayerSelector read(String target, boolean entityRead) {
        if (entityRead && (target.equals("@e") || target.equals("@n"))) {
            return new PlayerSelector(target.charAt(1));
        }
        if (target.length() < 4 || target.charAt(0) != '@' || "aprsen".indexOf(target.charAt(1)) < 0
                || target.charAt(2) != '[' || !target.endsWith("]")) {
            throw new IllegalArgumentException("Unsupported player selector " + target
                    + ". Use @a, @p, @r, @s or an explicit player type.");
        }
        if (target.length() > 8192) throw invalid("selector length limit exceeded");
        PlayerSelector result = new PlayerSelector(target.charAt(1));
        String options = target.substring(3, target.length() - 1).strip();
        if (!options.isEmpty()) {
            int start = 0, count = 0;
            int depth = 0;
            char[] closing = null;
            char quote = 0;
            for (int i = 0; i <= options.length(); ++i) {
                char c = i == options.length() ? ',' : options.charAt(i);
                if (quote != 0) {
                    if (c == '\\') ++i;
                    else if (c == quote) quote = 0;
                } else if (c == '\'' || c == '"') {
                    quote = c;
                } else if (c == '{' || c == '[') {
                    if (depth == 0 && c == '[') throw invalid("unexpected bracket");
                    if (closing == null) closing = new char[32];
                    if (depth == closing.length) throw invalid("selector nesting limit exceeded");
                    closing[depth++] = c == '{' ? '}' : ']';
                } else if (c == '}' || c == ']') {
                    if (depth == 0 || closing[--depth] != c) throw invalid("unexpected '" + c + "'");
                } else if (c == ',' && depth == 0) {
                    if (++count > MAX_OPTIONS) throw invalid("too many options");
                    String option = options.substring(start, i);
                    int eq = option.indexOf('=');
                    if (eq <= 0) throw invalid("expected option=value");
                    result.accept(option.substring(0, eq).strip(), option.substring(eq + 1).strip());
                    start = i + 1;
                }
            }
            if (quote != 0 || depth != 0) throw invalid("unterminated option");
        }
        if (entityRead && !result.playersOnly() && (result.predicates != null || !result.tags.isEmpty())) {
            throw invalid("tag and predicate filters require type=minecraft:player");
        }
        if (!entityRead && (result.type == 'e' || result.type == 'n') && !result.playerType) {
            throw invalid("entity selectors require type=minecraft:player");
        }
        return result;
    }

    private static IllegalArgumentException invalid(String problem) {
        return new IllegalArgumentException("Invalid player selector: " + problem);
    }

    private static double number(String key, String raw) {
        if (raw.length() > 64 || !NUMBER.matcher(raw).matches()) throw invalid("invalid " + key + ": " + raw);
        double value = Double.parseDouble(raw);
        if (!Double.isFinite(value)) throw invalid("invalid " + key + ": " + raw);
        return value;
    }

    private static Range range(String key, String raw, boolean rotation) {
        int split = raw.indexOf("..");
        if (raw.isEmpty() || raw.equals("..")) throw invalid("empty " + key + " range");
        double min = split == 0 ? (rotation ? Double.NEGATIVE_INFINITY : 0)
                : number(key, split < 0 ? raw : raw.substring(0, split));
        double max = split < 0 ? min : split + 2 == raw.length() ? Double.POSITIVE_INFINITY
                : number(key, raw.substring(split + 2));
        if (!rotation && (min < 0 || min > max)) throw invalid("invalid " + key + " range");
        return new Range(min, max);
    }

    private void accept(String key, String value) {
        if ("nbt".equals(key)) {
            if (nbt == null) nbt = new EntityNbtFilter();
            try {
                nbt.add(value);
            } catch (IllegalArgumentException malformed) {
                throw invalid(malformed.getMessage());
            }
            return;
        }
        if ("predicate".equals(key)) {
            if (predicates == null) predicates = new ArrayList<>();
            predicates.add(value);
            return;
        }
        boolean inverted = value.startsWith("!");
        boolean invertible = switch (key) {
            case "name", "gamemode", "team", "tag", "type" -> true;
            default -> false;
        };
        if (!"tag".equals(key)) {
            if (invertible && inverted) {
                if (unique.contains(key)) throw invalid("duplicate " + key);
                negative.add(key);
            } else if (!unique.add(key) || negative.contains(key)) {
                throw invalid("duplicate " + key);
            }
        }
        if (invertible) {
            String raw = inverted ? value.substring(1).stripLeading() : value;
            if (!raw.isEmpty() && (raw.charAt(0) == '"' || raw.charAt(0) == '\'')) {
                if (raw.length() < 2 || raw.charAt(0) != raw.charAt(raw.length() - 1)) throw invalid(key);
                raw = ((com.mcchajian.rt.inventory.Nbt.StringTag)
                        com.mcchajian.rt.command.Snbt.parse(raw)).value();
            } else if (raw.indexOf('=') >= 0 || raw.indexOf('{') >= 0 || raw.indexOf('"') >= 0
                    || raw.indexOf('\'') >= 0 || raw.indexOf('!') >= 0 || raw.indexOf(' ') >= 0) {
                throw invalid("invalid " + key);
            }
            Text text = new Text(raw, inverted);
            switch (key) {
                case "name" -> {
                    if (raw.isEmpty()) throw invalid("empty name");
                    names.add(text);
                }
                case "tag" -> tags.add(text);
                case "type" -> acceptType(raw, inverted);
                case "team" -> teams.add(text);
                case "gamemode" -> {
                    if (!List.of("creative", "survival", "adventure", "spectator").contains(raw)) {
                        throw invalid("invalid gamemode: " + raw);
                    }
                    modes.add(text);
                }
                default -> throw invalid(key);
            }
            return;
        }
        switch (key) {
            case "sort" -> {
                if (type == 's' || !List.of("nearest", "furthest", "random", "arbitrary").contains(value)) {
                    throw invalid("invalid sort: " + value);
                }
                sort = value;
            }
            case "limit" -> {
                Integer parsed = CommandSupport.parseInt(value);
                if (type == 's' || parsed == null || parsed < 1) throw invalid("invalid limit: " + value);
                limit = parsed;
            }
            case "level" -> {
                level = ExecuteCommand.parseScoreRange(value);
                if (level == null || (!value.startsWith("..") && level[0] < 0) || level[1] < 0) {
                    throw invalid("invalid level range");
                }
            }
            case "scores" -> readScores(value);
            case "advancements" -> {
                try {
                    advancements = AdvancementSelector.read(value);
                } catch (IllegalArgumentException malformed) {
                    throw invalid(malformed.getMessage());
                }
            }
            case "distance" -> distance = range(key, value, false);
            case "x_rotation" -> pitch = range(key, value, true);
            case "y_rotation" -> yaw = range(key, value, true);
            case "x" -> x = number(key, value);
            case "y" -> y = number(key, value);
            case "z" -> z = number(key, value);
            case "dx" -> dx = number(key, value);
            case "dy" -> dy = number(key, value);
            case "dz" -> dz = number(key, value);
            default -> throw invalid("unknown option " + key);
        }
    }

    private void acceptType(String raw, boolean inverted) {
        Set<String> values;
        try {
            if (raw.startsWith("#")) {
                String id = CommandResources.id(raw.substring(1), "entity type tag");
                values = RegistryTags.current("entity_types").members(id);
                if (values == null) throw new IllegalArgumentException("Unknown entity type tag: #" + id);
            } else {
                values = Set.of(EntityQueries.validateType(raw));
            }
        } catch (IllegalArgumentException badType) {
            throw invalid(badType.getMessage());
        }
        if (entityTypes == null) entityTypes = new ArrayList<>();
        entityTypes.add(new TypeTest(values, inverted));
        playerType = !inverted && values.size() == 1 && values.contains("minecraft:player");
        if (!inverted && !playerType) {
            for (String id : values) {
                Class<? extends Entity> candidate = EntityQueries.family(id);
                if (family != null && family != candidate) {
                    family = null;
                    break;
                }
                family = candidate;
            }
        }
    }

    private void readScores(String value) {
        if (!value.startsWith("{") || !value.endsWith("}")) throw invalid("expected scores={objective=range}");
        String content = value.substring(1, value.length() - 1).strip();
        if (content.isEmpty()) return;
        for (String test : content.split(",", -1)) {
            int eq = test.indexOf('=');
            if (eq <= 0 || scores.size() >= MAX_OPTIONS) throw invalid("invalid score filter");
            String key = test.substring(0, eq).strip();
            if (key.isEmpty() || key.indexOf(' ') >= 0) throw invalid("invalid score filter");
            int[] range = ExecuteCommand.parseScoreRange(test.substring(eq + 1).strip());
            if (range == null || scores.put(key, range) != null) throw invalid("invalid score range for " + key);
        }
    }

    List<Player> select(CommandSender sender) {
        Player cursor = CommandSupport.senderPlayer(sender);
        Server server = CommandSupport.server(sender);
        Collection<? extends Player> candidates = type == 's'
                ? (cursor == null ? List.of() : List.of(ExecuteCommand.actualPlayer(cursor)))
                : server == null ? List.of() : server.getOnlinePlayers();
        return query(sender, candidates);
    }

    private boolean spatial() {
        return dx != null || dy != null || dz != null || x != null || y != null || z != null || distance != null;
    }

    private <T extends Entity> List<T> query(CommandSender sender, Collection<? extends T> candidates) {
        var filter = predicates == null ? null : CommandPredicates.selector(predicates);
        if (candidates.isEmpty()) return List.of();
        Snbt.MatchBudget comparisons = nbt == null ? null : new Snbt.MatchBudget(262144);
        boolean box = dx != null || dy != null || dz != null;
        boolean spatial = spatial();
        boolean byDistance = sort.equals("nearest") || sort.equals("furthest");
        Location origin = null;
        if ((box || distance != null || byDistance) && (x == null || y == null || z == null)) {
            origin = ExecuteCommand.commandOrigin(sender);
            if (origin == null) {
                World world = CommandSupport.world(sender);
                if (world != null) origin = world.getSpawnLocation();
            }
            if (origin == null) throw invalid("a source position is required");
        }
        double ox = x != null ? x : origin == null ? 0 : origin.getX();
        double oy = y != null ? y : origin == null ? 0 : origin.getY();
        double oz = z != null ? z : origin == null ? 0 : origin.getZ();
        BoundingBox bounds = box ? bounds(ox, oy, oz) : null;
        Scoreboard board = null;
        if (!teams.isEmpty() || !scores.isEmpty()) {
            Server server = CommandSupport.server(sender);
            if (server == null || server.getScoreboardManager() == null
                    || (board = server.getScoreboardManager().getMainScoreboard()) == null) {
                throw invalid("scoreboard unavailable");
            }
        }
        int dimension = spatial ? ExecuteCommand.commandDimension(sender) : 0;
        boolean random = sort.equals("random"), reverse = sort.equals("furthest");
        boolean single = limit == 1;
        int count = 0;
        T best = null;
        double bestKey = 0;
        var results = single ? null : new ArrayList<T>(Math.min(Math.min(candidates.size(), limit), 64));
        // Avoid materializing a ranked list for the common @p/@n and @a cases.
        // When a limited ordered selection overflows, retain just its best k.
        var ordered = !single && byDistance ? new ArrayList<Hit<T>>() : null;
        PriorityQueue<Hit<T>> top = null;
        for (T candidate : candidates) {
            // Non-player candidates were enumerated only in the requested worlds.
            if (spatial && candidate instanceof Player player
                    && ExecuteCommand.sourceDimension(player) != dimension) continue;
            if ((type == 'e' || type == 'n') && candidate.isDead()) continue;
            if (!matches(candidate, board)) continue;
            if (bounds != null && !bounds.overlaps(candidate.getBoundingBox())) continue;
            double squared = 0;
            if (pitch != null || yaw != null) {
                Location pos = candidate.getLocation();
                if (pitch != null && !pitch.angle(pos.getPitch())) continue;
                if (yaw != null && !yaw.angle(pos.getYaw())) continue;
                squared = squared(pos.getX() - ox, pos.getY() - oy, pos.getZ() - oz);
            } else if (distance != null || byDistance) {
                squared = distanceSquared(candidate, ox, oy, oz);
            }
            if (distance != null && !distance.contains(Math.sqrt(squared))) continue;
            if (advancements != null && (!(candidate instanceof Player player)
                    || !advancements.matches(CommandSupport.targetPlayer(player)))) continue;
            if (nbt != null && !nbt.test(candidate, comparisons)) continue;
            // Entity selectors evaluate a predicate at the candidate, even when
            // an outer execute has moved its command origin or switched dimensions.
            if (filter != null && (!(candidate instanceof Player player)
                    || !CommandPredicates.evaluate(filter, player))) continue;
            count++;
            double key = reverse ? -squared : squared;
            if (single) {
                if (!byDistance && !random) return List.of(candidate);
                if (best == null || (random ? ThreadLocalRandom.current().nextInt(count) == 0
                        : Double.compare(key, bestKey) < 0)) {
                    best = candidate;
                    bestKey = key;
                }
            } else if (!byDistance) {
                if (count <= limit) {
                    results.add(candidate);
                    if (!random && count == limit) break;
                } else {
                    // Reservoir sampling keeps the subset uniform without retaining rejected hits.
                    int index = ThreadLocalRandom.current().nextInt(count);
                    if (index < limit) results.set(index, candidate);
                }
            } else if (count <= limit) {
                ordered.add(new Hit<>(candidate, key, count));
            } else {
                if (top == null) {
                    top = new PriorityQueue<>(limit, Comparator.reverseOrder());
                    top.addAll(ordered);
                    ordered.clear();
                }
                // A later tie cannot displace a previous match.
                if (Double.compare(key, top.element().key()) < 0) {
                    top.remove();
                    top.add(new Hit<>(candidate, key, count));
                }
            }
        }
        if (single) return best == null ? List.of() : List.of(best);
        if (byDistance) {
            if (top != null) ordered.addAll(top);
            ordered.sort(null);
            for (Hit<T> hit : ordered) results.add(hit.entity());
        } else if (random) {
            Collections.shuffle(results, ThreadLocalRandom.current());
        }
        return List.copyOf(results);
    }

    static double distanceSquared(Entity candidate, double x, double y, double z) {
        if (candidate instanceof com.mcchajian.rt.bukkit.McPlayer actual) {
            return squared(actual.getX() - x, actual.getY() - y, actual.getZ() - z);
        }
        Location pos = candidate.getLocation();
        return squared(pos.getX() - x, pos.getY() - y, pos.getZ() - z);
    }

    private static double squared(double a, double b, double c) { return a * a + b * b + c * c; }

    private BoundingBox bounds(double x, double y, double z) {
        double a = dx == null ? 0 : dx, b = dy == null ? 0 : dy, c = dz == null ? 0 : dz;
        return new BoundingBox(x + Math.min(a, 0), y + Math.min(b, 0), z + Math.min(c, 0),
                x + Math.max(a, 0) + 1, y + Math.max(b, 0) + 1, z + Math.max(c, 0) + 1);
    }

    private boolean matches(Entity candidate, Scoreboard board) {
        if (entityTypes != null) {
            String id = EntityQueries.type(candidate);
            for (TypeTest filter : entityTypes) if (!filter.matches(id)) return false;
        }
        for (Text name : names) if (!name.matches(candidate.getName())) return false;
        Player player = candidate instanceof Player p ? p : null;
        if (player == null && (playersOnly() || !tags.isEmpty())) return false;
        if (level != null && !inside(player.getLevel(), level)) return false;
        if (!modes.isEmpty()) {
            GameMode mode = player.getGameMode();
            for (Text filter : modes) if (!filter.matches(CommandSupport.lower(mode.name()))) return false;
        }
        if (!tags.isEmpty()) {
            Set<String> actual = player.getScoreboardTags();
            for (Text tag : tags) {
                boolean found = tag.value.isEmpty() ? actual.isEmpty() : actual.contains(tag.value);
                if (found == tag.inverted) return false;
            }
        }
        if (board == null) return true;
        String scoreHolder = player == null ? candidate.getUniqueId().toString() : player.getName();
        if (!teams.isEmpty()) {
            Team current = board.getEntryTeam(scoreHolder);
            String name = current == null ? "" : current.getName();
            for (Text team : teams) if (!team.matches(name)) return false;
        }
        for (var filter : scores.entrySet()) {
            Objective objective = board.getObjective(filter.getKey());
            if (objective == null) return false;
            Score score = ScoreHolders.existing(objective, scoreHolder);
            if (score == null || !inside(score.getScore(), filter.getValue())) return false;
        }
        return true;
    }

    private static boolean inside(int n, int[] pair) { return n >= pair[0] && n <= pair[1]; }
}
