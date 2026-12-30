package com.mcchajian.rt.command.builtin;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.IntConsumer;
import java.util.function.Predicate;

import org.bukkit.World;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.scoreboard.Scoreboard;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

/** Bounded data-pack command predicates. Compile all branches before the first live evaluation. */
final class CommandPredicates {
    private static final String KIND = "predicate";
    private final CommandJson resources;
    private final Map<String, JsonElement> definitions = new HashMap<>();
    private final Set<String> active = new HashSet<>();
    private final IntConsumer charge;
    private final String unsupported;
    private int remaining = 128;

    private CommandPredicates() {
        resources = new CommandJson("Predicate");
        charge = depth -> {
            if (depth > 16 || --remaining < 0) throw invalid("expansion limit exceeded");
        };
        unsupported = "Unsupported predicate condition: ";
    }

    /** Item conditions share the enclosing modifier's input bytes, depth and operation budget. */
    CommandPredicates(CommandJson resources, IntConsumer charge) {
        this.resources = resources;
        this.charge = charge;
        this.unsupported = "Unsupported item modifier condition: ";
    }

    static boolean evaluate(Predicate<CommandSender> predicate, CommandSender sender) {
        try {
            return predicate.test(sender);
        } catch (IllegalArgumentException invalid) {
            throw invalid;
        } catch (RuntimeException | LinkageError failure) {
            throw new IllegalArgumentException("Predicate data source unavailable: " + failure.getMessage(), failure);
        }
    }

    static List<String> ids() {
        return CommandJson.ids(KIND, Set.of());
    }

    private record Condition(Predicate<CommandSender> test) {}

    static Predicate<CommandSender> compile(String name) {
        return compiled(CommandJson.id(name, KIND), null);
    }

    /** Validate all selector references, sharing one expansion and input budget across repeated clauses. */
    static Predicate<CommandSender> selector(List<String> names) {
        if (names.size() == 1 && !names.getFirst().startsWith("!")) return compile(names.getFirst());
        List<String> filters = new ArrayList<>(names.size());
        for (String raw : names) {
            boolean inverted = raw.startsWith("!");
            String id = CommandJson.id(inverted ? raw.substring(1) : raw, KIND);
            filters.add(inverted ? "!" + id : id);
        }
        // Neither '!' nor ',' is legal within an identifier. A single positive filter
        // can reuse the predicate compiled by execute if predicate, and vice versa.
        return compiled(String.join(",", filters), filters);
    }

    private Predicate<CommandSender> roots(String key, List<String> filters) {
        if (filters == null) return reference(key, 0);
        List<Predicate<CommandSender>> tests = new ArrayList<>(filters.size());
        for (String token : filters) {
            tests.add(token.charAt(0) == '!' ? reference(token.substring(1), 0).negate() : reference(token, 0));
        }
        return combine(tests, true);
    }

    private static Predicate<CommandSender> compiled(String id, List<String> filters) {
        return CommandPrograms.compile(Condition.class, id, () -> {
            CommandPredicates reader = new CommandPredicates();
            Condition condition = new Condition(reader.roots(id, filters));
            return new CommandPrograms.Plan<>(condition, reader.resources.usedBytes(), 128 - reader.remaining);
        }).test();
    }

    private Predicate<CommandSender> reference(String id, int depth) {
        charge.accept(depth);
        if (!active.add(id)) throw new IllegalArgumentException("Cyclic predicate reference: " + id);
        try {
            JsonElement root = definitions.computeIfAbsent(id, key -> {
                String text = resources.source(KIND, key);
                if (text == null) throw new IllegalArgumentException("Unknown predicate: " + key);
                return resources.parse(text, key);
            });
            return root.isJsonArray() ? conditions(root.getAsJsonArray(), true, depth)
                    : condition(root, depth);
        } finally {
            active.remove(id);
        }
    }

