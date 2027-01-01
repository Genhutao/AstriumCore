package com.mcchajian.rt.command.builtin;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.Random;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Predicate;

import org.bukkit.Material;
import org.bukkit.command.CommandSender;
import org.bukkit.inventory.ItemStack;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.mcchajian.rt.command.EnchantmentTags;
import com.mcchajian.rt.command.Snbt;
import com.mcchajian.rt.inventory.ItemComponentDefaults;
import com.mcchajian.rt.inventory.Nbt;

/**
 * Compile a bounded graph of data pack item modifiers. Each invocation edits a detached,
 * round-trip-checked stack. A failure in a later operation cannot publish an earlier result.
 */
public final class ItemModifiers {
    private static final String KIND = "item_modifier";
    private final CommandJson resources = new CommandJson("Item modifier");
    private final EnchantmentTags enchantmentTags = new EnchantmentTags();
    private final Map<String, JsonElement> definitions = new HashMap<>();
    private final Set<String> active = new HashSet<>();
    private int remaining = 128;
    private final CommandPredicates predicates = new CommandPredicates(resources, this::visit);

    private ItemModifiers() {}

    @FunctionalInterface
    private interface Transform {
        void edit(ItemArgument stack, CommandSender sender);
    }

    /** Only the unbound transform is cached. Each branch resolves its own execution context. */
    record Operation(Transform transform, CommandSender sender) {
        ItemStack apply(ItemStack source) {
            if (source == null || source.isEmpty()) return null;
            ItemArgument value = ItemArgument.copy(source);
            transform.edit(value, sender);
            return value.finish();
        }
    }

    private record NumberValue(double low, double high) {
        int integer() { return integer(null); }
        int integer(Random rng) {
            int min = (int) Math.floor(low), max = (int) Math.floor(high);
            return min == max ? min : (rng == null ? ThreadLocalRandom.current() : rng).nextInt(min, max + 1);
        }
        double decimal(Random rng) {
            return low == high ? low : (rng == null ? ThreadLocalRandom.current() : rng).nextDouble(low, high);
        }
    }

    static List<String> ids() {
        return CommandJson.ids(KIND, Set.of());
    }

    static Operation compile(CommandSender sender, String name) {
        String id = CommandJson.id(name, "item modifier");
        Transform transform = CommandPrograms.compile(Transform.class, id, () -> {
            ItemModifiers reader = new ItemModifiers();
            Transform code = reader.reference(id, 0);
            return new CommandPrograms.Plan<>(code, reader.resources.usedBytes(), 128 - reader.remaining);
        });
        return new Operation(transform, sender);
    }

    private void visit(int depth) {
        if (depth > 16 || --remaining < 0) throw new IllegalArgumentException("Item modifier expansion limit exceeded");
    }

    private Transform reference(String id, int depth) {
        visit(depth);
        if (!active.add(id)) throw new IllegalArgumentException("Cyclic item modifier reference: " + id);
        try {
            JsonElement definition = definitions.computeIfAbsent(id, key -> {
                String text = resources.source(KIND, key);
                if (text == null) throw new IllegalArgumentException("Unknown item modifier: " + key);
                return resources.parse(text, key);
            });
            // Expand each use separately so sharing never bypasses the command's operation cap.
            return operation(definition, depth + 1);
        } finally {
            active.remove(id);
        }
    }

    private static IllegalArgumentException invalid(String field) {
        return new IllegalArgumentException("Invalid item modifier " + field);
    }

    private static String string(JsonObject parent, String field) {
        JsonElement v = parent.get(field);
        if (v == null || !v.isJsonPrimitive() || !v.getAsJsonPrimitive().isString()) throw invalid(field);
        return v.getAsString();
    }

    private static JsonObject object(JsonElement element, String field) {
        if (element == null || !element.isJsonObject()) throw invalid(field);
        return element.getAsJsonObject();
    }

    private static JsonArray array(JsonObject parent, String field) {
        JsonElement v = parent.get(field);
        if (v == null || !v.isJsonArray() || v.getAsJsonArray().size() > 128) throw invalid(field);
        return v.getAsJsonArray();
    }

