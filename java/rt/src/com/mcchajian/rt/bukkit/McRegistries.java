package com.mcchajian.rt.bukkit;

import io.papermc.paper.registry.RegistryAccess;
import io.papermc.paper.registry.RegistryKey;
import java.util.NoSuchElementException;
import org.bukkit.Keyed;
import org.bukkit.Registry;

/** Both access paths return the static Registry instance, never a second copy. */
public enum McRegistries implements RegistryAccess {
    INSTANCE;

    private static final class Chickens {
        static final Registry<org.bukkit.entity.Chicken.Variant> VARIANTS =
                McRegistry.of(RegistryKey.CHICKEN_VARIANT, () -> new org.bukkit.entity.Chicken.Variant[]{
                        org.bukkit.entity.Chicken.Variant.COLD, org.bukkit.entity.Chicken.Variant.TEMPERATE,
                        org.bukkit.entity.Chicken.Variant.WARM});
    }

    @Override @SuppressWarnings("unchecked")
    public <T extends Keyed> Registry<T> getRegistry(Class<T> type) {
        if (type == null) throw new IllegalArgumentException("type cannot be null");
        if (type.equals(org.bukkit.Art.class)) return (Registry<T>) Registry.ART;
        if (type.equals(org.bukkit.GameRule.class)) return (Registry<T>) Registry.GAME_RULE;
        if (type.equals(org.bukkit.JukeboxSong.class)) return (Registry<T>) Registry.JUKEBOX_SONG;
        if (type.equals(org.bukkit.Fluid.class)) return (Registry<T>) Registry.FLUID;
        if (type.equals(org.bukkit.GameEvent.class)) return (Registry<T>) Registry.GAME_EVENT;
        if (type.equals(org.bukkit.loot.LootTables.class)) return (Registry<T>) Registry.LOOT_TABLES;
        if (type.equals(org.bukkit.Material.class)) return (Registry<T>) Registry.MATERIAL;
        if (type.equals(org.bukkit.Particle.class)) return (Registry<T>) Registry.PARTICLE_TYPE;
        if (type.equals(org.bukkit.entity.memory.MemoryKey.class)) return (Registry<T>) Registry.MEMORY_MODULE_TYPE;
        if (type.equals(org.bukkit.entity.Villager.Type.class)) return (Registry<T>) Registry.VILLAGER_TYPE;
        if (type.equals(org.bukkit.entity.Villager.Profession.class)) return (Registry<T>) Registry.VILLAGER_PROFESSION;
        if (type.equals(org.bukkit.Sound.class)) return (Registry<T>) Registry.SOUND_EVENT;
        if (type.equals(org.bukkit.Statistic.class)) return (Registry<T>) Registry.STATISTIC;
        if (type.equals(org.bukkit.attribute.Attribute.class)) return (Registry<T>) Registry.ATTRIBUTE;
        if (type.equals(org.bukkit.block.Biome.class)) return (Registry<T>) Registry.BIOME;
        if (type.equals(org.bukkit.generator.structure.Structure.class)) return (Registry<T>) Registry.STRUCTURE;
        if (type.equals(org.bukkit.generator.structure.StructureType.class)) return (Registry<T>) Registry.STRUCTURE_TYPE;
        if (type.equals(org.bukkit.block.banner.PatternType.class)) return (Registry<T>) Registry.BANNER_PATTERN;
        if (type.equals(org.bukkit.damage.DamageType.class)) return (Registry<T>) Registry.DAMAGE_TYPE;
        if (type.equals(org.bukkit.enchantments.Enchantment.class)) return (Registry<T>) Registry.ENCHANTMENT;
        if (type.equals(org.bukkit.entity.Chicken.Variant.class)) return (Registry<T>) Chickens.VARIANTS;
        if (type.equals(org.bukkit.entity.EntityType.class)) return (Registry<T>) Registry.ENTITY_TYPE;
        if (type.equals(org.bukkit.inventory.meta.trim.TrimMaterial.class)) return (Registry<T>) Registry.TRIM_MATERIAL;
        if (type.equals(org.bukkit.inventory.meta.trim.TrimPattern.class)) return (Registry<T>) Registry.TRIM_PATTERN;
        if (type.equals(org.bukkit.potion.PotionEffectType.class)) return (Registry<T>) Registry.MOB_EFFECT;
        if (type.equals(org.bukkit.potion.PotionType.class)) return (Registry<T>) Registry.POTION;
        return null;
    }

    @Override @SuppressWarnings("unchecked")
    public <T extends Keyed> Registry<T> getRegistry(RegistryKey<T> key) {
        if (key == null) throw new IllegalArgumentException("key cannot be null");
        if (key.equals(RegistryKey.CHICKEN_VARIANT)) return (Registry<T>) Chickens.VARIANTS;
        if (key.equals(RegistryKey.PAINTING_VARIANT)) return (Registry<T>) Registry.ART;
        if (key.equals(RegistryKey.FLUID)) return (Registry<T>) Registry.FLUID;
        if (key.equals(RegistryKey.GAME_EVENT)) return (Registry<T>) Registry.GAME_EVENT;
        if (key.equals(RegistryKey.GAME_RULE)) return (Registry<T>) Registry.GAME_RULE;
        if (key.equals(RegistryKey.JUKEBOX_SONG)) return (Registry<T>) Registry.JUKEBOX_SONG;
        if (key.equals(RegistryKey.PARTICLE_TYPE)) return (Registry<T>) Registry.PARTICLE_TYPE;
        if (key.equals(RegistryKey.MEMORY_MODULE_TYPE)) return (Registry<T>) Registry.MEMORY_MODULE_TYPE;
        if (key.equals(RegistryKey.VILLAGER_TYPE)) return (Registry<T>) Registry.VILLAGER_TYPE;
        if (key.equals(RegistryKey.VILLAGER_PROFESSION)) return (Registry<T>) Registry.VILLAGER_PROFESSION;
        if (key.equals(RegistryKey.SOUND_EVENT)) return (Registry<T>) Registry.SOUND_EVENT;
        if (key.equals(RegistryKey.ATTRIBUTE)) return (Registry<T>) Registry.ATTRIBUTE;
        if (key.equals(RegistryKey.BIOME)) return (Registry<T>) Registry.BIOME;
        if (key.equals(RegistryKey.STRUCTURE)) return (Registry<T>) Registry.STRUCTURE;
        if (key.equals(RegistryKey.STRUCTURE_TYPE)) return (Registry<T>) Registry.STRUCTURE_TYPE;
        if (key.equals(RegistryKey.BANNER_PATTERN)) return (Registry<T>) Registry.BANNER_PATTERN;
        if (key.equals(RegistryKey.DAMAGE_TYPE)) return (Registry<T>) Registry.DAMAGE_TYPE;
        if (key.equals(RegistryKey.ENCHANTMENT)) return (Registry<T>) Registry.ENCHANTMENT;
        if (key.equals(RegistryKey.ENTITY_TYPE)) return (Registry<T>) Registry.ENTITY_TYPE;
        if (key.equals(RegistryKey.TRIM_MATERIAL)) return (Registry<T>) Registry.TRIM_MATERIAL;
        if (key.equals(RegistryKey.TRIM_PATTERN)) return (Registry<T>) Registry.TRIM_PATTERN;
        if (key.equals(RegistryKey.MOB_EFFECT)) return (Registry<T>) Registry.MOB_EFFECT;
        if (key.equals(RegistryKey.POTION)) return (Registry<T>) Registry.POTION;
        throw new NoSuchElementException("Unsupported registry " + key.key());
    }
}
