package com.mcchajian.rt.command.builtin;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.mcchajian.rt.command.builtin.BlockStates.Resolved;
import com.mcchajian.rt.command.builtin.FeaturePlan.Feature;
import com.mcchajian.rt.command.builtin.FeaturePlan.Provider;
import com.mcchajian.rt.command.builtin.FeaturePlan.Range;
import com.mcchajian.rt.command.builtin.FeaturePlan.Target;
import com.mcchajian.rt.command.builtin.FeaturePlan.Tree;

/** Bounded per-invocation compiler for configured and placed features, in pack priority order. */
final class ConfiguredFeatures {
    private static final String CONFIGURED = "configured_feature";
    private static final String PLACED = "placed_feature";
    private static final Pattern PROPERTY = Pattern.compile("[a-z0-9_]+");
    private final Map<String, Feature> compiled = new HashMap<>();
    private final Set<String> resolving = new HashSet<>();
    private int remainingNodes = 128;
    private int remainingStates = 1024;

    private final CommandJson resources = new CommandJson("Feature");

    static String id(String raw) { return CommandJson.id(raw, "feature"); }

    static List<String> ids() { return CommandJson.ids(CONFIGURED, FeaturePresets.ids()); }

    Feature compile(String name) {
        return reference(CONFIGURED, id(name), 0);
    }

    private void visit(int depth) {
        if (depth > 16 || --remainingNodes < 0) {
            throw new IllegalArgumentException("Feature reference limit exceeded");
        }
    }

    private Feature reference(String kind, String id, int depth) {
        visit(depth);
        String key = kind + "|" + id;
        Feature cached = compiled.get(key);
        if (cached != null) return cached;
        if (!resolving.add(key)) throw new IllegalArgumentException("Cyclic feature reference: " + id);
        try {
            String text = resources.source(kind, id);
            Feature feature;
            if (text != null) {
                JsonObject root = object(resources.parse(text, id), id);
                feature = CONFIGURED.equals(kind) ? configured(root, depth + 1) : placed(root, depth + 1);
            } else if (CONFIGURED.equals(kind)) {
                feature = FeaturePresets.resolve(id);
            } else {
                throw new IllegalArgumentException("Unknown placed feature: " + id);
            }
            compiled.put(key, feature);
            return feature;
        } finally {
            resolving.remove(key);
        }
    }

    private static JsonObject object(JsonElement value, String field) {
        if (value != null && value.isJsonObject()) return value.getAsJsonObject();
        throw new IllegalArgumentException("Expected feature object: " + field);
    }

    private static JsonObject object(JsonObject root, String field) {
        return object(root.get(field), field);
    }

    private static JsonArray array(JsonObject root, String key, int min, int max) {
        JsonElement value = root.get(key);
        if (value != null && value.isJsonArray()) {
            JsonArray array = value.getAsJsonArray();
            if (array.size() >= min && array.size() <= max) return array;
        }
        throw new IllegalArgumentException("Expected " + min + ".." + max + " entries in feature " + key);
    }

    private static String text(JsonElement value, String key) {
        if (value != null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isString()) {
            return value.getAsString();
        }
        throw new IllegalArgumentException("Expected feature string: " + key);
    }

    private static String string(JsonObject root, String key) {
        return text(root.get(key), key);
    }

    private static String type(JsonObject root) {
        String type = id(string(root, "type"));
        return type.startsWith("minecraft:") ? type.substring(10) : type;
    }

    private static boolean bool(JsonObject root, String key, boolean defaultValue) {
        JsonElement value = root.get(key);
        if (value == null) return defaultValue;
        if (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isBoolean()) {
            throw new IllegalArgumentException("Expected feature boolean: " + key);
        }
        return value.getAsBoolean();
    }

    private static int integer(JsonObject root, String key, int min, int max) {
        JsonElement value = root.get(key);
        if (value != null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isNumber()) {
            try {
                int number = Integer.parseInt(value.getAsString());
                if (number >= min && number <= max) return number;
            } catch (NumberFormatException ignored) {
                // Reject fractional values and overflow.
            }
        }
        throw new IllegalArgumentException("Expected feature " + key + " in " + min + ".." + max);
    }

    private static double chance(JsonObject root, String key) {
        JsonElement value = root.get(key);
        if (value != null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isNumber()) {
            double n = value.getAsDouble();
            if (n >= 0 && n <= 1) return n;
        }
        throw new IllegalArgumentException("Expected probability for " + key);
    }

    private static Range range(JsonObject root, String key, int min, int max) {
        if (root.has(key) && root.get(key).isJsonObject()) {
            JsonObject v = object(root, key);
            if ("uniform".equals(type(v))) {
                int low = integer(v, "min_inclusive", min, max);
                return new Range(low, integer(v, "max_inclusive", low, max));
            }
            throw new IllegalArgumentException("Unsupported feature range provider: " + type(v));
        }
        int n = integer(root, key, min, max);
        return new Range(n, n);
    }