    Predicate<CommandSender> conditions(JsonArray terms, boolean all, int depth) {
        if (terms.size() > 128) throw invalid("too many terms");
        List<Predicate<CommandSender>> rules = new ArrayList<>(terms.size());
        for (JsonElement term : terms) rules.add(condition(term, depth));
        return combine(rules, all);
    }

    private static Predicate<CommandSender> combine(List<Predicate<CommandSender>> rules, boolean all) {
        if (rules.size() == 1) return rules.getFirst();
        return sender -> {
            for (Predicate<CommandSender> rule : rules) {
                if (rule.test(sender) != all) return !all;
            }
            return all;
        };
    }

    private Predicate<CommandSender> condition(JsonElement term, int depth) {
        charge.accept(depth);
        JsonObject obj = object(term, "condition");
        String key = CommandJson.id(string(obj.get("condition"), "condition"), "condition");
        return switch (key) {
            case "minecraft:reference" -> {
                fields(obj, "condition", "name");
                yield reference(CommandJson.id(string(obj.get("name"), "name"), KIND), depth + 1);
            }
            case "minecraft:inverted" -> {
                fields(obj, "condition", "term");
                yield condition(obj.get("term"), depth + 1).negate();
            }
            case "minecraft:all_of", "minecraft:any_of" -> {
                fields(obj, "condition", "terms");
                if (!obj.has("terms") || !obj.get("terms").isJsonArray()) throw invalid("expected terms array");
                yield conditions(obj.getAsJsonArray("terms"), key.equals("minecraft:all_of"), depth + 1);
            }
            case "minecraft:random_chance" -> {
                fields(obj, "condition", "chance");
                double chance = number(obj.get("chance"), "chance");
                if (chance < 0 || chance > 1) throw invalid("chance must be between 0 and 1");
                yield sender -> ThreadLocalRandom.current().nextDouble() < chance;
            }
            case "minecraft:value_check" -> {
                fields(obj, "condition", "value", "range");
                int value = integer(obj.get("value"), "value");
                Range bounds = range(obj.get("range"), true);
                yield sender -> bounds.accepts(value);
            }
            case "minecraft:time_check" -> {
                fields(obj, "condition", "value", "period");
                Range range = range(obj.get("value"), true);
                int period = obj.has("period") ? integer(obj.get("period"), "period") : 0;
                if (obj.has("period") && period <= 0) throw invalid("period must be positive");
                yield sender -> {
                    long time = world(sender).getFullTime();
                    return range.accepts(period == 0 ? time : Math.floorMod(time, period));
                };
            }
            case "minecraft:weather_check" -> {
                fields(obj, "condition", "raining", "thundering");
                Boolean rain = flag(obj, "raining"), thunder = flag(obj, "thundering");
                yield sender -> {
                    World w = world(sender);
                    return (rain == null || rain == w.hasStorm()) && (thunder == null || thunder == w.isThundering());
                };
            }
            case "minecraft:location_check" -> PredicateLocation.compile(obj, charge, depth);
            case "minecraft:entity_properties" -> {
                fields(obj, "condition", "entity", "predicate");
                requireThis(obj);
                Predicate<Player> test = PredicateLocation.player(obj.get("predicate"), charge, depth);
                yield sender -> sender instanceof Player player && test.test(ExecuteCommand.actualPlayer(player));
            }
            case "minecraft:entity_scores" -> scores(obj);
            default -> throw new IllegalArgumentException(unsupported + key);
        };
    }

    private static void requireThis(JsonObject obj) {
        if (!"this".equals(string(obj.get("entity"), "entity"))) {
            throw invalid("only the 'this' entity is available");
        }
    }

