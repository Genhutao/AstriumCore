package com.mcchajian.rt.command.builtin;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

import io.papermc.paper.datacomponent.DataComponentType;
import io.papermc.paper.datacomponent.DataComponentTypes;
import net.kyori.adventure.text.TranslatableComponent;
import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;

import com.mcchajian.rt.NativeBridge;
import com.mcchajian.rt.command.Snbt;
import com.mcchajian.rt.command.RegistryTags;
import com.mcchajian.rt.inventory.Nbt;

/** Shared /clear and /execute if items filter. Bare item, tag and count checks need no metadata. */
final class CommandItemPredicate {
    private static final Set<String> COMPONENTS = Set.of(
            "minecraft:custom_data", "minecraft:max_stack_size", "minecraft:damage", "minecraft:max_damage",
            "minecraft:unbreakable", "minecraft:custom_name", "minecraft:item_name", "minecraft:lore",
            "minecraft:enchantments", "minecraft:stored_enchantments", "minecraft:custom_model_data",
            "minecraft:repair_cost",
            "minecraft:potion_contents", "minecraft:trim", "minecraft:enchantment_glint_override");
    private static final int MAX_INPUT = 32768;
    private static final int MAX_TERMS = 64;

    record Argument(CommandItemPredicate filter, String text, int next) {}
    private record IntRange(int min, int max) {
        boolean accepts(int value) { return min <= value && value <= max; }
    }
    private static final class ComponentNames {
        private static final Map<String, DataComponentType> TYPES = new HashMap<>();
        static {
            for (int i = 0; i < DataComponentTypes.registrySize(); ++i) {
                DataComponentType type = DataComponentTypes.byId(i);
                TYPES.put(type.getKey().toString(), type);
            }
        }
    }

    /** Build the disk patch at most once per candidate, and only for value comparisons. */
    private static final class Input {
        final int count;
        private final ItemStack stack;
        private Nbt.CompoundTag patch;

        Input(int count, ItemStack stack) {
            this.count = count;
            this.stack = stack;
        }

        boolean has(DataComponentType type) {
            if (stack.isModItem()) return type == DataComponentTypes.MAX_STACK_SIZE;
            if (stack.hasData(type)) return true;
            // Old Astrium enchanted books carried their levels in the active component.
            return type == DataComponentTypes.STORED_ENCHANTMENTS
                    && stack.getType() == Material.ENCHANTED_BOOK && !stack.getEnchantments().isEmpty();
        }

        Nbt.Tag component(String key) {
            if (patch == null) {
                patch = stack.hasItemMeta() ? ItemArgument.copy(stack).components : new Nbt.CompoundTag();
            }
            Nbt.Tag encoded = patch.get(key);
            if (encoded == null && "minecraft:stored_enchantments".equals(key)
                    && stack.getType() == Material.ENCHANTED_BOOK) {
                encoded = patch.get("minecraft:enchantments");
            }
            if (encoded != null) return encoded;
            if ("minecraft:max_stack_size".equals(key)) return new Nbt.IntTag(stack.getMaxStackSize());
            if (stack.isModItem() || !stack.hasData(ComponentNames.TYPES.get(key))) return null;
            return switch (key) {
                case "minecraft:max_damage" -> new Nbt.IntTag(stack.getType().getMaxDurability());
                case "minecraft:damage", "minecraft:repair_cost" -> new Nbt.IntTag(0);
                case "minecraft:item_name" ->
                        stack.getData(DataComponentTypes.ITEM_NAME) instanceof TranslatableComponent label
                                ? new Nbt.CompoundTag().putString("translate", label.key()) : null;
                case "minecraft:lore" -> new Nbt.ListTag(Nbt.TAG_COMPOUND, List.of());
                case "minecraft:enchantments", "minecraft:stored_enchantments",
                        "minecraft:potion_contents" -> new Nbt.CompoundTag();
                default -> null;
            };
        }
    }

    private final String id;
    private final Predicate<String> tag;
    private final List<List<Predicate<Input>>> clauses = new ArrayList<>();
    private boolean needsComponents;