    private Resolved state(JsonObject value) {
        if (--remainingStates < 0) throw new IllegalArgumentException("Feature block state limit exceeded");
        String name = id(string(value, "Name"));
        if (!value.has("Properties")) return BlockStates.resolve(name);
        Map<String, String> props = new LinkedHashMap<>();
        for (Map.Entry<String, JsonElement> e : object(value, "Properties").entrySet()) {
            String key = e.getKey(), val = text(e.getValue(), key);
            if (!PROPERTY.matcher(key).matches() || !PROPERTY.matcher(val).matches() || props.size() >= 32) {
                throw new IllegalArgumentException("Invalid feature block properties for " + name);
            }
            props.put(key, val);
        }
        if (props.isEmpty()) return BlockStates.resolve(name);
        StringBuilder token = new StringBuilder(name).append('[');
        props.forEach((key, val) -> token.append(key).append('=').append(val).append(','));
        token.setCharAt(token.length() - 1, ']');
        Resolved resolved = BlockStates.resolve(token.toString());
        if (!name.startsWith("minecraft:")
                && !BlockStates.statePropsOf(resolved.state).entrySet().containsAll(props.entrySet())) {
            throw new IllegalArgumentException("Unsupported feature block properties for " + name);
        }
        return resolved;
    }

    static Provider constant(String name) {
        Resolved state = BlockStates.resolve(name);
        return random -> state;
    }

    static Provider rotated(Resolved base) {
        Resolved[] states = {FeaturePlan.with(base, "axis", "x"), FeaturePlan.with(base, "axis", "y"),
                FeaturePlan.with(base, "axis", "z")};
        return random -> states[random.nextInt(states.length)];
    }

    static Provider weighted(Resolved[] states, int[] weights) {
        int sum = 0;
        for (int weight : weights) sum += weight;
        int total = sum;
        return random -> {
            int index = random.nextInt(total);
            for (int i = 0; i < weights.length; i++) {
                index -= weights[i];
                if (index < 0) return states[i];
            }
            throw new IllegalStateException("Invalid feature weights");
        };
    }

    private Provider provider(JsonObject root, String key) {
        JsonObject source = object(root, key);
        return switch (type(source)) {
            case "simple_state_provider" -> {
                Resolved value = state(object(source, "state"));
                yield random -> value;
            }
            case "rotated_block_provider" -> rotated(state(object(source, "state")));
            case "weighted_state_provider" -> {
                JsonArray entries = array(source, "entries", 1, 128);
                int[] weights = new int[entries.size()];
                Resolved[] states = new Resolved[entries.size()];
                for (int i = 0; i < states.length; ++i) {
                    JsonObject entry = object(entries.get(i), "entries");
                    weights[i] = integer(entry, "weight", 1, 1000000);
                    states[i] = state(object(entry, "data"));
                }
                yield weighted(states, weights);
            }
            default -> throw new IllegalArgumentException("Unsupported feature state provider: " + type(source));
        };
    }

    private Feature configured(JsonElement value, int depth) {
        visit(depth);
        if (value != null && value.isJsonPrimitive()) {
            return reference(CONFIGURED, id(text(value, "feature")), depth + 1);
        }
        JsonObject root = object(value, "feature");
        String type = type(root);
        JsonObject config = object(root, "config");
        return switch (type) {
            case "simple_block" -> {
                if (bool(config, "schedule_tick", false)) {
                    throw new IllegalArgumentException("Unsupported simple_block schedule_tick");
                }
                Provider material = provider(config, "to_place");
                yield (plan, pos) -> plan.simple(pos, material);
            }
            case "block_pile" -> {
                Provider material = provider(config, "state_provider");
                yield (plan, pos) -> plan.pile(pos, material);
            }
            case "forest_rock" -> {
                Resolved material = state(object(config, "state"));
                yield (plan, pos) -> plan.rock(pos, material, FeaturePresets.ROCK_GROUND);
            }
            case "tree" -> tree(config);
            case "ore", "replace_single_block" -> ore(config, "ore".equals(type));
            case "random_patch" -> {
                int count = config.has("tries") ? integer(config, "tries", 1, 1024) : 128;
                int xz = config.has("xz_spread") ? integer(config, "xz_spread", 0, 64) : 7;
                int y = config.has("y_spread") ? integer(config, "y_spread", 0, 32) : 3;
                Feature nested = placed(config.get("feature"), depth + 1);
                yield (plan, pos) -> plan.patch(pos, nested, count, xz, y);
            }
            case "simple_random_selector" -> {
                List<Feature> choices = new ArrayList<>();
                for (JsonElement entry : array(config, "features", 1, 64)) {
                    choices.add(placed(entry, depth + 1));
                }
                yield (plan, pos) -> plan.run(choices.get(plan.random.nextInt(choices.size())), pos);
            }
            case "random_boolean_selector" -> {
                Feature yes = placed(config.get("feature_true"), depth + 1);
                Feature no = placed(config.get("feature_false"), depth + 1);
                yield (plan, pos) -> plan.run(plan.random.nextBoolean() ? yes : no, pos);
            }
            case "random_selector" -> {
                JsonArray entries = array(config, "features", 0, 64);
                Feature fallback = placed(config.get("default"), depth + 1);
                Feature[] options = new Feature[entries.size()];
                double[] chances = new double[entries.size()];
                for (int i = 0; i < options.length; i++) {
                    JsonObject entry = object(entries.get(i), "features");
                    chances[i] = chance(entry, "chance");
                    options[i] = placed(entry.get("feature"), depth + 1);
                }
                yield (plan, pos) -> {
                    for (int i = 0; i < options.length; i++) {
                        if (plan.random.nextDouble() < chances[i]) return plan.run(options[i], pos);
                    }
                    return plan.run(fallback, pos);
                };
            }
            default -> throw new IllegalArgumentException("Unsupported configured feature type: " + type);
        };
    }

