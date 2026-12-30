package io.papermc.paper.registry;

import io.papermc.paper.registry.tag.TagKey;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.key.Keyed;
import org.bukkit.NamespacedKey;

/** Registry identifiers are independent of whether a world supplies entries. */
public interface RegistryKey<T> extends Keyed {
    RegistryKey<org.bukkit.GameEvent> GAME_EVENT = of("game_event");
    RegistryKey<org.bukkit.generator.structure.StructureType> STRUCTURE_TYPE = of("worldgen/structure_type");
    RegistryKey<org.bukkit.potion.PotionEffectType> MOB_EFFECT = of("mob_effect");
    RegistryKey<org.bukkit.block.BlockType> BLOCK = of("block");
    RegistryKey<org.bukkit.inventory.ItemType> ITEM = of("item");
    RegistryKey<org.bukkit.entity.Villager.Profession> VILLAGER_PROFESSION = of("villager_profession");
    RegistryKey<org.bukkit.entity.Villager.Type> VILLAGER_TYPE = of("villager_type");
    RegistryKey<org.bukkit.map.MapCursor.Type> MAP_DECORATION_TYPE = of("map_decoration_type");
    RegistryKey<org.bukkit.inventory.MenuType> MENU = of("menu");
    RegistryKey<org.bukkit.attribute.Attribute> ATTRIBUTE = of("attribute");
    RegistryKey<org.bukkit.Fluid> FLUID = of("fluid");
    RegistryKey<org.bukkit.Sound> SOUND_EVENT = of("sound_event");
    RegistryKey<io.papermc.paper.datacomponent.DataComponentType> DATA_COMPONENT_TYPE = of("data_component_type");
    RegistryKey<org.bukkit.GameRule<?>> GAME_RULE = of("game_rule");
    RegistryKey<org.bukkit.block.Biome> BIOME = of("worldgen/biome");
    RegistryKey<org.bukkit.generator.structure.Structure> STRUCTURE = of("worldgen/structure");
    RegistryKey<org.bukkit.inventory.meta.trim.TrimMaterial> TRIM_MATERIAL = of("trim_material");
    RegistryKey<org.bukkit.inventory.meta.trim.TrimPattern> TRIM_PATTERN = of("trim_pattern");
    RegistryKey<org.bukkit.damage.DamageType> DAMAGE_TYPE = of("damage_type");
    RegistryKey<org.bukkit.entity.Wolf.Variant> WOLF_VARIANT = of("wolf_variant");
    RegistryKey<org.bukkit.entity.Wolf.SoundVariant> WOLF_SOUND_VARIANT = of("wolf_sound_variant");
    RegistryKey<org.bukkit.enchantments.Enchantment> ENCHANTMENT = of("enchantment");
    RegistryKey<org.bukkit.JukeboxSong> JUKEBOX_SONG = of("jukebox_song");
    RegistryKey<org.bukkit.block.banner.PatternType> BANNER_PATTERN = of("banner_pattern");
    RegistryKey<org.bukkit.Art> PAINTING_VARIANT = of("painting_variant");
    RegistryKey<org.bukkit.MusicInstrument> INSTRUMENT = of("instrument");
    RegistryKey<org.bukkit.entity.Cat.Type> CAT_VARIANT = of("cat_variant");
    RegistryKey<org.bukkit.entity.Frog.Variant> FROG_VARIANT = of("frog_variant");
    RegistryKey<org.bukkit.entity.Chicken.Variant> CHICKEN_VARIANT = of("chicken_variant");
    RegistryKey<org.bukkit.entity.Cow.Variant> COW_VARIANT = of("cow_variant");
    RegistryKey<org.bukkit.entity.Pig.Variant> PIG_VARIANT = of("pig_variant");
    RegistryKey<org.bukkit.entity.ZombieNautilus.Variant> ZOMBIE_NAUTILUS_VARIANT = of("zombie_nautilus_variant");
    RegistryKey<io.papermc.paper.dialog.Dialog> DIALOG = of("dialog");
    RegistryKey<org.bukkit.entity.EntityType> ENTITY_TYPE = of("entity_type");
    RegistryKey<org.bukkit.Particle> PARTICLE_TYPE = of("particle_type");
    RegistryKey<org.bukkit.potion.PotionType> POTION = of("potion");
    RegistryKey<org.bukkit.entity.memory.MemoryKey<?>> MEMORY_MODULE_TYPE = of("memory_module_type");

    private static <T> RegistryKey<T> of(String path) {
        NamespacedKey key = NamespacedKey.minecraft(path);
        return () -> key;
    }

    default TypedKey<T> typedKey(Key key) { return TypedKey.create(this, key); }
    default TypedKey<T> typedKey(String key) { return TypedKey.create(this, key); }
    default TagKey<T> tagKey(Key key) { return TagKey.create(this, key); }
    default TagKey<T> tagKey(String key) { return TagKey.create(this, key); }
}
