package com.mcchajian.rt.recipe;

import com.mcchajian.rt.NativeBridge;
import com.mcchajian.rt.command.RegistryTags;
import com.mcchajian.rt.inventory.ContainerStackCodec;
import com.mcchajian.rt.inventory.RecipeComponents;
import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Map;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.inventory.*;
import org.bukkit.inventory.recipe.CookingBookCategory;

/** Optional boot-time companion to the fixed-layout recipe table. */
record CookingDetails(int ticks, float xp, String group, String category, String[] choices, byte[] components) {
    static Map<String, CookingDetails> load() {
        byte[] bytes;
        try {
            bytes = NativeBridge.cookingRecipes();
        } catch (UnsatisfiedLinkError standalone) {
            return Map.of();
        }
        if (bytes == null) throw new IllegalStateException("Invalid cooking metadata");
        try (var in = new DataInputStream(new ByteArrayInputStream(bytes))) {
            var result = new HashMap<String, CookingDetails>();
            while (in.available() > 0) {
                String key = text(in);
                int ticks = in.readInt();
                float xp = in.readFloat();
                String group = text(in), category = text(in);
                var choices = new String[in.readUnsignedShort()];
                for (int i = 0; i < choices.length; ++i) choices[i] = text(in);
                int size = in.readInt();
                if (size < 0 || size > in.available()) throw new IOException("Invalid component data");
                var details = new CookingDetails(ticks, xp, group, category, choices, in.readNBytes(size));
                if (result.put(key, details) != null) throw new IOException("Duplicate cooking recipe " + key);
            }
            return result;
        } catch (IOException malformed) {
            throw new IllegalStateException("Malformed cooking metadata", malformed);
        }
    }

    private static String text(DataInputStream input) throws IOException {
        byte[] bytes = new byte[input.readUnsignedShort()];
        input.readFully(bytes);
        return new String(bytes, StandardCharsets.UTF_8);
    }

    private RecipeChoice input() {
        var materials = new LinkedHashSet<Material>();
        for (String item : choices) {
            if (item.startsWith("#")) {
                String key = item.substring(1);
                if (!key.contains(":")) key = "minecraft:" + key;
                var members = RegistryTags.current(org.bukkit.Tag.REGISTRY_ITEMS).members(key);
                if (members != null) for (String member : members) {
                    Material material = RecipeRegistry.materialOf(member);
                    if (material != null && material.isItem()) materials.add(material);
                }
            } else {
                Material material = RecipeRegistry.materialOf(item);
                if (material != null && material.isItem()) materials.add(material);
            }
        }
        if (!materials.isEmpty()) return new RecipeChoice.MaterialChoice(materials);
        return choices[0].startsWith("#") ? new RecipeChoice.TagChoice(choices[0])
                : new RecipeChoice.UnknownItemChoice(choices[0]);
    }

    CookingRecipe<?> build(String id, String type, String item, ItemStack result) {
        if (components.length > 0) {
            byte[] payload = RecipeComponents.apply(item, result.getAmount(), null, components);
            if (payload == null) return null;
            result = ContainerStackCodec.decodeDiskStack(item, result.getAmount(), payload);
            if (result == null || result.isEmpty()) return null;
        }
        NamespacedKey key = NamespacedKey.fromString(id);
        if (key == null) return null;
        CookingRecipe<?> recipe = switch (type) {
            case "smelting" -> new FurnaceRecipe(key, result, input(), xp, ticks);
            case "blasting" -> new BlastingRecipe(key, result, input(), xp, ticks);
            case "smoking" -> new SmokingRecipe(key, result, input(), xp, ticks);
            case "campfire_cooking" -> new CampfireRecipe(key, result, input(), xp, ticks);
            default -> throw new IllegalArgumentException("Unknown cooking type " + type);
        };
        recipe.setGroup(group);
        if (!category.isEmpty()) {
            try {
                recipe.setCategory(CookingBookCategory.valueOf(category.toUpperCase(Locale.ROOT)));
            } catch (IllegalArgumentException ignored) {
                // A custom book category has no Bukkit enum counterpart.
            }
        }
        return recipe;
    }
}