    private static boolean flag(JsonObject parent, String field) {
        JsonElement v = parent.get(field);
        if (v == null) return false;
        if (!v.isJsonPrimitive() || !v.getAsJsonPrimitive().isBoolean()) throw invalid(field);
        return v.getAsBoolean();
    }

    private static double literal(JsonElement v, String field) {
        if (v != null && v.isJsonPrimitive() && v.getAsJsonPrimitive().isNumber()) {
            double n = v.getAsDouble();
            if (n >= -1000000000 && n <= 1000000000) return n;
        }
        throw invalid(field);
    }

    private static NumberValue number(JsonElement v, String field) {
        if (v != null && v.isJsonObject()) {
            JsonObject obj = v.getAsJsonObject();
            String type = CommandJson.id(string(obj, "type"), "number provider");
            if ("minecraft:uniform".equals(type)) {
                double min = literal(obj.get("min"), field);
                double max = literal(obj.get("max"), field);
                if (max < min) throw invalid(field);
                return new NumberValue(min, max);
            }
            if (!"minecraft:constant".equals(type)) {
                throw new IllegalArgumentException("Unsupported modifier number provider: " + type);
            }
            v = obj.get("value");
        }
        double n = literal(v, field);
        return new NumberValue(n, n);
    }

    private Transform sequence(JsonArray array, int depth) {
        List<Transform> steps = new ArrayList<>();
        for (JsonElement entry : array) steps.add(operation(entry, depth + 1));
        return (item, sender) -> {
            for (Transform step : steps) {
                if (item.count <= 0) break;
                step.edit(item, sender);
            }
        };
    }

    private Transform operation(JsonElement element, int depth) {
        visit(depth);
        if (element != null && element.isJsonArray()) return sequence(element.getAsJsonArray(), depth);
        JsonObject fn = object(element, "function");
        String key = CommandJson.id(string(fn, "function"), "item function");
        Transform edit = switch (key) {
            case "minecraft:sequence" -> sequence(array(fn, "functions"), depth);
            case "minecraft:reference" ->
                    reference(CommandJson.id(string(fn, "name"), "item modifier"), depth + 1);
            case "minecraft:set_count" -> {
                NumberValue count = number(fn.get("count"), "count");
                boolean add = flag(fn, "add");
                yield (item, sender) -> item.count = Math.clamp((add ? item.count : 0) + count.integer(), 0, item.max());
            }
            case "minecraft:limit_count" -> limit(fn.get("limit"));
            case "minecraft:enchant_randomly", "minecraft:enchant_with_levels" -> {
                var options = enchantmentTags.compile(fn);
                NumberValue levels = key.endsWith("with_levels") ? number(fn.get("levels"), "levels") : null;
                yield (item, sender) -> {
                    var roll = options.roll(item.finish(), levels == null ? null : levels.integer(),
                            ThreadLocalRandom.current());
                    if (!roll.isEmpty()) setLevels(item, roll, false, true);
                };
            }
            default -> patch(key, fn, null);
        };
        if (!fn.has("conditions")) return edit;
        Predicate<CommandSender> guard = predicates.conditions(array(fn, "conditions"), true, depth + 1);
        return (item, sender) -> {
            if (CommandPredicates.evaluate(guard, sender)) edit.edit(item, sender);
        };
    }

    /** LootTables already evaluated the function's conditions in its own context. */
    public static ItemStack applyLootPatch(ItemStack stack, String key, JsonObject fn) {
        return applyLootPatch(stack, key, fn, null);
    }

    public static ItemStack applyLootPatch(ItemStack stack, String key, JsonObject fn, Random rng) {
        ItemArgument item = ItemArgument.copy(stack);
        patch(key, fn, rng).edit(item, null);
        return item.finish();
    }

