package com.mcchajian.rt.command;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.util.Random;

/** Numerical providers and item-count functions. All trials share the enclosing roll's budget. */
final class LootNumbers {
    private final String id;
    private final Random random;
    private final LootTables.Evaluation work;

    LootNumbers(String id, Random random, LootTables.Evaluation work) {
        this.id = id;
        this.random = random;
        this.work = work;
    }

    private IllegalArgumentException invalid(String why) {
        return new IllegalArgumentException("Loot table " + id + ": " + why);
    }

    private int checked(long value) {
        if (value < Integer.MIN_VALUE || value > Integer.MAX_VALUE) {
            throw invalid("item count out of range");
        }
        return (int) value;
    }

    private double number(JsonElement input, String field) {
        if (input == null || !input.isJsonPrimitive() || !input.getAsJsonPrimitive().isNumber()
                || !Double.isFinite(input.getAsDouble())) {
            throw invalid(field + " must be a finite number");
        }
        return input.getAsDouble();
    }

    private int exact(JsonElement input, String field) {
        double value = number(input, field);
        if (value != (int) value) throw invalid(field + " must be an integer");
        return (int) value;
    }

    private int floor(double value, String field) {
        double result = Math.floor(value);
        if (result < Integer.MIN_VALUE || result > Integer.MAX_VALUE) throw invalid(field + " out of range");
        return (int) result;
    }

    private String key(JsonObject object, String name, String fallback) {
        JsonElement value = object.get(name);
        if (value == null) return fallback;
        if (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString()) {
            throw invalid(name + " must be a string");
        }
        String raw = value.getAsString();
        return raw.startsWith("minecraft:") ? raw.substring(10) : raw;
    }

    int integer(JsonElement input, int fallback, String field) {
        return input == null ? fallback : floor(sample(input, true, field), field);
    }

    /** Uniform integer bounds are inclusive. Looting uses the continuous provider instead. */
    private double sample(JsonElement input, boolean whole, String field) {
        if (input == null || !input.isJsonObject()) return number(input, field);
        JsonObject provider = input.getAsJsonObject();
        String type = key(provider, "type", "uniform");
        return switch (type) {
            case "constant" -> number(provider.get("value"), field);
            case "uniform" -> {
                double min = sample(provider.get("min"), whole, field);
                double max = sample(provider.get("max"), whole, field);
                if (max < min) throw invalid(field + " has max < min");
                if (whole) yield random.nextLong(floor(min, field), (long) floor(max, field) + 1L);
                if (min < -Float.MAX_VALUE || max > Float.MAX_VALUE) throw invalid(field + " out of range");
                yield min == max ? min : min + (max - min) * random.nextFloat();
            }
            case "binomial" -> {
                if (!provider.has("n") || !provider.has("p")) throw invalid(field + " binomial needs n and p");
                int n = integer(provider.get("n"), 0, field);
                yield binomial(n, sample(provider.get("p"), false, field));
            }
            default -> throw invalid(field + " provider type " + type + " is not supported");
        };
    }

    private int binomial(long trials, double probability) {
        if (trials < 0 || !(probability >= 0 && probability <= 1)) {
            throw invalid("invalid binomial trial count or probability");
        }
        work.charge(trials, id);
        if (probability == 0) return 0;
        if (probability == 1) return (int) trials;
        int successes = 0;
        for (int i = 0; i < trials; ++i) if (random.nextFloat() < probability) ++successes;
        return successes;
    }

    int set(int before, JsonObject function) {
        JsonElement add = function.get("add");
        if (add != null && (!add.isJsonPrimitive() || !add.getAsJsonPrimitive().isBoolean())) {
            throw invalid("set_count.add must be a boolean");
        }
        if (!function.has("count")) throw invalid("set_count needs count");
        int value = integer(function.get("count"), 1, "set_count.count");
        return add != null && add.getAsBoolean() ? checked((long) before + value) : value;
    }

    int limit(int before, JsonObject function) {
        JsonElement range = function.get("limit");
        if (range == null) throw invalid("limit_count needs limit");
        if (!range.isJsonObject()) return exact(range, "limit_count.limit");
        JsonObject bounds = range.getAsJsonObject();
        if (!bounds.has("min") && !bounds.has("max")) throw invalid("limit_count needs a lower or upper bound");
        int low = integer(bounds.get("min"), Integer.MIN_VALUE, "limit_count.min");
        int high = integer(bounds.get("max"), Integer.MAX_VALUE, "limit_count.max");
        if (low > high) throw invalid("limit_count has max < min");
        return Math.clamp(before, low, high);
    }

    int looting(int before, JsonObject function, int level) {
        if (level <= 0) return before;
        String enchantment = key(function, "enchantment", "looting");
        if (!"looting".equals(enchantment)) throw invalid("unsupported attacker enchantment " + enchantment);
        float extra = level * (float) sample(function.get("count"), false, "enchanted_count_increase.count");
        if (!Float.isFinite(extra) || extra >= 2147483648f || extra < -2147483648f) {
            throw invalid("item count out of range");
        }
        int result = checked((long) before + Math.round(extra));
        if (!function.has("limit")) return result;
        int limit = exact(function.get("limit"), "enchanted_count_increase.limit");
        if (limit < 0) throw invalid("enchanted_count_increase needs a nonnegative limit");
        return limit == 0 ? result : Math.min(result, limit);
    }

    int bonus(int before, JsonObject function, int level) {
        String formula = key(function, "formula", "uniform_bonus_count");
        JsonElement params = function.get("parameters");
        if (params != null && !params.isJsonObject()) throw invalid("apply_bonus needs object parameters");
        JsonObject settings = params == null ? null : params.getAsJsonObject();
        return switch (formula) {
            case "binomial_with_bonus_count" -> {
                if (settings == null) throw invalid("binomial_with_bonus_count needs parameters");
                int extra = exact(settings.get("extra"), "apply_bonus.extra");
                if (extra < 0) throw invalid("negative apply_bonus.extra");
                double p = number(settings.get("probability"), "apply_bonus.probability");
                yield checked((long) before + binomial((long) level + extra, p));
            }
            case "uniform_bonus_count" -> {
                int multiplier = settings == null || !settings.has("bonusMultiplier") ? 1
                        : exact(settings.get("bonusMultiplier"), "apply_bonus.bonusMultiplier");
                if (multiplier < 0) throw invalid("negative apply_bonus.bonusMultiplier");
                long max = (long) multiplier * level;
                yield checked(before + (max == 0 ? 0L : random.nextLong(max + 1L)));
            }
            case "ore_drops" -> {
                long multiplier = level <= 0 ? 1L : Math.max(1L, random.nextLong((long) level + 2));
                yield checked(before * multiplier);
            }
            default -> throw invalid("apply_bonus formula " + formula + " is not supported");
        };
    }
}
