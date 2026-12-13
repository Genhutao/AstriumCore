package com.mcchajian.rt.command.builtin;

import java.util.List;

import com.mcchajian.rt.player.PlayerRegistry;
import com.mcchajian.rt.player.PlayerRegistry.AdvancementDefinition;

/** Checks scope traversal against the shared catalog used by real progress mutations. */
public final class AdvancementScopeTest {
    private static final String CRAFTING_RECIPE = "minecraft:recipes/decorations/crafting_table";
    private static final String RECIPES = "minecraft:recipes/root";
    private static final String MINE = "minecraft:story/mine_stone";
    private static final String STORY = "minecraft:story/root";

    public static void main(String[] args) {
        var definitions = PlayerRegistry.advancementDefinitions();
        expect(definitions, "only", STORY, STORY);
        expect(definitions, "from", STORY, STORY, MINE);
        expect(definitions, "from", MINE, MINE);
        expect(definitions, "until", STORY, STORY);
        expect(definitions, "until", MINE, STORY, MINE);
        expect(definitions, "through", STORY, STORY, MINE);
        expect(definitions, "through", MINE, STORY, MINE);
        expect(definitions, "through", CRAFTING_RECIPE, RECIPES, CRAFTING_RECIPE);
        expect(definitions, "everything", null, CRAFTING_RECIPE, RECIPES, MINE, STORY);
        System.out.println("R7 ADVANCEMENT SCOPE TEST PASS (all scopes, both branches)");
    }

    private static void expect(List<AdvancementDefinition> definitions, String mode, String id, String... expected) {
        AdvancementDefinition chosen = id == null ? null : definitions.stream()
                .filter(definition -> definition.id().equals(id)).findFirst().orElseThrow();
        List<String> selected = AdvancementCommand.select(definitions, chosen, mode).stream()
                .map(AdvancementDefinition::id).toList();
        if (!selected.equals(List.of(expected))) {
            throw new AssertionError(mode + " " + id + " expected " + List.of(expected) + " but got " + selected);
        }
    }
}
