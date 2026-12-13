package com.mcchajian.rt.advancement;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Predicate;

/** Mojang recipe and story advancement definitions supported by this runtime. */
final class AdvancementDefinitions {
    private final Map<String, Definition> definitions;
    private final Map<String, List<Definition>> children;
    private final List<Definition> roots;
    private final Map<String, List<CriterionTarget>> inventoryTargets;
    private final Map<String, Integer> displayColumns;

    private AdvancementDefinitions(Map<String, Definition> definitions) {
        this.definitions = Collections.unmodifiableMap(definitions);
        this.children = new LinkedHashMap<>();
        this.roots = new ArrayList<>();
        this.displayColumns = new LinkedHashMap<>();
        Map<String, List<CriterionTarget>> targets = new LinkedHashMap<>();
        for (Definition definition : all()) {
            verifyAncestry(definition);
            if (definition.parent() == null) {
                roots.add(definition);
            } else {
                children.computeIfAbsent(definition.parent(), ignored -> new ArrayList<>()).add(definition);
            }
            for (var entry : definition.criteria().entrySet()) {
                for (String item : entry.getValue().inventoryItems()) {
                    targets.computeIfAbsent(item, ignored -> new ArrayList<>())
                            .add(new CriterionTarget(definition, entry.getKey()));
                }
            }
        }
        children.replaceAll((parent, nodes) -> List.copyOf(nodes));
        targets.replaceAll((item, criteria) -> List.copyOf(criteria));
        this.inventoryTargets = Map.copyOf(targets);
        for (Definition root : roots) {
            if (root.display() != null) {
                positionDisplayBranch(root, 0);
            }
        }
    }

    // The supported visible tree is a single chain. Vanilla's tree layout places it on row zero.
    private void positionDisplayBranch(Definition node, int column) {
        displayColumns.put(node.id(), column);
        List<Definition> branches = children.getOrDefault(node.id(), List.of());
        if (branches.size() > 1 || branches.stream().anyMatch(child -> child.display() == null)) {
            throw new IllegalArgumentException("Unsupported display layout under " + node.id());
        }
        for (Definition child : branches) {
            positionDisplayBranch(child, column + 1);
        }
    }

    static AdvancementDefinitions load() throws IOException {
        Map<String, Definition> definitions = new TreeMap<>();
        Map<String, Set<String>> itemTags = new LinkedHashMap<>();
        for (var tag : VanillaAdvancementData.ITEM_TAG_JSON.entrySet()) {
            try {
                itemTags.put(tag.getKey(), parseItemTag(tag.getValue()));
            } catch (RuntimeException ex) {
                throw new IOException("Invalid Mojang item tag " + tag.getKey(), ex);
            }
        }
        for (Map.Entry<String, String> entry : VanillaAdvancementData.JSON.entrySet()) {
            try {
                definitions.put(entry.getKey(), parse(entry.getKey(), entry.getValue(), itemTags));
            } catch (RuntimeException ex) {
                throw new IOException("Invalid Mojang advancement definition " + entry.getKey(), ex);
            }
        }
        try {
            return new AdvancementDefinitions(definitions);
        } catch (IllegalArgumentException ex) {
            throw new IOException("Invalid Mojang advancement tree", ex);
        }
    }

    Definition get(String id) {
        return definitions.get(id);
    }

    Iterable<Definition> all() {
        return definitions.values();
    }

    List<Definition> children(String id) {
        return children.getOrDefault(id, List.of());
    }

    Set<String> trackedInventoryItems() {
        return inventoryTargets.keySet();
    }

    List<CriterionTarget> inventoryTargets(String itemId) {
        return itemId == null ? List.of() : inventoryTargets.getOrDefault(itemId, List.of());
    }

    int displayColumn(String id) {
        return displayColumns.get(id);
    }

    record CriterionTarget(Definition definition, String criterion) {}

    Set<String> visible(Predicate<Definition> completed) {
        Set<String> visible = new LinkedHashSet<>();
        for (Definition root : roots) {
            visit(root, completed, visible, 0);
        }
        return visible;
    }