    /** Only component transforms with no sender or external reference may run in a loot table. */
    private static Transform patch(String key, JsonObject fn, Random rng) {
        return switch (key) {
            case "minecraft:set_item" -> {
                ItemStack replacement = ItemArgument.prototype(string(fn, "item"));
                yield (item, sender) -> item.type(replacement);
            }
            case "minecraft:set_damage" -> damage(fn, rng);
            case "minecraft:set_enchantments" -> enchantments(fn, rng);
            case "minecraft:set_components" -> components(fn);
            case "minecraft:set_custom_data" -> customData(fn);
            case "minecraft:set_name" -> name(fn);
            case "minecraft:set_lore" -> lore(fn);
            case "minecraft:set_potion" -> {
                String potion = CommandJson.id(string(fn, "id"), "potion");
                yield (item, sender) -> item.components.put("minecraft:potion_contents",
                        new Nbt.CompoundTag().putString("potion", potion));
            }
            default -> throw new IllegalArgumentException("Unsupported item modifier function: " + key);
        };
    }

    private static Transform limit(JsonElement value) {
        if (value == null) throw invalid("limit");
        if (!value.isJsonObject()) {
            int exact = (int) Math.floor(literal(value, "limit"));
            return (item, sender) -> item.count = Math.clamp(exact, 0, item.max());
        }
        JsonObject range = value.getAsJsonObject();
        if (!range.has("min") && !range.has("max")) throw invalid("limit");
        NumberValue min = range.has("min") ? number(range.get("min"), "min") : new NumberValue(0, 0);
        NumberValue max = range.has("max") ? number(range.get("max"), "max") : new NumberValue(64, 64);
        return (item, sender) -> {
            int low = min.integer(), high = max.integer();
            if (low > high) throw invalid("limit range");
            item.count = Math.clamp(Math.clamp(item.count, low, high), 0, item.max());
        };
    }

    private static Transform damage(JsonObject fn, Random rng) {
        NumberValue fraction = number(fn.get("damage"), "damage");
        boolean add = flag(fn, "add");
        return (item, sender) -> {
            int max = ItemComponentDefaults.maxDamage(item.material());
            if (max <= 0) throw new IllegalArgumentException("Item does not have durability");
            int old = item.components.get("minecraft:damage") instanceof Nbt.IntTag n ? n.value() : 0;
            double remaining = fraction.decimal(rng) + (add ? 1.0 - (double) old / max : 0);
            int damage = (int) Math.floor((1.0 - Math.clamp(remaining, 0.0, 1.0)) * max);
            item.components.putInt("minecraft:damage", damage);
        };
    }

    private static Transform enchantments(JsonObject fn, Random rng) {
        JsonObject entries = object(fn.get("enchantments"), "enchantments");
        if (entries.size() > 64) throw invalid("enchantments");
        Map<String, NumberValue> levels = new LinkedHashMap<>();
        for (var e : entries.entrySet()) {
            String key = CommandJson.id(e.getKey(), "enchantment");
            if (!key.startsWith("minecraft:") || EnchantCommand.resolveEnchantment(key) == null) {
                throw new IllegalArgumentException("Unknown enchantment: " + key);
            }
            if (levels.put(key, number(e.getValue(), "enchantment level")) != null) throw invalid(key);
        }
        boolean add = flag(fn, "add");
        return (item, sender) -> {
            Map<String, Integer> rolled = new LinkedHashMap<>();
            levels.forEach((name, value) -> rolled.put(name, value.integer(rng)));
            setLevels(item, rolled, add, false);
        };
    }

    public static ItemStack applyLootEnchantments(ItemStack stack, Map<String, Integer> rolled) {
        if (rolled.isEmpty()) return stack;
        ItemArgument item = ItemArgument.copy(stack);
        setLevels(item, rolled, false, true);
        return item.finish();
    }

    private static void setLevels(ItemArgument item, Map<String, Integer> levels, boolean add, boolean upgrade) {
        final boolean plain = item.material() == Material.BOOK;
        final boolean book = plain || item.material() == Material.ENCHANTED_BOOK;
        final String field = book ? "minecraft:stored_enchantments" : "minecraft:enchantments";
        // Prefer stored levels. Only migrate an old active-only book when no stored patch
        // exists, and never merge unrelated active and stored components on a modern book.
        final boolean migrate = book && item.components.get(field) == null
                && item.components.get("minecraft:enchantments") != null;
        final String source = migrate ? "minecraft:enchantments" : field;
        Nbt.CompoundTag result = new Nbt.CompoundTag();
        if (item.components.get(source) instanceof Nbt.CompoundTag old) {
            result.entries().putAll(old.entries());
        }
        levels.forEach((key, value) -> {
            int before = result.get(key) instanceof Nbt.IntTag old ? old.value() : 0;
            int after = Math.clamp(upgrade ? Math.max(before, value) : add ? before + value : value, 0, 255);
            if (after == 0) result.entries().remove(key);
            else result.putInt(key, after);
        });
        if (plain && !result.isEmpty()) {
            // A slot cannot hold the converted book and a stack of the unused books.
            if (item.count != 1) throw invalid("set_enchantments requires a single book");
            item.type(new ItemStack(Material.ENCHANTED_BOOK, 1));
        }
        if (migrate) item.components.entries().remove(source);
        if (result.isEmpty()) item.components.entries().remove(field);
        else item.components.put(field, result);
    }