    static Argument parse(String[] args, int index) {
        String first = args[index];
        int open = first.indexOf('[');
        if (open < 0) return new Argument(new CommandItemPredicate(first), first, index + 1);

        // Recombine an inline quoted value split by Bukkit, stopping before the next subcommand.
        StringBuilder token = new StringBuilder();
        int depth = 0;
        char quote = 0;
        boolean escape = false;
        for (int i = index; i < args.length; ++i) {
            if (i > index) token.append(' ');
            String word = args[i];
            if (word.length() > MAX_INPUT - token.length()) throw invalid("too long");
            token.append(word);
            for (int j = i == index ? open : 0; j < word.length(); ++j) {
                char c = word.charAt(j);
                if (escape) escape = false;
                else if (quote != 0) {
                    if (c == '\\') escape = true;
                    else if (c == quote) quote = 0;
                } else if (c == '"' || c == '\'') quote = c;
                else if (c == '[') depth++;
                else if (c == ']' && --depth == 0) {
                    if (j + 1 != word.length()) throw invalid("trailing text");
                    String text = token.toString();
                    return new Argument(new CommandItemPredicate(text), text, i + 1);
                }
            }
        }
        throw invalid("missing closing bracket");
    }

    private CommandItemPredicate(String token) {
        if (token.length() > MAX_INPUT) throw invalid("too long");
        int open = token.indexOf('[');
        String base = open < 0 ? token : token.substring(0, open);
        boolean byTag = base.startsWith("#");
        tag = byTag ? tagPredicate(CommandJson.id(base.substring(1), "item tag")) : null;
        id = byTag || "*".equals(base) ? null : ItemArgument.id(ItemArgument.prototype(base));
        if (open >= 0) readTerms(token.substring(open + 1, token.length() - 1));
    }

    private static IllegalArgumentException invalid(String reason) {
        return new IllegalArgumentException("Invalid item predicate: " + reason);
    }

    private void readTerms(String raw) {
        if (raw.isBlank()) return;
        int start = 0, terms = 0, depth = 0;
        char quote = 0;
        List<Predicate<Input>> alternatives = new ArrayList<>();
        for (int i = 0; i <= raw.length(); i++) {
            char c = i == raw.length() ? ',' : raw.charAt(i);
            if (quote != 0) {
                if (c == '\\') ++i;
                else if (c == quote) quote = 0;
            } else if (c == '"' || c == '\'') quote = c;
            else if (c == '[' || c == '{') {
                if (++depth > 64) throw invalid("too many nested values");
            } else if (c == ']' || c == '}') {
                if (--depth < 0) throw invalid("unexpected closing bracket");
            } else if (depth == 0 && (c == ',' || c == '|')) {
                if (++terms > MAX_TERMS) throw invalid("too many tests");
                String term = raw.substring(start, i).trim();
                boolean invert = term.startsWith("!");
                Predicate<Input> predicate = rule(invert ? term.substring(1).trim() : term);
                alternatives.add(invert ? predicate.negate() : predicate);
                if (c == ',') {
                    clauses.add(alternatives);
                    alternatives = new ArrayList<>();
                }
                start = i + 1;
            }
        }
        if (depth != 0 || quote != 0 || start != raw.length() + 1) throw invalid("unterminated test");
    }

    private Predicate<Input> rule(String term) {
        if (term.isEmpty()) throw invalid("missing test");
        int op = 0;
        while (op < term.length() && term.charAt(op) != '=' && term.charAt(op) != '~') ++op;
        String name = CommandJson.id(term.substring(0, op).trim(), "component");
        boolean exists = op == term.length();
        boolean partial = !exists && term.charAt(op) == '~';
        Nbt.Tag value = exists ? null : Snbt.parse(term.substring(op + 1).trim());
        if ("minecraft:count".equals(name)) {
            if (exists) return input -> input.count > 0;
            if (!partial && !(value instanceof Nbt.IntTag)) throw invalid("count requires an integer");
            IntRange range = range(value);
            return input -> range.accepts(input.count);
        }
        return componentRule(name, exists, partial, value);
    }

