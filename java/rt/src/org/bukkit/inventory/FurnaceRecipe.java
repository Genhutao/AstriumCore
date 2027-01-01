package org.bukkit.inventory;

import com.mcchajian.rt.recipe.KeyedRecipe;
import java.util.Objects;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.material.MaterialData;

/** Furnace recipes share CookingRecipe's defensive item and choice copies. */
@SuppressWarnings("deprecation")
public class FurnaceRecipe extends CookingRecipe<FurnaceRecipe> implements KeyedRecipe {
    public static final int DEFAULT_COOKING_TIME = 200;
    public static final float DEFAULT_EXPERIENCE = 0.0f;

    public FurnaceRecipe(NamespacedKey key, ItemStack result, RecipeChoice source, float xp, int ticks) {
        super(Objects.requireNonNull(key), result, source, xp, ticks);
    }

    public FurnaceRecipe(NamespacedKey key, ItemStack result, Material source, float xp, int ticks) {
        this(key, result, new RecipeChoice.MaterialChoice(source), xp, ticks);
    }

    public FurnaceRecipe(String id, ItemStack result, RecipeChoice source) {
        this(NamespacedKey.fromString(id), result, source, DEFAULT_EXPERIENCE, DEFAULT_COOKING_TIME);
    }

    public FurnaceRecipe(String id, ItemStack result, Material source) {
        this(id, result, new RecipeChoice.MaterialChoice(source));
    }

    public FurnaceRecipe(ItemStack result, Material source) {
        this(NamespacedKey.randomKey(), result, source, DEFAULT_EXPERIENCE, DEFAULT_COOKING_TIME);
    }

    public FurnaceRecipe(ItemStack result, MaterialData source) {
        this(result, source.getItemType());
    }

    public FurnaceRecipe(ItemStack result, MaterialData source, float xp) {
        this(NamespacedKey.randomKey(), result, source.getItemType(), xp, DEFAULT_COOKING_TIME);
    }

    public FurnaceRecipe(ItemStack result, Material source, int data) {
        this(result, source);
    }

    public FurnaceRecipe(NamespacedKey key, ItemStack result, Material source, int data, float xp, int ticks) {
        this(key, result, source, xp, ticks);
    }

    @Override public FurnaceRecipe setInput(Material source) { return setInputChoice(new RecipeChoice.MaterialChoice(source)); }
    public FurnaceRecipe setInput(MaterialData source) { return setInput(source.getItemType()); }
    public FurnaceRecipe setInput(Material source, int data) { return setInput(source); }
    @Override public FurnaceRecipe setInputChoice(RecipeChoice source) { return super.setInputChoice(source); }
    @Override public String getId() { return getKey().toString(); }
}