    private static Predicate<CommandSender> scores(JsonObject obj) {
        fields(obj, "condition", "entity", "scores");
        requireThis(obj);
        JsonObject scores = object(obj.get("scores"), "scores");
        if (scores.size() > 64) throw invalid("too many scores");
        Map<String, Range> tests = new LinkedHashMap<>();
        for (var field : scores.entrySet()) {
            String name = field.getKey();
            if (name.isBlank() || name.length() > 128) throw invalid("score objective");
            tests.put(name, range(field.getValue(), true));
        }
        return sender -> {
            if (!(sender instanceof Player player)) return false;
            var server = CommandSupport.server(sender);
            if (server == null || server.getScoreboardManager() == null) throw invalid("scoreboard unavailable");
            Scoreboard board = server.getScoreboardManager().getMainScoreboard();
            for (var test : tests.entrySet()) {
                var objective = board.getObjective(test.getKey());
                if (objective == null) return false;
                var score = objective.getScore(player.getName());
                if (!score.isScoreSet() || !test.getValue().accepts(score.getScore())) return false;
            }
            return true;
        };
    }

    private static World world(CommandSender sender) {
        World world = CommandSupport.world(sender);
        if (world == null) throw invalid("world unavailable");
        return world;
    }

    static IllegalArgumentException invalid(String reason) {
        return new IllegalArgumentException("Invalid predicate: " + reason);
    }

    static JsonObject object(JsonElement element, String label) {
        if (element == null || !element.isJsonObject()) throw invalid("expected " + label + " object");
        return element.getAsJsonObject();
    }

    static void fields(JsonObject obj, String... names) {
        Set<String> allowed = Set.of(names);
        for (String key : obj.keySet()) {
            if (!allowed.contains(key)) throw invalid("unsupported field " + key);
        }
    }

    static List<String> choices(JsonElement value, String name) {
        if (value == null) throw invalid("missing " + name);
        if (!value.isJsonArray()) return List.of(string(value, name));
        var array = value.getAsJsonArray();
        if (array.size() == 0 || array.size() > 64) throw invalid("expected 1..64 " + name);
        List<String> keys = new ArrayList<>(array.size());
        for (var elem : array) keys.add(string(elem, name));
        return keys;
    }

    static Boolean flag(JsonObject obj, String name) {
        if (!obj.has(name)) return null;
        JsonElement e = obj.get(name);
        if (!e.isJsonPrimitive() || !e.getAsJsonPrimitive().isBoolean()) throw invalid("expected boolean " + name);
        return e.getAsBoolean();
    }

    static String string(JsonElement element, String label) {
        if (element == null || !element.isJsonPrimitive() || !element.getAsJsonPrimitive().isString()
                || element.getAsString().isEmpty()) throw invalid("expected string " + label);
        return element.getAsString();
    }

    static double number(JsonElement element, String label) {
        if (element == null || !element.isJsonPrimitive() || !element.getAsJsonPrimitive().isNumber()
                || !Double.isFinite(element.getAsDouble())) throw invalid("expected number " + label);
        return element.getAsDouble();
    }

    static int integer(JsonElement element, String label) {
        number(element, label);
        try {
            return element.getAsBigDecimal().intValueExact();
        } catch (ArithmeticException | NumberFormatException ex) {
            throw invalid("expected integer " + label);
        }
    }

    record Range(double min, double max) {
        boolean accepts(double value) { return value >= min && value <= max; }
    }

    static Range range(JsonElement elem, boolean integral) {
        if (elem != null && elem.isJsonPrimitive()) {
            double value = integral ? integer(elem, "value") : number(elem, "value");
            return new Range(value, value);
        }
        JsonObject obj = object(elem, "range");
        fields(obj, "min", "max");
        double min = obj.has("min") ? integral ? integer(obj.get("min"), "min")
                : number(obj.get("min"), "min") : Double.NEGATIVE_INFINITY;
        double max = obj.has("max") ? integral ? integer(obj.get("max"), "max")
                : number(obj.get("max"), "max") : Double.POSITIVE_INFINITY;
        if (min > max) throw invalid("minimum exceeds maximum");
        return new Range(min, max);
    }
}