    private Feature placed(JsonElement value, int depth) {
        visit(depth);
        if (value != null && value.isJsonPrimitive()) {
            return reference(PLACED, id(text(value, "placed feature")), depth + 1);
        }
        JsonObject root = object(value, "placed feature");
        List<Set<String>> filters = new ArrayList<>();
        for (JsonElement entry : array(root, "placement", 0, 16)) {
            JsonObject modifier = object(entry, "placement");
            if (!"block_predicate_filter".equals(type(modifier))) {
                throw new IllegalArgumentException("Unsupported feature placement modifier: " + type(modifier));
            }
            JsonObject predicate = object(modifier, "predicate");
            if (!"matching_blocks".equals(type(predicate)) || predicate.has("offset")) {
                throw new IllegalArgumentException("Unsupported feature block predicate: " + type(predicate));
            }
            JsonElement blocks = predicate.get("blocks");
            Set<String> accepted = new HashSet<>();
            if (blocks != null && blocks.isJsonArray()) {
                for (JsonElement b : array(predicate, "blocks", 1, 64)) accepted.add(id(text(b, "blocks")));
            } else {
                accepted.add(id(text(blocks, "blocks")));
            }
            filters.add(accepted);
        }
        Feature nested = configured(root.get("feature"), depth + 1);
        if (filters.isEmpty()) return nested;
        return (plan, pos) -> {
            for (Set<String> filter : filters) {
                if (!filter.contains(plan.id(pos))) return false;
            }
            return plan.run(nested, pos);
        };
    }

    private Feature ore(JsonObject config, boolean vein) {
        int size = vein ? integer(config, "size", 1, 64) : 1;
        double discard = vein && config.has("discard_chance_on_air_exposure")
                ? chance(config, "discard_chance_on_air_exposure") : 0.0;
        List<Target> targets = new ArrayList<>();
        for (JsonElement element : array(config, "targets", 1, 32)) {
            JsonObject entry = object(element, "targets");
            JsonObject target = object(entry, "target");
            String predicate = id(string(target, "predicate_type"));
            Set<String> matches;
            if ("minecraft:tag_match".equals(predicate)) {
                matches = FeaturePresets.tag(id(string(target, "tag")));
            } else if ("minecraft:block_match".equals(predicate)) {
                String block = id(string(target, "block"));
                // No block entity data is staged by FeaturePlan. Only allow natural terrain.
                if (!FeaturePresets.ROCK_GROUND.contains(block)) {
                    throw new IllegalArgumentException("Unsupported feature replacement target: " + block);
                }
                matches = Set.of(block);
            } else {
                throw new IllegalArgumentException("Unsupported feature target predicate: " + predicate);
            }
            targets.add(new Target(matches, state(object(entry, "state"))));
        }
        return (plan, pos) -> plan.ore(pos, size, discard, targets);
    }

    private Feature tree(JsonObject config) {
        JsonObject trunk = object(config, "trunk_placer");
        JsonObject foliage = object(config, "foliage_placer");
        JsonObject size = object(config, "minimum_size");
        if (!"straight_trunk_placer".equals(type(trunk)) || config.has("root_placer")
                || !"two_layers_feature_size".equals(type(size)) || size.has("min_clipped_height")
                || array(config, "decorators", 0, 64).size() != 0) {
            throw new IllegalArgumentException("Unsupported tree trunk, size, roots or decorators");
        }
        String shape = type(foliage);
        String height = switch (shape) {
            case "blob_foliage_placer", "pine_foliage_placer" -> "height";
            case "spruce_foliage_placer" -> "trunk_height";
            default -> throw new IllegalArgumentException("Unsupported tree foliage: " + shape);
        };
        Tree tree = new Tree(provider(config, "trunk_provider"), provider(config, "foliage_provider"),
                provider(config, "dirt_provider"), bool(config, "force_dirt", false),
                integer(trunk, "base_height", 1, 32), integer(trunk, "height_rand_a", 0, 24),
                integer(trunk, "height_rand_b", 0, 24), shape, range(foliage, height, 0, 16),
                range(foliage, "radius", 0, 8), range(foliage, "offset", 0, 8),
                size.has("limit") ? integer(size, "limit", 0, 64) : 1,
                size.has("lower_size") ? integer(size, "lower_size", 0, 8) : 0,
                size.has("upper_size") ? integer(size, "upper_size", 0, 8) : 1,
                bool(config, "ignore_vines", false));
        return (plan, pos) -> plan.tree(pos, tree);
    }
}