    /** JSON equipment predicates use the same value and subset semantics as inline item filters. */
    static CommandItemPredicate components(Map<String, Nbt.Tag> exact, Map<String, Nbt.Tag> partial) {
        if (exact.size() + partial.size() > MAX_TERMS) throw invalid("too many component tests");
        CommandItemPredicate filter = new CommandItemPredicate("*");
        exact.forEach((key, value) -> filter.clauses.add(List.of(filter.componentRule(key, false, false, value))));
        partial.forEach((key, value) -> filter.clauses.add(List.of(filter.componentRule(key, false, true, value))));
        return filter;
    }

    private Predicate<Input> componentRule(String name, boolean exists, boolean partial, Nbt.Tag value) {
        DataComponentType type = ComponentNames.TYPES.get(name);
        if (type == null) throw invalid("unsupported component " + name);
        needsComponents = true;
        if (exists) return input -> input.has(type);
        if (!COMPONENTS.contains(name)) throw invalid("unsupported component value " + name);
        if (!partial) {
            Nbt.Tag expected = canonical(name, value);
            return input -> Snbt.equal(expected, input.component(name));
        }
        return switch (name) {
            case "minecraft:custom_data" -> {
                if (!(value instanceof Nbt.CompoundTag)) throw invalid("custom_data requires a compound");
                yield input -> Snbt.matches(value, input.component(name));
            }
            case "minecraft:damage" -> damage(value);
            case "minecraft:enchantments", "minecraft:stored_enchantments" -> enchantments(name, value);
            default -> throw invalid("unsupported component predicate " + name);
        };
    }

    private static Nbt.Tag text(Nbt.Tag value) {
        if (value instanceof Nbt.StringTag) return new Nbt.CompoundTag().put("text", value);
        if (value instanceof Nbt.CompoundTag text) {
            if (text.entries().size() == 1 && text.get("") instanceof Nbt.StringTag str) {
                return new Nbt.CompoundTag().put("text", str);
            }
            return text;
        }
        throw invalid("expected text component");
    }

    private static Nbt.Tag canonical(String name, Nbt.Tag value) {
        if ("minecraft:custom_name".equals(name) || "minecraft:item_name".equals(name)) return text(value);
        if ("minecraft:enchantments".equals(name) || "minecraft:stored_enchantments".equals(name)) {
            if (!(value instanceof Nbt.CompoundTag requested)) throw invalid("enchantments require a compound");
            Nbt.CompoundTag levels = new Nbt.CompoundTag();
            for (var entry : requested.entries().entrySet()) {
                String key = enchantment(entry.getKey());
                if (levels.get(key) != null || !(entry.getValue() instanceof Nbt.IntTag level)
                        || level.value() < 1 || level.value() > 255) throw invalid("invalid enchantment level");
                levels.put(key, entry.getValue());
            }
            return levels;
        }
        if ("minecraft:lore".equals(name)) {
            if (!(value instanceof Nbt.ListTag list)) throw invalid("lore requires a list");
            List<Nbt.Tag> lines = new ArrayList<>();
            for (Nbt.Tag line : list.values()) {
                lines.add(text(line));
            }
            return new Nbt.ListTag(Nbt.TAG_COMPOUND, lines);
        }
        boolean valid = switch (name) {
            case "minecraft:max_stack_size", "minecraft:max_damage", "minecraft:damage", "minecraft:repair_cost" ->
                    value instanceof Nbt.IntTag n && n.value() >= 0;
            case "minecraft:enchantment_glint_override" ->
                    value instanceof Nbt.ByteTag n && (n.value() == 0 || n.value() == 1);
            default -> value instanceof Nbt.CompoundTag;
        };
        if (!valid) throw invalid("invalid value for " + name);
        return value;
    }

    private static IntRange range(Nbt.Tag value) {
        if (value instanceof Nbt.IntTag n && n.value() >= 0) return new IntRange(n.value(), n.value());
        if (value instanceof Nbt.CompoundTag range && Set.of("min", "max").containsAll(range.entries().keySet())) {
            int min = bound(range.get("min"), 0), max = bound(range.get("max"), Integer.MAX_VALUE);
            if (min <= max) return new IntRange(min, max);
        }
        throw invalid("expected a nonnegative integer or min/max range");
    }