    private boolean visit(Definition node, Predicate<Definition> completed, Set<String> visible, int ancestorDepth) {
        boolean done = completed.test(node);
        // A completed displayed node reveals two generations, stopping at hidden or displayless nodes.
        int depth = 0;
        if (node.display() != null) {
            if (done) {
                depth = 3;
            } else if (!node.display().hidden()) {
                depth = Math.max(0, ancestorDepth - 1);
            }
        }
        boolean completedInBranch = done;
        for (Definition child : children.getOrDefault(node.id(), List.of())) {
            completedInBranch |= visit(child, completed, visible, depth);
        }
        if (completedInBranch || depth > 0) {
            visible.add(node.id());
        }
        return completedInBranch;
    }

    private void verifyAncestry(Definition node) {
        Set<String> path = new LinkedHashSet<>();
        while (node != null) {
            if (!path.add(node.id())) {
                throw new IllegalArgumentException("Cycle through " + node.id());
            }
            if (node.parent() == null) {
                break;
            }
            Definition parent = definitions.get(node.parent());
            if (parent == null) {
                throw new IllegalArgumentException("Missing parent " + node.parent() + " for " + node.id());
            }
            node = parent;
        }
    }

    private static Set<String> parseItemTag(String json) {
        JsonObject tag = JsonParser.parseString(json).getAsJsonObject();
        if (!tag.keySet().equals(Set.of("values"))) {
            throw new IllegalArgumentException("Unsupported item tag fields");
        }
        Set<String> items = Set.copyOf(strings(tag.getAsJsonArray("values")));
        if (items.isEmpty() || items.stream().anyMatch(id -> id.startsWith("#"))) {
            throw new IllegalArgumentException("Expected a flat item tag");
        }
        return items;
    }

    private static Definition parse(String id, String json, Map<String, Set<String>> itemTags) {
        JsonObject source = JsonParser.parseString(json).getAsJsonObject();
        Display display = source.has("display") ? Display.parse(source.getAsJsonObject("display")) : null;
        String parent = source.has("parent") ? source.get("parent").getAsString() : null;
        boolean telemetry = source.has("sends_telemetry_event") && source.get("sends_telemetry_event").getAsBoolean();
        Map<String, Criterion> criteria = new LinkedHashMap<>();
        for (Map.Entry<String, JsonElement> entry : source.getAsJsonObject("criteria").entrySet()) {
            JsonObject criterion = entry.getValue().getAsJsonObject();
            criteria.put(entry.getKey(), Criterion.parse(criterion, itemTags));
        }

        List<List<String>> requirements = new ArrayList<>();
        if (source.has("requirements")) {
            for (JsonElement group : source.getAsJsonArray("requirements")) {
                requirements.add(strings(group.getAsJsonArray()));
            }
        } else {
            for (String name : criteria.keySet()) {
                requirements.add(List.of(name));
            }
        }
        Set<String> required = new LinkedHashSet<>();
        for (List<String> group : requirements) {
            if (group.isEmpty()) {
                throw new IllegalArgumentException("Empty requirements group");
            }
            required.addAll(group);
        }
        if (criteria.isEmpty() || !required.equals(criteria.keySet())) {
            throw new IllegalArgumentException("Criteria must match requirements");
        }

        List<String> recipeRewards = List.of();
        if (source.has("rewards")) {
            JsonObject rewards = source.getAsJsonObject("rewards");
            if (!rewards.keySet().equals(Set.of("recipes"))) {
                throw new IllegalArgumentException("R7 supports recipe rewards only");
            }
            recipeRewards = strings(rewards.getAsJsonArray("recipes"));
        }
        return new Definition(id, parent, display, Collections.unmodifiableMap(criteria), List.copyOf(requirements), telemetry, recipeRewards);
    }

    private static List<String> strings(JsonArray array) {
        List<String> strings = new ArrayList<>(array.size());
        for (JsonElement value : array) {
            strings.add(value.getAsString());
        }
        return List.copyOf(strings);
    }

    record Definition(String id, String parent, Display display, Map<String, Criterion> criteria,
                      List<List<String>> requirements, boolean telemetry, List<String> recipeRewards) {
        boolean isDone(Predicate<String> obtained) {
            for (List<String> group : requirements) {
                if (group.stream().noneMatch(obtained)) {
                    return false;
                }
            }
            return true;
        }
    }

