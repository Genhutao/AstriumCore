package org.bukkit.inventory;

import com.mcchajian.rt.recipe.KeyedRecipe;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;

public class CampfireRecipe extends CookingRecipe<CampfireRecipe> implements KeyedRecipe {
    public CampfireRecipe(NamespacedKey key, ItemStack result, Material source, float xp, int ticks) {
        super(key, result, source, xp, ticks);
    }

    public CampfireRecipe(NamespacedKey key, ItemStack result, RecipeChoice source, float xp, int ticks) {
        super(key, result, source, xp, ticks);
    }

    @Override public String getId() { return getKey().toString(); }
}
