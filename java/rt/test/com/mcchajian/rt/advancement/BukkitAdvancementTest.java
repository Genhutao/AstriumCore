package com.mcchajian.rt.advancement;

import io.papermc.paper.advancement.AdvancementDisplay;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TranslatableComponent;
import net.kyori.adventure.text.event.HoverEvent;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.advancement.Advancement;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;

public final class BukkitAdvancementTest {
    public static void main(String[] args) {
        // The catalog is available without constructing a service, world or player.
        Advancement recipe = get("recipes/decorations/crafting_table");
        Advancement recipeRoot = get("recipes/root");
        Advancement story = get("story/root");
        Advancement mine = get("story/mine_stone");
        var iterator = AdvancementService.advancementIterator();
        List<Advancement> listed = new ArrayList<>();
        listed.add(iterator.next());
        rejectsMutation(iterator::remove);
        iterator.forEachRemaining(listed::add);
        check(listed.equals(List.of(recipe, recipeRoot, mine, story)), "iterate canonical handles in key order");

        check(get("story/root") == story && story.key().equals(story.getKey()), "stable lookup and inherited Adventure key");
        check(AdvancementService.getAdvancement(new NamespacedKey("custom", "story/root")) == null, "require canonical namespace");
        expect(IllegalArgumentException.class, () -> AdvancementService.getAdvancement(null));
        check("minecraft:story/root".equals(AdvancementService.canonicalKey(story)), "canonical ID for runtime handle");
        Advancement foreign = (Advancement) Proxy.newProxyInstance(Advancement.class.getClassLoader(), new Class<?>[] {Advancement.class},
                (proxy, method, arguments) -> {
                    if (method.getName().equals("getKey")) {
                        return story.getKey();
                    }
                    throw new AssertionError("Unexpected foreign method call " + method);
                });
        check(AdvancementService.canonicalKey(foreign) == null && AdvancementService.canonicalKey(null) == null,
                "foreign handle cannot borrow an existing key");

        check(recipe.getParent() == recipeRoot && recipe.getRoot() == recipeRoot, "recipe parent and root");
        check(story.getRoot() == story && story.getParent() == null && mine.getRoot() == story && mine.getParent() == story, "story ancestry");
        check(List.copyOf(story.getChildren()).equals(List.of(mine)) && mine.getChildren().isEmpty(), "supported story children");
        check(List.copyOf(recipeRoot.getChildren()).equals(List.of(recipe)), "recipe children");
        rejectsMutation(() -> story.getChildren().clear());
        check(List.copyOf(recipe.getCriteria()).equals(List.of("has_the_recipe", "unlock_right_away")), "criterion names and source order");
        rejectsMutation(() -> recipe.getCriteria().clear());
        var groups = recipe.getRequirements().getRequirements();
        check(groups.size() == 1 && !groups.getFirst().isStrict() && groups.getFirst().getRequiredCriteria().equals(List.copyOf(recipe.getCriteria())),
                "recipe requirement represents both OR alternatives");
        rejectsMutation(groups::clear);
        rejectsMutation(() -> groups.getFirst().getRequiredCriteria().clear());
        var rootGroup = story.getRequirements().getRequirements().getFirst();
        check(rootGroup.isStrict() && rootGroup.getRequiredCriteria().equals(List.of("crafting_table")), "single criterion is a strict group");
        check(recipe.getDisplay() == null && recipeRoot.getDisplay() == null && recipe.displayName().equals(Component.text(recipe.getKey().asString())),
                "displayless definitions have literal namespaced names");

        var storyDisplay = story.getDisplay();
        check(storyDisplay.frame() == AdvancementDisplay.Frame.TASK && !storyDisplay.doesAnnounceToChat() && !storyDisplay.doesShowToast()
                && !storyDisplay.isHidden(), "story root frame and flags");
        check(storyDisplay.backgroundPath().equals(NamespacedKey.minecraft("gui/advancements/backgrounds/stone")), "root background");
        var title = Component.translatable("advancements.story.root.title");
        var description = Component.translatable("advancements.story.root.description");
        check(storyDisplay.title().equals(title) && storyDisplay.description().equals(description), "story translated display components");
        var name = (TranslatableComponent) story.displayName();
        var hover = HoverEvent.showText(title.color(NamedTextColor.GREEN).append(Component.newline()).append(description));
        check(name.key().equals("chat.square_brackets") && name.color().equals(NamedTextColor.GREEN)
                && name.arguments().size() == 1 && name.arguments().getFirst().value().equals(title.hoverEvent(hover))
                && name.equals(storyDisplay.displayName()), "vanilla decorated display name");
        var mutableIcon = storyDisplay.icon();
        check(mutableIcon.getType() == Material.GRASS_BLOCK && mutableIcon.getAmount() == 1, "story root icon");
        mutableIcon.setAmount(4);
        check(storyDisplay.icon().getAmount() == 1, "each icon is a defensive copy");
        var mineDisplay = mine.getDisplay();
        check(mineDisplay.icon().getType() == Material.WOODEN_PICKAXE && mineDisplay.backgroundPath() == null
                && mineDisplay.doesShowToast() && mineDisplay.doesAnnounceToChat() && !mineDisplay.isHidden(), "mine stone icon and vanilla display defaults");
        System.out.println("R7 BUKKIT ADVANCEMENT SELF-TEST OK (catalog identity, tree, requirements, display metadata)");
    }

    private static Advancement get(String key) {
        return AdvancementService.getAdvancement(NamespacedKey.minecraft(key));
    }

    private static void rejectsMutation(Runnable action) {
        expect(UnsupportedOperationException.class, action);
    }

    private static void expect(Class<? extends RuntimeException> type, Runnable action) {
        try {
            action.run();
        } catch (RuntimeException failure) {
            if (type.isInstance(failure)) {
                return;
            }
            throw failure;
        }
        throw new AssertionError("Expected " + type.getSimpleName());
    }

    private static void check(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
