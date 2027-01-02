package org.bukkit;

import com.mcchajian.rt.bukkit.McRegistry;
import io.papermc.paper.registry.RegistryKey;
import io.papermc.paper.registry.TypedKey;
import io.papermc.paper.registry.tag.Tag;
import io.papermc.paper.registry.tag.TagKey;
import java.util.Collection;
import java.util.Locale;
import java.util.NoSuchElementException;
import java.util.stream.Stream;
import net.kyori.adventure.key.Key;

/** Lazy registry views backed by the runtime's actual API objects. */
public interface Registry<T extends Keyed> extends Iterable<T> {
    Registry<org.bukkit.advancement.Advancement> ADVANCEMENT = null;
    Registry<org.bukkit.Art> ART = McRegistry.of(RegistryKey.PAINTING_VARIANT, Art::values);
    Registry<org.bukkit.attribute.Attribute> ATTRIBUTE = McRegistry.of(RegistryKey.ATTRIBUTE, org.bukkit.attribute.Attribute::values);
    Registry<org.bukkit.block.banner.PatternType> BANNER_PATTERN = McRegistry.of(RegistryKey.BANNER_PATTERN, org.bukkit.block.banner.PatternType::values);
    Registry<org.bukkit.block.Biome> BIOME = McRegistry.of(RegistryKey.BIOME, org.bukkit.block.Biome::values);
    Registry<org.bukkit.block.BlockType> BLOCK = null;
    Registry<org.bukkit.boss.KeyedBossBar> BOSS_BARS = null;
    Registry<org.bukkit.entity.Cat.Type> CAT_VARIANT = null;
    Registry<org.bukkit.enchantments.Enchantment> ENCHANTMENT = McRegistry.of(RegistryKey.ENCHANTMENT, org.bukkit.enchantments.Enchantment::values);
    Registry<org.bukkit.entity.EntityType> ENTITY_TYPE = McRegistry.of(RegistryKey.ENTITY_TYPE, () -> java.util.Arrays.stream(org.bukkit.entity.EntityType.values())
            .filter(type -> type != org.bukkit.entity.EntityType.UNKNOWN).toArray(org.bukkit.entity.EntityType[]::new));
    Registry<org.bukkit.MusicInstrument> INSTRUMENT = null;
    Registry<org.bukkit.inventory.ItemType> ITEM = null;
    Registry<org.bukkit.loot.LootTables> LOOT_TABLES = McRegistry.of(null, org.bukkit.loot.LootTables::values);
    Registry<org.bukkit.Material> MATERIAL = McRegistry.of(null, () -> java.util.Arrays.stream(Material.values())
            .filter(material -> !material.isLegacy()).toArray(Material[]::new));
    Registry<org.bukkit.inventory.MenuType> MENU = null;
    Registry<org.bukkit.potion.PotionEffectType> MOB_EFFECT = McRegistry.of(RegistryKey.MOB_EFFECT, org.bukkit.potion.PotionEffectType::values);
    Registry<org.bukkit.Particle> PARTICLE_TYPE = McRegistry.of(RegistryKey.PARTICLE_TYPE, Particle::values);
    Registry<org.bukkit.potion.PotionType> POTION = McRegistry.of(RegistryKey.POTION, org.bukkit.potion.PotionType::values);
    Registry<org.bukkit.Statistic> STATISTIC = McRegistry.of(null, Statistic::values);
    Registry<org.bukkit.generator.structure.Structure> STRUCTURE = McRegistry.constants(
            RegistryKey.STRUCTURE, org.bukkit.generator.structure.Structure.class);
    Registry<org.bukkit.generator.structure.StructureType> STRUCTURE_TYPE = McRegistry.constants(
            RegistryKey.STRUCTURE_TYPE, org.bukkit.generator.structure.StructureType.class);
    Registry<org.bukkit.Sound> SOUND_EVENT = McRegistry.of(RegistryKey.SOUND_EVENT, Sound::values);
    Registry<org.bukkit.inventory.meta.trim.TrimMaterial> TRIM_MATERIAL = McRegistry.constants(RegistryKey.TRIM_MATERIAL, org.bukkit.inventory.meta.trim.TrimMaterial.class);
    Registry<org.bukkit.inventory.meta.trim.TrimPattern> TRIM_PATTERN = McRegistry.constants(RegistryKey.TRIM_PATTERN, org.bukkit.inventory.meta.trim.TrimPattern.class);
    Registry<org.bukkit.damage.DamageType> DAMAGE_TYPE = McRegistry.constants(RegistryKey.DAMAGE_TYPE, org.bukkit.damage.DamageType.class);
    Registry<org.bukkit.JukeboxSong> JUKEBOX_SONG = McRegistry.constants(RegistryKey.JUKEBOX_SONG, org.bukkit.JukeboxSong.class);
    Registry<org.bukkit.entity.Villager.Profession> VILLAGER_PROFESSION =
            McRegistry.of(RegistryKey.VILLAGER_PROFESSION, org.bukkit.entity.Villager.Profession::values);
    Registry<org.bukkit.entity.Villager.Type> VILLAGER_TYPE =
            McRegistry.of(RegistryKey.VILLAGER_TYPE, org.bukkit.entity.Villager.Type::values);
    Registry<org.bukkit.entity.memory.MemoryKey<?>> MEMORY_MODULE_TYPE =
            McRegistry.of(RegistryKey.MEMORY_MODULE_TYPE, () -> org.bukkit.entity.memory.MemoryKey.values()
                    .toArray(org.bukkit.entity.memory.MemoryKey<?>[]::new));
    Registry<org.bukkit.Fluid> FLUID = McRegistry.of(RegistryKey.FLUID, Fluid::values);
    Registry<org.bukkit.entity.Frog.Variant> FROG_VARIANT = null;
    Registry<org.bukkit.entity.Wolf.Variant> WOLF_VARIANT = null;
    Registry<org.bukkit.map.MapCursor.Type> MAP_DECORATION_TYPE = null;
    Registry<org.bukkit.GameEvent> GAME_EVENT = McRegistry.of(RegistryKey.GAME_EVENT,
            () -> GameEvent.values().toArray(GameEvent[]::new));
    Registry<io.papermc.paper.datacomponent.DataComponentType> DATA_COMPONENT_TYPE = null;
    Registry<org.bukkit.GameRule<?>> GAME_RULE = McRegistry.of(RegistryKey.GAME_RULE, GameRule::values);
    Registry<org.bukkit.potion.PotionEffectType> EFFECT = MOB_EFFECT;
    Registry<org.bukkit.potion.PotionEffectType> POTION_EFFECT_TYPE = MOB_EFFECT;
    Registry<org.bukkit.Sound> SOUNDS = SOUND_EVENT;