    private static int bound(Nbt.Tag value, int fallback) {
        if (value == null) return fallback;
        if (value instanceof Nbt.IntTag n && n.value() >= 0) return n.value();
        throw invalid("invalid range bound");
    }

    private static Predicate<Input> damage(Nbt.Tag value) {
        if (!(value instanceof Nbt.CompoundTag test)
                || !Set.of("damage", "durability").containsAll(test.entries().keySet())) {
            throw invalid("damage requires damage or durability ranges");
        }
        IntRange damage = test.get("damage") == null ? null : range(test.get("damage"));
        IntRange left = test.get("durability") == null ? null : range(test.get("durability"));
        return input -> input.component("minecraft:max_damage") instanceof Nbt.IntTag max
                && input.component("minecraft:damage") instanceof Nbt.IntTag used
                && (damage == null || damage.accepts(used.value()))
                && (left == null || left.accepts(max.value() - used.value()));
    }

    private static String enchantment(String raw) {
        String id = CommandJson.id(raw, "enchantment");
        if (!id.startsWith("minecraft:") || EnchantCommand.resolveEnchantment(id) == null) {
            throw invalid("unknown enchantment " + id);
        }
        return id;
    }

    private static Predicate<Input> enchantments(String component, Nbt.Tag value) {
        if (!(value instanceof Nbt.ListTag list) || list.values().size() > MAX_TERMS) {
            throw invalid("expected a list of enchantment tests");
        }
        List<Predicate<Nbt.CompoundTag>> tests = new ArrayList<>();
        for (Nbt.Tag raw : list.values()) {
            if (!(raw instanceof Nbt.CompoundTag test)
                    || !Set.of("enchantments", "levels").containsAll(test.entries().keySet())) {
                throw invalid("invalid enchantment test");
            }
            Set<String> names = new java.util.HashSet<>();
            Nbt.Tag ids = test.get("enchantments");
            if (ids instanceof Nbt.StringTag name) names.add(enchantment(name.value()));
            else if (ids instanceof Nbt.ListTag options && !options.values().isEmpty()) {
                for (Nbt.Tag option : options.values()) {
                    if (!(option instanceof Nbt.StringTag name)) throw invalid("invalid enchantment name");
                    names.add(enchantment(name.value()));
                }
            } else if (ids != null) throw invalid("expected enchantment name or nonempty list");
            IntRange levels = test.get("levels") == null ? new IntRange(1, 255) : range(test.get("levels"));
            tests.add(actual -> {
                for (var entry : actual.entries().entrySet()) {
                    if ((names.isEmpty() || names.contains(entry.getKey()))
                            && entry.getValue() instanceof Nbt.IntTag n && levels.accepts(n.value())) return true;
                }
                return false;
            });
        }
        return input -> {
            if (!(input.component(component) instanceof Nbt.CompoundTag actual)) return false;
            for (var test : tests) if (!test.test(actual)) return false;
            return true;
        };
    }

    boolean accepts(String item) {
        if (id != null) return id.equals(item);
        return tag == null || tag.test(item);
    }

    static Predicate<String> tagPredicate(String tag) {
        Set<String> members = RegistryTags.current("items").members(tag);
        // Preserve the legacy native aliases when a modern ID is not present.
        return members != null ? members::contains : item -> nativeTag(item, tag);
    }

    private static boolean nativeTag(String item, String tag) {
        try {
            int result = NativeBridge.itemTagContains(item, tag);
            if (result < 0) throw new IllegalStateException("tag lookup failed");
            return result > 0;
        } catch (LinkageError | RuntimeException unavailable) {
            throw new IllegalArgumentException("Item tag lookup unavailable: " + tag, unavailable);
        }
    }

    boolean needsComponents() { return needsComponents; }

    boolean test(int count, ItemStack stack) {
        if (clauses.isEmpty()) return true;
        if (needsComponents && stack == null) throw invalid("component data unavailable");
        Input input = new Input(count, stack);
        for (List<Predicate<Input>> clause : clauses) {
            boolean accepted = false;
            for (Predicate<Input> rule : clause) {
                if (rule.test(input)) { accepted = true; break; }
            }
            if (!accepted) return false;
        }
        return true;
    }
}
