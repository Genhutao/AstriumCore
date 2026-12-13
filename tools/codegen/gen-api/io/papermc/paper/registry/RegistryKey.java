package io.papermc.paper.registry;

public interface RegistryKey<T extends java.lang.Object> extends net.kyori.adventure.key.Keyed {
    io.papermc.paper.registry.RegistryKey<org.bukkit.GameEvent> GAME_EVENT = null;
    io.papermc.paper.registry.RegistryKey<org.bukkit.generator.structure.StructureType> STRUCTURE_TYPE = null;
    io.papermc.paper.registry.RegistryKey<org.bukkit.potion.PotionEffectType> MOB_EFFECT = null;
    io.papermc.paper.registry.RegistryKey<org.bukkit.block.BlockType> BLOCK = null;
    io.papermc.paper.registry.RegistryKey<org.bukkit.inventory.ItemType> ITEM = null;
    io.papermc.paper.registry.RegistryKey<org.bukkit.entity.Villager.Profession> VILLAGER_PROFESSION = null;
    io.papermc.paper.registry.RegistryKey<org.bukkit.entity.Villager.Type> VILLAGER_TYPE = null;
    io.papermc.paper.registry.RegistryKey<org.bukkit.map.MapCursor.Type> MAP_DECORATION_TYPE = null;
    io.papermc.paper.registry.RegistryKey<org.bukkit.inventory.MenuType> MENU = null;
    io.papermc.paper.registry.RegistryKey<org.bukkit.attribute.Attribute> ATTRIBUTE = null;
    io.papermc.paper.registry.RegistryKey<org.bukkit.Fluid> FLUID = null;
    io.papermc.paper.registry.RegistryKey<org.bukkit.Sound> SOUND_EVENT = null;
    io.papermc.paper.registry.RegistryKey<io.papermc.paper.datacomponent.DataComponentType> DATA_COMPONENT_TYPE = null;
    io.papermc.paper.registry.RegistryKey<org.bukkit.GameRule<?>> GAME_RULE = null;
    io.papermc.paper.registry.RegistryKey<org.bukkit.block.Biome> BIOME = null;
    io.papermc.paper.registry.RegistryKey<org.bukkit.generator.structure.Structure> STRUCTURE = null;
    io.papermc.paper.registry.RegistryKey<org.bukkit.inventory.meta.trim.TrimMaterial> TRIM_MATERIAL = null;
    io.papermc.paper.registry.RegistryKey<org.bukkit.inventory.meta.trim.TrimPattern> TRIM_PATTERN = null;
    io.papermc.paper.registry.RegistryKey<org.bukkit.damage.DamageType> DAMAGE_TYPE = null;
    io.papermc.paper.registry.RegistryKey<org.bukkit.entity.Wolf.Variant> WOLF_VARIANT = null;
    io.papermc.paper.registry.RegistryKey<org.bukkit.entity.Wolf.SoundVariant> WOLF_SOUND_VARIANT = null;
    io.papermc.paper.registry.RegistryKey<org.bukkit.enchantments.Enchantment> ENCHANTMENT = null;
    io.papermc.paper.registry.RegistryKey<org.bukkit.JukeboxSong> JUKEBOX_SONG = null;
    io.papermc.paper.registry.RegistryKey<org.bukkit.block.banner.PatternType> BANNER_PATTERN = null;
    io.papermc.paper.registry.RegistryKey<org.bukkit.Art> PAINTING_VARIANT = null;
    io.papermc.paper.registry.RegistryKey<org.bukkit.MusicInstrument> INSTRUMENT = null;
    io.papermc.paper.registry.RegistryKey<org.bukkit.entity.Cat.Type> CAT_VARIANT = null;
    io.papermc.paper.registry.RegistryKey<org.bukkit.entity.Frog.Variant> FROG_VARIANT = null;
    io.papermc.paper.registry.RegistryKey<org.bukkit.entity.Chicken.Variant> CHICKEN_VARIANT = null;
    io.papermc.paper.registry.RegistryKey<org.bukkit.entity.Cow.Variant> COW_VARIANT = null;
    io.papermc.paper.registry.RegistryKey<org.bukkit.entity.Pig.Variant> PIG_VARIANT = null;
    io.papermc.paper.registry.RegistryKey<org.bukkit.entity.ZombieNautilus.Variant> ZOMBIE_NAUTILUS_VARIANT = null;
    io.papermc.paper.registry.RegistryKey<io.papermc.paper.dialog.Dialog> DIALOG = null;
    io.papermc.paper.registry.RegistryKey<org.bukkit.entity.EntityType> ENTITY_TYPE = null;
    io.papermc.paper.registry.RegistryKey<org.bukkit.Particle> PARTICLE_TYPE = null;
    io.papermc.paper.registry.RegistryKey<org.bukkit.potion.PotionType> POTION = null;
    io.papermc.paper.registry.RegistryKey<org.bukkit.entity.memory.MemoryKey<?>> MEMORY_MODULE_TYPE = null;
    default io.papermc.paper.registry.TypedKey<T> typedKey(net.kyori.adventure.key.Key p0) { throw new UnsupportedOperationException("stub"); }
    default io.papermc.paper.registry.TypedKey<T> typedKey(java.lang.String p0) { throw new UnsupportedOperationException("stub"); }
    default io.papermc.paper.registry.tag.TagKey<T> tagKey(net.kyori.adventure.key.Key p0) { throw new UnsupportedOperationException("stub"); }
    default io.papermc.paper.registry.tag.TagKey<T> tagKey(java.lang.String p0) { throw new UnsupportedOperationException("stub"); }
}