    T get(NamespacedKey key);
    NamespacedKey getKey(T value);
    Stream<T> stream();
    Stream<NamespacedKey> keyStream();
    int size();

    default T get(Key key) {
        if (key == null) throw new IllegalArgumentException("key cannot be null");
        return get(key instanceof NamespacedKey k ? k : new NamespacedKey(key.namespace(), key.value()));
    }

    default T get(TypedKey<T> key) {
        if (key == null) throw new IllegalArgumentException("typedKey cannot be null");
        return get(key.key());
    }

    default T getOrThrow(Key key) {
        T value = get(key);
        if (value == null) throw new NoSuchElementException("No registry entry for " + key);
        return value;
    }

    default T getOrThrow(NamespacedKey key) { return getOrThrow((Key) key); }

    default T getOrThrow(TypedKey<T> key) {
        T value = get(key);
        if (value == null) throw new NoSuchElementException("No registry entry for " + key);
        return value;
    }

    default NamespacedKey getKeyOrThrow(T value) {
        NamespacedKey key = getKey(value);
        if (key == null) throw new NoSuchElementException("Not registered: " + value);
        return key;
    }

    boolean hasTag(TagKey<T> key);
    Tag<T> getTag(TagKey<T> key);
    Collection<Tag<T>> getTags();
    default Collection<T> getTagValues(TagKey<T> key) { return getTag(key).resolve(this); }

    default T match(String input) {
        if (input == null) throw new IllegalArgumentException("input must not be null");
        try {
            return get(NamespacedKey.fromString(input.toLowerCase(Locale.ROOT).replaceAll("\\s+", "_")));
        } catch (IllegalArgumentException invalid) {
            return null;
        }
    }

    class SimpleRegistry extends NotARegistry {}
    class NotARegistry {}
}