    private static Transform components(JsonObject fn) {
        JsonObject entries = object(fn.get("components"), "components");
        if (entries.size() > 64) throw invalid("components");
        Map<String, Nbt.Tag> patch = new LinkedHashMap<>();
        for (var e : entries.entrySet()) {
            String key = CommandJson.id(e.getKey(), "component");
            if (patch.put(key, Nbt.fromJson(e.getValue())) != null) throw invalid(key);
        }
        return (item, sender) -> item.components.entries().putAll(patch);
    }

    private static Transform customData(JsonObject fn) {
        JsonElement value = fn.get("tag");
        Nbt.CompoundTag patch;
        if (value != null && value.isJsonObject()) patch = (Nbt.CompoundTag) Nbt.fromJson(value);
        else patch = Snbt.parseCompound(string(fn, "tag"));
        return (item, sender) -> item.components.put("minecraft:custom_data",
                merge(item.components.get("minecraft:custom_data"), patch));
    }

    private static Nbt.CompoundTag merge(Nbt.Tag old, Nbt.CompoundTag patch) {
        Nbt.CompoundTag out = new Nbt.CompoundTag();
        if (old instanceof Nbt.CompoundTag existing) out.entries().putAll(existing.entries());
        patch.entries().forEach((key, value) -> out.put(key, value instanceof Nbt.CompoundTag nested
                ? merge(out.get(key), nested) : value));
        return out;
    }

    private static Nbt.Tag text(JsonElement value) {
        if (value == null || (!value.isJsonObject()
                && !(value.isJsonPrimitive() && value.getAsJsonPrimitive().isString()))) throw invalid("text");
        return Nbt.fromJson(value);
    }

    private static Transform name(JsonObject fn) {
        if (fn.has("entity")) throw invalid("name entity context");
        String target = fn.has("target") ? CommandJson.id(string(fn, "target"), "name target")
                : "minecraft:custom_name";
        if (!"minecraft:custom_name".equals(target) && !"minecraft:item_name".equals(target)) {
            throw invalid("name target");
        }
        Nbt.Tag name = text(fn.get("name"));
        return (item, sender) -> item.components.put(target, name);
    }

    private static Transform lore(JsonObject fn) {
        if (fn.has("entity")) throw invalid("lore entity context");
        String mode = fn.has("mode") ? string(fn, "mode") : "replace_all";
        if (!Set.of("replace_all", "append", "prepend").contains(mode)) throw invalid("lore mode");
        List<Nbt.Tag> lines = new ArrayList<>();
        for (JsonElement value : array(fn, "lore")) lines.add(loreLine(text(value)));
        return (item, sender) -> {
            List<Nbt.Tag> output = new ArrayList<>();
            if ("prepend".equals(mode)) output.addAll(lines);
            if (!"replace_all".equals(mode) && item.components.get("minecraft:lore") instanceof Nbt.ListTag old) {
                for (Nbt.Tag line : old.values()) output.add(loreLine(line));
            }
            if (!"prepend".equals(mode)) output.addAll(lines);
            if (output.size() > 256) throw invalid("lore size");
            if (output.isEmpty()) item.components.entries().remove("minecraft:lore");
            else item.components.put("minecraft:lore", new Nbt.ListTag(Nbt.TAG_COMPOUND, output));
        };
    }

    private static Nbt.Tag loreLine(Nbt.Tag input) {
        return input instanceof Nbt.CompoundTag ? input : new Nbt.CompoundTag().put("", input);
    }
}
