package com.mcchajian.rt.recipe;

import com.mcchajian.rt.NativeBridge;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.bukkit.Material;
import org.bukkit.inventory.FurnaceRecipe;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.Recipe;
import org.bukkit.inventory.RecipeChoice;

/** Per-registry snapshot for furnace_smelt. Never returns a borrowed recipe result. */
final class SmeltingIndex {
    private record Match(int order, RecipeChoice choice, ItemStack output) {}

    private final Map<Material, List<Match>> direct;
    private final List<Match> tags;
    // Only the three vanilla smelting tags normally need JNI. Resolve once per input type.
    private final Map<Material, List<Match>> resolved = new ConcurrentHashMap<>();

    SmeltingIndex(List<Recipe> recipes) {
        var map = new EnumMap<Material, List<Match>>(Material.class);
        var tagged = new ArrayList<Match>();
        for (int i = 0; i < recipes.size(); ++i) {
            if (!(recipes.get(i) instanceof FurnaceRecipe furnace)) continue;
            RecipeChoice choice = furnace.getInputChoice();
            Match match = new Match(i, choice, furnace.getResult().clone());
            if (choice instanceof RecipeChoice.TagChoice) {
                tagged.add(match);
                continue;
            }
            var materials = EnumSet.noneOf(Material.class);
            if (choice instanceof RecipeChoice.MaterialChoice plain) {
                materials.addAll(plain.getChoices());
            } else if (choice instanceof RecipeChoice.ExactChoice exact) {
                for (ItemStack stack : exact.getChoices()) materials.add(stack.getType());
            }
            for (Material material : materials) {
                map.computeIfAbsent(material, ignored -> new ArrayList<>()).add(match);
            }
        }
        map.replaceAll((material, matches) -> List.copyOf(matches));
        direct = Map.copyOf(map);
        tags = List.copyOf(tagged);
    }

    private List<Match> resolve(Material type) {
        var matches = new ArrayList<>(direct.getOrDefault(type, List.of()));
        String id = RecipeRegistry.itemIdOf(type);
        for (Match candidate : tags) {
            String tag = ((RecipeChoice.TagChoice) candidate.choice).getTag();
            if (tag.startsWith("#")) tag = tag.substring(1);
            if (tag.indexOf(':') < 0) tag = "minecraft:" + tag;
            try {
                if (NativeBridge.itemTagContains(id, tag) > 0) matches.add(candidate);
            } catch (LinkageError absent) {
                // Standalone Java fixtures have no native tag registry.
                break;
            }
        }
        matches.sort(Comparator.comparingInt(Match::order));
        return List.copyOf(matches);
    }

    ItemStack find(ItemStack input) {
        if (input == null || input.isEmpty() || input.isModItem()) return null;
        Material type = input.getType();
        List<Match> matches = tags.isEmpty() ? direct.getOrDefault(type, List.of())
                : resolved.computeIfAbsent(type, this::resolve);
        for (Match match : matches) {
            if (match.choice instanceof RecipeChoice.TagChoice || match.choice.test(input)) {
                return match.output.clone();
            }
        }
        return null;
    }
}
