package com.mcchajian.rt.command.builtin;

import static com.mcchajian.rt.command.builtin.CommandPredicates.*;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.IntConsumer;
import java.util.function.Predicate;

import org.bukkit.entity.Player;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.mcchajian.rt.command.Snbt;
import com.mcchajian.rt.inventory.Nbt;

/** Read only the requested equipment, copying component data only after identity and count pass. */
final class PredicateEquipment {
    private PredicateEquipment() {}

    static Predicate<Player> compile(JsonElement source, IntConsumer charge, int depth) {
        JsonObject equipment = object(source, "equipment");
        fields(equipment, "mainhand", "offhand", "head", "chest", "legs", "feet");
        List<Slot> slots = new ArrayList<>(equipment.size());
        for (var entry : equipment.entrySet()) {
            charge.accept(depth);
            int slot = ItemCommand.parseSlot(entry.getKey());
            JsonObject item = object(entry.getValue(), "item predicate");
            fields(item, "items", "count", "components", "predicates");
            Set<String> names = new HashSet<>();
            List<Predicate<String>> tags = new ArrayList<>();
            if (item.has("items")) {
                for (String raw : choices(item.get("items"), "items")) {
                    charge.accept(depth + 1);
                    if (raw.startsWith("#")) {
                        tags.add(CommandItemPredicate.tagPredicate(CommandJson.id(raw.substring(1), "item tag")));
                    } else {
                        String id = CommandJson.id(raw, "item");
                        names.add(id.equals("minecraft:air") ? id : ItemArgument.id(ItemArgument.prototype(id)));
                    }
                }
            }
            Range count = item.has("count") ? range(item.get("count"), true) : null;
            if (count != null && (count.min() < 0 && Double.isFinite(count.min()) || count.max() < 0)) {
                throw invalid("negative item count");
            }
            var components = CommandItemPredicate.components(
                    tests(item, "components", charge, depth + 1), tests(item, "predicates", charge, depth + 1));
            slots.add(new Slot(slot, names, tags, count, components));
        }
        return player -> {
            for (Slot slot : slots) if (!slot.matches(player)) return false;
            return true;
        };
    }

    private static Map<String, Nbt.Tag> tests(JsonObject item, String field, IntConsumer charge, int depth) {
        if (!item.has(field)) return Map.of();
        JsonObject tests = object(item.get(field), field);
        Map<String, Nbt.Tag> result = new LinkedHashMap<>();
        for (var entry : tests.entrySet()) {
            String key = CommandJson.id(entry.getKey(), "component");
            JsonElement value = entry.getValue();
            validate(value, charge, depth);
            Nbt.Tag tag = key.equals("minecraft:custom_data") && value.isJsonPrimitive()
                    && value.getAsJsonPrimitive().isString() ? Snbt.parse(value.getAsString()) : Nbt.fromJson(value);
            if (result.put(key, tag) != null) throw invalid("duplicate component " + key);
        }
        return result;
    }

    // Gson's long conversion can truncate an oversized literal. Check every numeric leaf before NBT conversion.
    private static void validate(JsonElement value, IntConsumer charge, int depth) {
        charge.accept(depth);
        if (value.isJsonNull()) throw invalid("null component value");
        if (value.isJsonObject()) {
            for (var entry : value.getAsJsonObject().entrySet()) validate(entry.getValue(), charge, depth + 1);
        } else if (value.isJsonArray()) {
            for (var entry : value.getAsJsonArray()) validate(entry, charge, depth + 1);
        } else if (value.getAsJsonPrimitive().isNumber()) {
            number(value, "component");
            String raw = value.getAsString();
            if (raw.indexOf('.') < 0 && raw.indexOf('e') < 0 && raw.indexOf('E') < 0) {
                try {
                    Long.parseLong(raw);
                } catch (NumberFormatException overflow) {
                    throw invalid("component integer out of range");
                }
            }
        }
    }

    private record Slot(int index, Set<String> names, List<Predicate<String>> tags, Range count,
                        CommandItemPredicate components) {
        private boolean accepts(String id) {
            if (names.isEmpty() && tags.isEmpty() || names.contains(id)) return true;
            for (var tag : tags) if (tag.test(id)) return true;
            return false;
        }

        boolean matches(Player player) {
            var stack = ItemCommand.viewSlot(player, index);
            int amount = stack == null ? 0 : stack.count();
            if (count != null && !count.accepts(amount)) return false;
            if (!accepts(stack == null ? "minecraft:air" : stack.id())) return false;
            if (!components.needsComponents()) return true;
            return stack != null && components.test(amount, ItemCommand.copySlot(player, index));
        }
    }
}
