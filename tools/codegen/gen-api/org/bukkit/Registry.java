package org.bukkit;

public interface Registry<T extends org.bukkit.Keyed> extends java.lang.Iterable<T> {
    org.bukkit.Registry<org.bukkit.advancement.Advancement> ADVANCEMENT = null;
    org.bukkit.Registry<org.bukkit.Art> ART = null;
    org.bukkit.Registry<org.bukkit.attribute.Attribute> ATTRIBUTE = null;
    org.bukkit.Registry<org.bukkit.block.banner.PatternType> BANNER_PATTERN = null;
    org.bukkit.Registry<org.bukkit.block.Biome> BIOME = null;
    org.bukkit.Registry<org.bukkit.block.BlockType> BLOCK = null;
    org.bukkit.Registry<org.bukkit.boss.KeyedBossBar> BOSS_BARS = null;
    org.bukkit.Registry<org.bukkit.entity.Cat.Type> CAT_VARIANT = null;
    org.bukkit.Registry<org.bukkit.enchantments.Enchantment> ENCHANTMENT = null;
    org.bukkit.Registry<org.bukkit.entity.EntityType> ENTITY_TYPE = null;
    org.bukkit.Registry<org.bukkit.MusicInstrument> INSTRUMENT = null;
    org.bukkit.Registry<org.bukkit.inventory.ItemType> ITEM = null;
    org.bukkit.Registry<org.bukkit.loot.LootTables> LOOT_TABLES = null;
    org.bukkit.Registry<org.bukkit.Material> MATERIAL = null;
    org.bukkit.Registry<org.bukkit.inventory.MenuType> MENU = null;
    org.bukkit.Registry<org.bukkit.potion.PotionEffectType> MOB_EFFECT = null;
    org.bukkit.Registry<org.bukkit.Particle> PARTICLE_TYPE = null;
    org.bukkit.Registry<org.bukkit.potion.PotionType> POTION = null;
    org.bukkit.Registry<org.bukkit.Statistic> STATISTIC = null;
    org.bukkit.Registry<org.bukkit.generator.structure.Structure> STRUCTURE = null;
    org.bukkit.Registry<org.bukkit.generator.structure.StructureType> STRUCTURE_TYPE = null;
    org.bukkit.Registry<org.bukkit.Sound> SOUND_EVENT = null;
    org.bukkit.Registry<org.bukkit.inventory.meta.trim.TrimMaterial> TRIM_MATERIAL = null;
    org.bukkit.Registry<org.bukkit.inventory.meta.trim.TrimPattern> TRIM_PATTERN = null;
    org.bukkit.Registry<org.bukkit.damage.DamageType> DAMAGE_TYPE = null;
    org.bukkit.Registry<org.bukkit.JukeboxSong> JUKEBOX_SONG = null;
    org.bukkit.Registry<org.bukkit.entity.Villager.Profession> VILLAGER_PROFESSION = null;
    org.bukkit.Registry<org.bukkit.entity.Villager.Type> VILLAGER_TYPE = null;
    org.bukkit.Registry<org.bukkit.entity.memory.MemoryKey<?>> MEMORY_MODULE_TYPE = null;
    org.bukkit.Registry<org.bukkit.Fluid> FLUID = null;
    org.bukkit.Registry<org.bukkit.entity.Frog.Variant> FROG_VARIANT = null;
    org.bukkit.Registry<org.bukkit.entity.Wolf.Variant> WOLF_VARIANT = null;
    org.bukkit.Registry<org.bukkit.map.MapCursor.Type> MAP_DECORATION_TYPE = null;
    org.bukkit.Registry<org.bukkit.GameEvent> GAME_EVENT = null;
    org.bukkit.Registry<io.papermc.paper.datacomponent.DataComponentType> DATA_COMPONENT_TYPE = null;
    org.bukkit.Registry<org.bukkit.GameRule<?>> GAME_RULE = null;
    org.bukkit.Registry<org.bukkit.potion.PotionEffectType> EFFECT = null;
    org.bukkit.Registry<org.bukkit.potion.PotionEffectType> POTION_EFFECT_TYPE = null;
    org.bukkit.Registry<org.bukkit.Sound> SOUNDS = null;
    static <A extends org.bukkit.Keyed> org.bukkit.Registry<A> registryFor(io.papermc.paper.registry.RegistryKey<A> p0) { throw new UnsupportedOperationException("stub"); }
    static <A extends org.bukkit.Keyed> org.bukkit.Registry<A> legacyRegistryFor(java.lang.Class<A> p0) { throw new UnsupportedOperationException("stub"); }
    T get(org.bukkit.NamespacedKey p0);
    default T get(net.kyori.adventure.key.Key p0) { throw new UnsupportedOperationException("stub"); }
    default T get(io.papermc.paper.registry.TypedKey<T> p0) { throw new UnsupportedOperationException("stub"); }
    default T getOrThrow(net.kyori.adventure.key.Key p0) { throw new UnsupportedOperationException("stub"); }
    default T getOrThrow(io.papermc.paper.registry.TypedKey<T> p0) { throw new UnsupportedOperationException("stub"); }
    default org.bukkit.NamespacedKey getKeyOrThrow(T p0) { throw new UnsupportedOperationException("stub"); }
    org.bukkit.NamespacedKey getKey(T p0);
    boolean hasTag(io.papermc.paper.registry.tag.TagKey<T> p0);
    io.papermc.paper.registry.tag.Tag<T> getTag(io.papermc.paper.registry.tag.TagKey<T> p0);
    default java.util.Collection<T> getTagValues(io.papermc.paper.registry.tag.TagKey<T> p0) { throw new UnsupportedOperationException("stub"); }
    java.util.Collection<io.papermc.paper.registry.tag.Tag<T>> getTags();
    default T getOrThrow(org.bukkit.NamespacedKey p0) { throw new UnsupportedOperationException("stub"); }
    java.util.stream.Stream<T> stream();
    java.util.stream.Stream<org.bukkit.NamespacedKey> keyStream();
    default T match(java.lang.String p0) { throw new UnsupportedOperationException("stub"); }
    int size();
    public class SimpleRegistry extends org.bukkit.Registry.NotARegistry { }
    public class NotARegistry { }
}