    record Display(String titleKey, String descriptionKey, String iconKey, int iconId, int iconCount, int frame,
                   String background, boolean showToast, boolean announceChat, boolean hidden) {
        private static Display parse(JsonObject source) {
            JsonObject icon = source.getAsJsonObject("icon");
            if (!icon.keySet().equals(Set.of("id", "count"))) {
                throw new IllegalArgumentException("Unsupported advancement icon components");
            }
            String iconKey = icon.get("id").getAsString();
            Integer iconId = VanillaAdvancementData.DISPLAY_ITEM_IDS.get(iconKey);
            int iconCount = icon.get("count").getAsInt();
            if (iconId == null || iconCount < 1) {
                throw new IllegalArgumentException("Invalid advancement icon");
            }
            int frame = switch (source.has("frame") ? source.get("frame").getAsString() : "task") {
                case "task" -> 0;
                case "challenge" -> 1;
                case "goal" -> 2;
                default -> throw new IllegalArgumentException("Unsupported advancement frame");
            };
            String background = source.has("background") ? source.get("background").getAsString() : null;
            boolean showToast = !source.has("show_toast") || source.get("show_toast").getAsBoolean();
            boolean announceChat = !source.has("announce_to_chat") || source.get("announce_to_chat").getAsBoolean();
            boolean hidden = source.has("hidden") && source.get("hidden").getAsBoolean();
            return new Display(translationKey(source.getAsJsonObject("title")),
                    translationKey(source.getAsJsonObject("description")), iconKey, iconId, iconCount, frame,
                    background, showToast, announceChat, hidden);
        }

        private static String translationKey(JsonObject component) {
            if (!component.keySet().equals(Set.of("translate"))) {
                throw new IllegalArgumentException("Unsupported advancement text component");
            }
            return component.get("translate").getAsString();
        }
    }

    enum Trigger { TICK, RECIPE_UNLOCKED, INVENTORY_CHANGED, IMPOSSIBLE }

    record Criterion(Trigger trigger, String recipe, Set<String> inventoryItems) {
        private static Criterion parse(JsonObject source, Map<String, Set<String>> itemTags) {
            JsonObject conditions = source.getAsJsonObject("conditions");
            String trigger = source.get("trigger").getAsString();
            return switch (trigger) {
                case "minecraft:tick", "minecraft:impossible" -> {
                    if (conditions != null && !conditions.isEmpty()) {
                        throw new IllegalArgumentException("Unsupported conditions for " + trigger);
                    }
                    yield new Criterion(trigger.equals("minecraft:tick") ? Trigger.TICK : Trigger.IMPOSSIBLE, null, Set.of());
                }
                case "minecraft:recipe_unlocked" -> {
                    if (conditions == null || !conditions.keySet().equals(Set.of("recipe"))) {
                        throw new IllegalArgumentException("Unsupported conditions for " + trigger);
                    }
                    yield new Criterion(Trigger.RECIPE_UNLOCKED, conditions.get("recipe").getAsString(), Set.of());
                }
                case "minecraft:inventory_changed" -> new Criterion(Trigger.INVENTORY_CHANGED, null,
                        parseInventoryItems(conditions, itemTags));
                default -> throw new IllegalArgumentException("Unsupported advancement trigger " + trigger);
            };
        }

        private static Set<String> parseInventoryItems(JsonObject conditions, Map<String, Set<String>> itemTags) {
            if (conditions == null || !conditions.keySet().equals(Set.of("items"))) {
                throw new IllegalArgumentException("Unsupported inventory_changed conditions");
            }
            JsonArray predicates = conditions.getAsJsonArray("items");
            if (predicates.size() != 1) {
                throw new IllegalArgumentException("Expected a single changed-stack predicate");
            }
            JsonObject predicate = predicates.get(0).getAsJsonObject();
            if (!predicate.keySet().equals(Set.of("items"))) {
                throw new IllegalArgumentException("Unsupported changed-stack predicate");
            }
            String selector = predicate.get("items").getAsString();
            if (!selector.startsWith("#")) {
                return Set.of(selector);
            }
            Set<String> members = itemTags.get(selector.substring(1));
            if (members == null) {
                throw new IllegalArgumentException("Missing item tag " + selector);
            }
            return members;
        }
    }
}
