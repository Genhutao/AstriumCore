// ============================================================================
//  io.papermc.paper.datacomponent.DataComponentTypes —— **生成物，请勿手改**
//
//  生成器：tools/codegen/lootgen/gen_item_components_java.py
//  数据真源：reference/mcdata/item_components.json（sha256=440c7e0244bd3011f2f475ee22127d64f82bab96f9fd4e2e0c387814d5e72316，
//  NMS 探针从 BuiltInRegistries.DATA_COMPONENT_TYPE 导出；**注册 id 不是手写的**）。
//
//  96 个 paper-api 1.21.11 公开常量：类型签名保持 paper-api 契约，id/persistent 取
//  真实注册表值（全部非 null —— 插件读 type 不再 IAE，未实现的值编码在
//  ItemStack#getData 抛“原型值对象未实现”UOE，而不是静默 null）。
//  另 8 个注册类型 paper-api 未暴露常量（custom_data/creative_slot_lock/
//  debug_stick_state/entity_data/bucket_entity_data/block_entity_data/bees/lock），
//  以内部实例写入 BY_ID —— Paper 的 getDataTypes() 同样会含这些内部类型。
// ============================================================================
package io.papermc.paper.datacomponent;

public final class DataComponentTypes {

    public static final io.papermc.paper.datacomponent.DataComponentType.Valued<java.lang.Integer> MAX_STACK_SIZE = new com.mcchajian.rt.inventory.ComponentTypeImpl.Valued<java.lang.Integer>("max_stack_size", 1, true);
    public static final io.papermc.paper.datacomponent.DataComponentType.Valued<java.lang.Integer> MAX_DAMAGE = new com.mcchajian.rt.inventory.ComponentTypeImpl.Valued<java.lang.Integer>("max_damage", 2, true);
    public static final io.papermc.paper.datacomponent.DataComponentType.Valued<java.lang.Integer> DAMAGE = new com.mcchajian.rt.inventory.ComponentTypeImpl.Valued<java.lang.Integer>("damage", 3, true);
    public static final io.papermc.paper.datacomponent.DataComponentType.NonValued UNBREAKABLE = new com.mcchajian.rt.inventory.ComponentTypeImpl.NonValued("unbreakable", 4, true);
    public static final io.papermc.paper.datacomponent.DataComponentType.Valued<io.papermc.paper.datacomponent.item.UseEffects> USE_EFFECTS = new com.mcchajian.rt.inventory.ComponentTypeImpl.Valued<io.papermc.paper.datacomponent.item.UseEffects>("use_effects", 5, true);
    public static final io.papermc.paper.datacomponent.DataComponentType.Valued<net.kyori.adventure.text.Component> CUSTOM_NAME = new com.mcchajian.rt.inventory.ComponentTypeImpl.Valued<net.kyori.adventure.text.Component>("custom_name", 6, true);
    public static final io.papermc.paper.datacomponent.DataComponentType.Valued<java.lang.Float> MINIMUM_ATTACK_CHARGE = new com.mcchajian.rt.inventory.ComponentTypeImpl.Valued<java.lang.Float>("minimum_attack_charge", 7, true);
    public static final io.papermc.paper.datacomponent.DataComponentType.Valued<org.bukkit.damage.DamageType> DAMAGE_TYPE = new com.mcchajian.rt.inventory.ComponentTypeImpl.Valued<org.bukkit.damage.DamageType>("damage_type", 8, true);
    public static final io.papermc.paper.datacomponent.DataComponentType.Valued<net.kyori.adventure.text.Component> ITEM_NAME = new com.mcchajian.rt.inventory.ComponentTypeImpl.Valued<net.kyori.adventure.text.Component>("item_name", 9, true);
    public static final io.papermc.paper.datacomponent.DataComponentType.Valued<net.kyori.adventure.key.Key> ITEM_MODEL = new com.mcchajian.rt.inventory.ComponentTypeImpl.Valued<net.kyori.adventure.key.Key>("item_model", 10, true);
    public static final io.papermc.paper.datacomponent.DataComponentType.Valued<io.papermc.paper.datacomponent.item.ItemLore> LORE = new com.mcchajian.rt.inventory.ComponentTypeImpl.Valued<io.papermc.paper.datacomponent.item.ItemLore>("lore", 11, true);
    public static final io.papermc.paper.datacomponent.DataComponentType.Valued<org.bukkit.inventory.ItemRarity> RARITY = new com.mcchajian.rt.inventory.ComponentTypeImpl.Valued<org.bukkit.inventory.ItemRarity>("rarity", 12, true);
    public static final io.papermc.paper.datacomponent.DataComponentType.Valued<io.papermc.paper.datacomponent.item.ItemEnchantments> ENCHANTMENTS = new com.mcchajian.rt.inventory.ComponentTypeImpl.Valued<io.papermc.paper.datacomponent.item.ItemEnchantments>("enchantments", 13, true);
    public static final io.papermc.paper.datacomponent.DataComponentType.Valued<io.papermc.paper.datacomponent.item.ItemAdventurePredicate> CAN_PLACE_ON = new com.mcchajian.rt.inventory.ComponentTypeImpl.Valued<io.papermc.paper.datacomponent.item.ItemAdventurePredicate>("can_place_on", 14, true);
    public static final io.papermc.paper.datacomponent.DataComponentType.Valued<io.papermc.paper.datacomponent.item.ItemAdventurePredicate> CAN_BREAK = new com.mcchajian.rt.inventory.ComponentTypeImpl.Valued<io.papermc.paper.datacomponent.item.ItemAdventurePredicate>("can_break", 15, true);
    public static final io.papermc.paper.datacomponent.DataComponentType.Valued<io.papermc.paper.datacomponent.item.ItemAttributeModifiers> ATTRIBUTE_MODIFIERS = new com.mcchajian.rt.inventory.ComponentTypeImpl.Valued<io.papermc.paper.datacomponent.item.ItemAttributeModifiers>("attribute_modifiers", 16, true);
    public static final io.papermc.paper.datacomponent.DataComponentType.Valued<io.papermc.paper.datacomponent.item.CustomModelData> CUSTOM_MODEL_DATA = new com.mcchajian.rt.inventory.ComponentTypeImpl.Valued<io.papermc.paper.datacomponent.item.CustomModelData>("custom_model_data", 17, true);
    public static final io.papermc.paper.datacomponent.DataComponentType.Valued<io.papermc.paper.datacomponent.item.TooltipDisplay> TOOLTIP_DISPLAY = new com.mcchajian.rt.inventory.ComponentTypeImpl.Valued<io.papermc.paper.datacomponent.item.TooltipDisplay>("tooltip_display", 18, true);
    public static final io.papermc.paper.datacomponent.DataComponentType.Valued<java.lang.Integer> REPAIR_COST = new com.mcchajian.rt.inventory.ComponentTypeImpl.Valued<java.lang.Integer>("repair_cost", 19, true);
    public static final io.papermc.paper.datacomponent.DataComponentType.Valued<java.lang.Boolean> ENCHANTMENT_GLINT_OVERRIDE = new com.mcchajian.rt.inventory.ComponentTypeImpl.Valued<java.lang.Boolean>("enchantment_glint_override", 21, true);
    public static final io.papermc.paper.datacomponent.DataComponentType.NonValued INTANGIBLE_PROJECTILE = new com.mcchajian.rt.inventory.ComponentTypeImpl.NonValued("intangible_projectile", 22, true);
    public static final io.papermc.paper.datacomponent.DataComponentType.Valued<io.papermc.paper.datacomponent.item.FoodProperties> FOOD = new com.mcchajian.rt.inventory.ComponentTypeImpl.Valued<io.papermc.paper.datacomponent.item.FoodProperties>("food", 23, true);
    public static final io.papermc.paper.datacomponent.DataComponentType.Valued<io.papermc.paper.datacomponent.item.Consumable> CONSUMABLE = new com.mcchajian.rt.inventory.ComponentTypeImpl.Valued<io.papermc.paper.datacomponent.item.Consumable>("consumable", 24, true);
    public static final io.papermc.paper.datacomponent.DataComponentType.Valued<io.papermc.paper.datacomponent.item.UseRemainder> USE_REMAINDER = new com.mcchajian.rt.inventory.ComponentTypeImpl.Valued<io.papermc.paper.datacomponent.item.UseRemainder>("use_remainder", 25, true);
    public static final io.papermc.paper.datacomponent.DataComponentType.Valued<io.papermc.paper.datacomponent.item.UseCooldown> USE_COOLDOWN = new com.mcchajian.rt.inventory.ComponentTypeImpl.Valued<io.papermc.paper.datacomponent.item.UseCooldown>("use_cooldown", 26, true);
    public static final io.papermc.paper.datacomponent.DataComponentType.Valued<io.papermc.paper.datacomponent.item.DamageResistant> DAMAGE_RESISTANT = new com.mcchajian.rt.inventory.ComponentTypeImpl.Valued<io.papermc.paper.datacomponent.item.DamageResistant>("damage_resistant", 27, true);
    public static final io.papermc.paper.datacomponent.DataComponentType.Valued<io.papermc.paper.datacomponent.item.Tool> TOOL = new com.mcchajian.rt.inventory.ComponentTypeImpl.Valued<io.papermc.paper.datacomponent.item.Tool>("tool", 28, true);
    public static final io.papermc.paper.datacomponent.DataComponentType.Valued<io.papermc.paper.datacomponent.item.Weapon> WEAPON = new com.mcchajian.rt.inventory.ComponentTypeImpl.Valued<io.papermc.paper.datacomponent.item.Weapon>("weapon", 29, true);
    public static final io.papermc.paper.datacomponent.DataComponentType.Valued<io.papermc.paper.datacomponent.item.Enchantable> ENCHANTABLE = new com.mcchajian.rt.inventory.ComponentTypeImpl.Valued<io.papermc.paper.datacomponent.item.Enchantable>("enchantable", 31, true);
    public static final io.papermc.paper.datacomponent.DataComponentType.Valued<io.papermc.paper.datacomponent.item.Equippable> EQUIPPABLE = new com.mcchajian.rt.inventory.ComponentTypeImpl.Valued<io.papermc.paper.datacomponent.item.Equippable>("equippable", 32, true);
    public static final io.papermc.paper.datacomponent.DataComponentType.Valued<io.papermc.paper.datacomponent.item.Repairable> REPAIRABLE = new com.mcchajian.rt.inventory.ComponentTypeImpl.Valued<io.papermc.paper.datacomponent.item.Repairable>("repairable", 33, true);
    public static final io.papermc.paper.datacomponent.DataComponentType.NonValued GLIDER = new com.mcchajian.rt.inventory.ComponentTypeImpl.NonValued("glider", 34, true);
    public static final io.papermc.paper.datacomponent.DataComponentType.Valued<net.kyori.adventure.key.Key> TOOLTIP_STYLE = new com.mcchajian.rt.inventory.ComponentTypeImpl.Valued<net.kyori.adventure.key.Key>("tooltip_style", 35, true);
    public static final io.papermc.paper.datacomponent.DataComponentType.Valued<io.papermc.paper.datacomponent.item.DeathProtection> DEATH_PROTECTION = new com.mcchajian.rt.inventory.ComponentTypeImpl.Valued<io.papermc.paper.datacomponent.item.DeathProtection>("death_protection", 36, true);
    public static final io.papermc.paper.datacomponent.DataComponentType.Valued<io.papermc.paper.datacomponent.item.BlocksAttacks> BLOCKS_ATTACKS = new com.mcchajian.rt.inventory.ComponentTypeImpl.Valued<io.papermc.paper.datacomponent.item.BlocksAttacks>("blocks_attacks", 37, true);
    public static final io.papermc.paper.datacomponent.DataComponentType.Valued<io.papermc.paper.datacomponent.item.PiercingWeapon> PIERCING_WEAPON = new com.mcchajian.rt.inventory.ComponentTypeImpl.Valued<io.papermc.paper.datacomponent.item.PiercingWeapon>("piercing_weapon", 38, true);
    public static final io.papermc.paper.datacomponent.DataComponentType.Valued<io.papermc.paper.datacomponent.item.KineticWeapon> KINETIC_WEAPON = new com.mcchajian.rt.inventory.ComponentTypeImpl.Valued<io.papermc.paper.datacomponent.item.KineticWeapon>("kinetic_weapon", 39, true);
    public static final io.papermc.paper.datacomponent.DataComponentType.Valued<io.papermc.paper.datacomponent.item.AttackRange> ATTACK_RANGE = new com.mcchajian.rt.inventory.ComponentTypeImpl.Valued<io.papermc.paper.datacomponent.item.AttackRange>("attack_range", 30, true);
    public static final io.papermc.paper.datacomponent.DataComponentType.Valued<io.papermc.paper.datacomponent.item.SwingAnimation> SWING_ANIMATION = new com.mcchajian.rt.inventory.ComponentTypeImpl.Valued<io.papermc.paper.datacomponent.item.SwingAnimation>("swing_animation", 40, true);
    public static final io.papermc.paper.datacomponent.DataComponentType.Valued<io.papermc.paper.datacomponent.item.ItemEnchantments> STORED_ENCHANTMENTS = new com.mcchajian.rt.inventory.ComponentTypeImpl.Valued<io.papermc.paper.datacomponent.item.ItemEnchantments>("stored_enchantments", 41, true);
    public static final io.papermc.paper.datacomponent.DataComponentType.Valued<io.papermc.paper.datacomponent.item.DyedItemColor> DYED_COLOR = new com.mcchajian.rt.inventory.ComponentTypeImpl.Valued<io.papermc.paper.datacomponent.item.DyedItemColor>("dyed_color", 42, true);
    public static final io.papermc.paper.datacomponent.DataComponentType.Valued<io.papermc.paper.datacomponent.item.MapItemColor> MAP_COLOR = new com.mcchajian.rt.inventory.ComponentTypeImpl.Valued<io.papermc.paper.datacomponent.item.MapItemColor>("map_color", 43, true);
    public static final io.papermc.paper.datacomponent.DataComponentType.Valued<io.papermc.paper.datacomponent.item.MapId> MAP_ID = new com.mcchajian.rt.inventory.ComponentTypeImpl.Valued<io.papermc.paper.datacomponent.item.MapId>("map_id", 44, true);
    public static final io.papermc.paper.datacomponent.DataComponentType.Valued<io.papermc.paper.datacomponent.item.MapDecorations> MAP_DECORATIONS = new com.mcchajian.rt.inventory.ComponentTypeImpl.Valued<io.papermc.paper.datacomponent.item.MapDecorations>("map_decorations", 45, true);
    public static final io.papermc.paper.datacomponent.DataComponentType.Valued<io.papermc.paper.item.MapPostProcessing> MAP_POST_PROCESSING = new com.mcchajian.rt.inventory.ComponentTypeImpl.Valued<io.papermc.paper.item.MapPostProcessing>("map_post_processing", 46, false);
    public static final io.papermc.paper.datacomponent.DataComponentType.Valued<io.papermc.paper.datacomponent.item.ChargedProjectiles> CHARGED_PROJECTILES = new com.mcchajian.rt.inventory.ComponentTypeImpl.Valued<io.papermc.paper.datacomponent.item.ChargedProjectiles>("charged_projectiles", 47, true);
    public static final io.papermc.paper.datacomponent.DataComponentType.Valued<io.papermc.paper.datacomponent.item.BundleContents> BUNDLE_CONTENTS = new com.mcchajian.rt.inventory.ComponentTypeImpl.Valued<io.papermc.paper.datacomponent.item.BundleContents>("bundle_contents", 48, true);
    public static final io.papermc.paper.datacomponent.DataComponentType.Valued<io.papermc.paper.datacomponent.item.PotionContents> POTION_CONTENTS = new com.mcchajian.rt.inventory.ComponentTypeImpl.Valued<io.papermc.paper.datacomponent.item.PotionContents>("potion_contents", 49, true);
    public static final io.papermc.paper.datacomponent.DataComponentType.Valued<java.lang.Float> POTION_DURATION_SCALE = new com.mcchajian.rt.inventory.ComponentTypeImpl.Valued<java.lang.Float>("potion_duration_scale", 50, true);
    public static final io.papermc.paper.datacomponent.DataComponentType.Valued<io.papermc.paper.datacomponent.item.SuspiciousStewEffects> SUSPICIOUS_STEW_EFFECTS = new com.mcchajian.rt.inventory.ComponentTypeImpl.Valued<io.papermc.paper.datacomponent.item.SuspiciousStewEffects>("suspicious_stew_effects", 51, true);
    public static final io.papermc.paper.datacomponent.DataComponentType.Valued<io.papermc.paper.datacomponent.item.WritableBookContent> WRITABLE_BOOK_CONTENT = new com.mcchajian.rt.inventory.ComponentTypeImpl.Valued<io.papermc.paper.datacomponent.item.WritableBookContent>("writable_book_content", 52, true);
    public static final io.papermc.paper.datacomponent.DataComponentType.Valued<io.papermc.paper.datacomponent.item.WrittenBookContent> WRITTEN_BOOK_CONTENT = new com.mcchajian.rt.inventory.ComponentTypeImpl.Valued<io.papermc.paper.datacomponent.item.WrittenBookContent>("written_book_content", 53, true);
    public static final io.papermc.paper.datacomponent.DataComponentType.Valued<io.papermc.paper.datacomponent.item.ItemArmorTrim> TRIM = new com.mcchajian.rt.inventory.ComponentTypeImpl.Valued<io.papermc.paper.datacomponent.item.ItemArmorTrim>("trim", 54, true);
    public static final io.papermc.paper.datacomponent.DataComponentType.Valued<org.bukkit.MusicInstrument> INSTRUMENT = new com.mcchajian.rt.inventory.ComponentTypeImpl.Valued<org.bukkit.MusicInstrument>("instrument", 59, true);
    public static final io.papermc.paper.datacomponent.DataComponentType.Valued<org.bukkit.inventory.meta.trim.TrimMaterial> PROVIDES_TRIM_MATERIAL = new com.mcchajian.rt.inventory.ComponentTypeImpl.Valued<org.bukkit.inventory.meta.trim.TrimMaterial>("provides_trim_material", 60, true);
    public static final io.papermc.paper.datacomponent.DataComponentType.Valued<io.papermc.paper.datacomponent.item.OminousBottleAmplifier> OMINOUS_BOTTLE_AMPLIFIER = new com.mcchajian.rt.inventory.ComponentTypeImpl.Valued<io.papermc.paper.datacomponent.item.OminousBottleAmplifier>("ominous_bottle_amplifier", 61, true);
    public static final io.papermc.paper.datacomponent.DataComponentType.Valued<io.papermc.paper.datacomponent.item.JukeboxPlayable> JUKEBOX_PLAYABLE = new com.mcchajian.rt.inventory.ComponentTypeImpl.Valued<io.papermc.paper.datacomponent.item.JukeboxPlayable>("jukebox_playable", 62, true);
    public static final io.papermc.paper.datacomponent.DataComponentType.Valued<io.papermc.paper.registry.tag.TagKey<org.bukkit.block.banner.PatternType>> PROVIDES_BANNER_PATTERNS = new com.mcchajian.rt.inventory.ComponentTypeImpl.Valued<io.papermc.paper.registry.tag.TagKey<org.bukkit.block.banner.PatternType>>("provides_banner_patterns", 63, true);
    public static final io.papermc.paper.datacomponent.DataComponentType.Valued<java.util.List<net.kyori.adventure.key.Key>> RECIPES = new com.mcchajian.rt.inventory.ComponentTypeImpl.Valued<java.util.List<net.kyori.adventure.key.Key>>("recipes", 64, true);
    public static final io.papermc.paper.datacomponent.DataComponentType.Valued<io.papermc.paper.datacomponent.item.LodestoneTracker> LODESTONE_TRACKER = new com.mcchajian.rt.inventory.ComponentTypeImpl.Valued<io.papermc.paper.datacomponent.item.LodestoneTracker>("lodestone_tracker", 65, true);
    public static final io.papermc.paper.datacomponent.DataComponentType.Valued<org.bukkit.FireworkEffect> FIREWORK_EXPLOSION = new com.mcchajian.rt.inventory.ComponentTypeImpl.Valued<org.bukkit.FireworkEffect>("firework_explosion", 66, true);
    public static final io.papermc.paper.datacomponent.DataComponentType.Valued<io.papermc.paper.datacomponent.item.Fireworks> FIREWORKS = new com.mcchajian.rt.inventory.ComponentTypeImpl.Valued<io.papermc.paper.datacomponent.item.Fireworks>("fireworks", 67, true);
    public static final io.papermc.paper.datacomponent.DataComponentType.Valued<io.papermc.paper.datacomponent.item.ResolvableProfile> PROFILE = new com.mcchajian.rt.inventory.ComponentTypeImpl.Valued<io.papermc.paper.datacomponent.item.ResolvableProfile>("profile", 68, true);
    public static final io.papermc.paper.datacomponent.DataComponentType.Valued<net.kyori.adventure.key.Key> NOTE_BLOCK_SOUND = new com.mcchajian.rt.inventory.ComponentTypeImpl.Valued<net.kyori.adventure.key.Key>("note_block_sound", 69, true);
    public static final io.papermc.paper.datacomponent.DataComponentType.Valued<io.papermc.paper.datacomponent.item.BannerPatternLayers> BANNER_PATTERNS = new com.mcchajian.rt.inventory.ComponentTypeImpl.Valued<io.papermc.paper.datacomponent.item.BannerPatternLayers>("banner_patterns", 70, true);
    public static final io.papermc.paper.datacomponent.DataComponentType.Valued<org.bukkit.DyeColor> BASE_COLOR = new com.mcchajian.rt.inventory.ComponentTypeImpl.Valued<org.bukkit.DyeColor>("base_color", 71, true);
    public static final io.papermc.paper.datacomponent.DataComponentType.Valued<io.papermc.paper.datacomponent.item.PotDecorations> POT_DECORATIONS = new com.mcchajian.rt.inventory.ComponentTypeImpl.Valued<io.papermc.paper.datacomponent.item.PotDecorations>("pot_decorations", 72, true);
    public static final io.papermc.paper.datacomponent.DataComponentType.Valued<io.papermc.paper.datacomponent.item.ItemContainerContents> CONTAINER = new com.mcchajian.rt.inventory.ComponentTypeImpl.Valued<io.papermc.paper.datacomponent.item.ItemContainerContents>("container", 73, true);
    public static final io.papermc.paper.datacomponent.DataComponentType.Valued<io.papermc.paper.datacomponent.item.BlockItemDataProperties> BLOCK_DATA = new com.mcchajian.rt.inventory.ComponentTypeImpl.Valued<io.papermc.paper.datacomponent.item.BlockItemDataProperties>("block_state", 74, true);
    public static final io.papermc.paper.datacomponent.DataComponentType.Valued<io.papermc.paper.datacomponent.item.SeededContainerLoot> CONTAINER_LOOT = new com.mcchajian.rt.inventory.ComponentTypeImpl.Valued<io.papermc.paper.datacomponent.item.SeededContainerLoot>("container_loot", 77, true);
    public static final io.papermc.paper.datacomponent.DataComponentType.Valued<net.kyori.adventure.key.Key> BREAK_SOUND = new com.mcchajian.rt.inventory.ComponentTypeImpl.Valued<net.kyori.adventure.key.Key>("break_sound", 78, true);
    public static final io.papermc.paper.datacomponent.DataComponentType.Valued<org.bukkit.entity.Villager.Type> VILLAGER_VARIANT = new com.mcchajian.rt.inventory.ComponentTypeImpl.Valued<org.bukkit.entity.Villager.Type>("villager/variant", 79, true);
    public static final io.papermc.paper.datacomponent.DataComponentType.Valued<org.bukkit.entity.Wolf.Variant> WOLF_VARIANT = new com.mcchajian.rt.inventory.ComponentTypeImpl.Valued<org.bukkit.entity.Wolf.Variant>("wolf/variant", 80, true);
    public static final io.papermc.paper.datacomponent.DataComponentType.Valued<org.bukkit.entity.Wolf.SoundVariant> WOLF_SOUND_VARIANT = new com.mcchajian.rt.inventory.ComponentTypeImpl.Valued<org.bukkit.entity.Wolf.SoundVariant>("wolf/sound_variant", 81, true);
    public static final io.papermc.paper.datacomponent.DataComponentType.Valued<org.bukkit.DyeColor> WOLF_COLLAR = new com.mcchajian.rt.inventory.ComponentTypeImpl.Valued<org.bukkit.DyeColor>("wolf/collar", 82, true);
    public static final io.papermc.paper.datacomponent.DataComponentType.Valued<org.bukkit.entity.Fox.Type> FOX_VARIANT = new com.mcchajian.rt.inventory.ComponentTypeImpl.Valued<org.bukkit.entity.Fox.Type>("fox/variant", 83, true);
    public static final io.papermc.paper.datacomponent.DataComponentType.Valued<org.bukkit.entity.Salmon.Variant> SALMON_SIZE = new com.mcchajian.rt.inventory.ComponentTypeImpl.Valued<org.bukkit.entity.Salmon.Variant>("salmon/size", 84, true);
    public static final io.papermc.paper.datacomponent.DataComponentType.Valued<org.bukkit.entity.Parrot.Variant> PARROT_VARIANT = new com.mcchajian.rt.inventory.ComponentTypeImpl.Valued<org.bukkit.entity.Parrot.Variant>("parrot/variant", 85, true);
    public static final io.papermc.paper.datacomponent.DataComponentType.Valued<org.bukkit.entity.TropicalFish.Pattern> TROPICAL_FISH_PATTERN = new com.mcchajian.rt.inventory.ComponentTypeImpl.Valued<org.bukkit.entity.TropicalFish.Pattern>("tropical_fish/pattern", 86, true);
    public static final io.papermc.paper.datacomponent.DataComponentType.Valued<org.bukkit.DyeColor> TROPICAL_FISH_BASE_COLOR = new com.mcchajian.rt.inventory.ComponentTypeImpl.Valued<org.bukkit.DyeColor>("tropical_fish/base_color", 87, true);
    public static final io.papermc.paper.datacomponent.DataComponentType.Valued<org.bukkit.DyeColor> TROPICAL_FISH_PATTERN_COLOR = new com.mcchajian.rt.inventory.ComponentTypeImpl.Valued<org.bukkit.DyeColor>("tropical_fish/pattern_color", 88, true);
    public static final io.papermc.paper.datacomponent.DataComponentType.Valued<org.bukkit.entity.MushroomCow.Variant> MOOSHROOM_VARIANT = new com.mcchajian.rt.inventory.ComponentTypeImpl.Valued<org.bukkit.entity.MushroomCow.Variant>("mooshroom/variant", 89, true);
    public static final io.papermc.paper.datacomponent.DataComponentType.Valued<org.bukkit.entity.Rabbit.Type> RABBIT_VARIANT = new com.mcchajian.rt.inventory.ComponentTypeImpl.Valued<org.bukkit.entity.Rabbit.Type>("rabbit/variant", 90, true);
    public static final io.papermc.paper.datacomponent.DataComponentType.Valued<org.bukkit.entity.Pig.Variant> PIG_VARIANT = new com.mcchajian.rt.inventory.ComponentTypeImpl.Valued<org.bukkit.entity.Pig.Variant>("pig/variant", 91, true);
    public static final io.papermc.paper.datacomponent.DataComponentType.Valued<org.bukkit.entity.Cow.Variant> COW_VARIANT = new com.mcchajian.rt.inventory.ComponentTypeImpl.Valued<org.bukkit.entity.Cow.Variant>("cow/variant", 92, true);
    public static final io.papermc.paper.datacomponent.DataComponentType.Valued<org.bukkit.entity.Chicken.Variant> CHICKEN_VARIANT = new com.mcchajian.rt.inventory.ComponentTypeImpl.Valued<org.bukkit.entity.Chicken.Variant>("chicken/variant", 93, true);
    public static final io.papermc.paper.datacomponent.DataComponentType.Valued<org.bukkit.entity.Frog.Variant> FROG_VARIANT = new com.mcchajian.rt.inventory.ComponentTypeImpl.Valued<org.bukkit.entity.Frog.Variant>("frog/variant", 95, true);
    public static final io.papermc.paper.datacomponent.DataComponentType.Valued<org.bukkit.entity.Horse.Color> HORSE_VARIANT = new com.mcchajian.rt.inventory.ComponentTypeImpl.Valued<org.bukkit.entity.Horse.Color>("horse/variant", 96, true);
    public static final io.papermc.paper.datacomponent.DataComponentType.Valued<org.bukkit.Art> PAINTING_VARIANT = new com.mcchajian.rt.inventory.ComponentTypeImpl.Valued<org.bukkit.Art>("painting/variant", 97, true);
    public static final io.papermc.paper.datacomponent.DataComponentType.Valued<org.bukkit.entity.Llama.Color> LLAMA_VARIANT = new com.mcchajian.rt.inventory.ComponentTypeImpl.Valued<org.bukkit.entity.Llama.Color>("llama/variant", 98, true);
    public static final io.papermc.paper.datacomponent.DataComponentType.Valued<org.bukkit.entity.Axolotl.Variant> AXOLOTL_VARIANT = new com.mcchajian.rt.inventory.ComponentTypeImpl.Valued<org.bukkit.entity.Axolotl.Variant>("axolotl/variant", 99, true);
    public static final io.papermc.paper.datacomponent.DataComponentType.Valued<org.bukkit.entity.ZombieNautilus.Variant> ZOMBIE_NAUTILUS_VARIANT = new com.mcchajian.rt.inventory.ComponentTypeImpl.Valued<org.bukkit.entity.ZombieNautilus.Variant>("zombie_nautilus/variant", 94, true);
    public static final io.papermc.paper.datacomponent.DataComponentType.Valued<org.bukkit.entity.Cat.Type> CAT_VARIANT = new com.mcchajian.rt.inventory.ComponentTypeImpl.Valued<org.bukkit.entity.Cat.Type>("cat/variant", 100, true);
    public static final io.papermc.paper.datacomponent.DataComponentType.Valued<org.bukkit.DyeColor> CAT_COLLAR = new com.mcchajian.rt.inventory.ComponentTypeImpl.Valued<org.bukkit.DyeColor>("cat/collar", 101, true);
    public static final io.papermc.paper.datacomponent.DataComponentType.Valued<org.bukkit.DyeColor> SHEEP_COLOR = new com.mcchajian.rt.inventory.ComponentTypeImpl.Valued<org.bukkit.DyeColor>("sheep/color", 102, true);
    public static final io.papermc.paper.datacomponent.DataComponentType.Valued<org.bukkit.DyeColor> SHULKER_COLOR = new com.mcchajian.rt.inventory.ComponentTypeImpl.Valued<org.bukkit.DyeColor>("shulker/color", 103, true);

    /** 注册表 id → 组件类型（104 个；缺失即生成器 bug，构造期断言）。 */
    private static final DataComponentType[] BY_ID =
            new DataComponentType[104];

    static {
        BY_ID[1] = MAX_STACK_SIZE;
        BY_ID[2] = MAX_DAMAGE;
        BY_ID[3] = DAMAGE;
        BY_ID[4] = UNBREAKABLE;
        BY_ID[5] = USE_EFFECTS;
        BY_ID[6] = CUSTOM_NAME;
        BY_ID[7] = MINIMUM_ATTACK_CHARGE;
        BY_ID[8] = DAMAGE_TYPE;
        BY_ID[9] = ITEM_NAME;
        BY_ID[10] = ITEM_MODEL;
        BY_ID[11] = LORE;
        BY_ID[12] = RARITY;
        BY_ID[13] = ENCHANTMENTS;
        BY_ID[14] = CAN_PLACE_ON;
        BY_ID[15] = CAN_BREAK;
        BY_ID[16] = ATTRIBUTE_MODIFIERS;
        BY_ID[17] = CUSTOM_MODEL_DATA;
        BY_ID[18] = TOOLTIP_DISPLAY;
        BY_ID[19] = REPAIR_COST;
        BY_ID[21] = ENCHANTMENT_GLINT_OVERRIDE;
        BY_ID[22] = INTANGIBLE_PROJECTILE;
        BY_ID[23] = FOOD;
        BY_ID[24] = CONSUMABLE;
        BY_ID[25] = USE_REMAINDER;
        BY_ID[26] = USE_COOLDOWN;
        BY_ID[27] = DAMAGE_RESISTANT;
        BY_ID[28] = TOOL;
        BY_ID[29] = WEAPON;
        BY_ID[31] = ENCHANTABLE;
        BY_ID[32] = EQUIPPABLE;
        BY_ID[33] = REPAIRABLE;
        BY_ID[34] = GLIDER;
        BY_ID[35] = TOOLTIP_STYLE;
        BY_ID[36] = DEATH_PROTECTION;
        BY_ID[37] = BLOCKS_ATTACKS;
        BY_ID[38] = PIERCING_WEAPON;
        BY_ID[39] = KINETIC_WEAPON;
        BY_ID[30] = ATTACK_RANGE;
        BY_ID[40] = SWING_ANIMATION;
        BY_ID[41] = STORED_ENCHANTMENTS;
        BY_ID[42] = DYED_COLOR;
        BY_ID[43] = MAP_COLOR;
        BY_ID[44] = MAP_ID;
        BY_ID[45] = MAP_DECORATIONS;
        BY_ID[46] = MAP_POST_PROCESSING;
        BY_ID[47] = CHARGED_PROJECTILES;
        BY_ID[48] = BUNDLE_CONTENTS;
        BY_ID[49] = POTION_CONTENTS;
        BY_ID[50] = POTION_DURATION_SCALE;
        BY_ID[51] = SUSPICIOUS_STEW_EFFECTS;
        BY_ID[52] = WRITABLE_BOOK_CONTENT;
        BY_ID[53] = WRITTEN_BOOK_CONTENT;
        BY_ID[54] = TRIM;
        BY_ID[59] = INSTRUMENT;
        BY_ID[60] = PROVIDES_TRIM_MATERIAL;
        BY_ID[61] = OMINOUS_BOTTLE_AMPLIFIER;
        BY_ID[62] = JUKEBOX_PLAYABLE;
        BY_ID[63] = PROVIDES_BANNER_PATTERNS;
        BY_ID[64] = RECIPES;
        BY_ID[65] = LODESTONE_TRACKER;
        BY_ID[66] = FIREWORK_EXPLOSION;
        BY_ID[67] = FIREWORKS;
        BY_ID[68] = PROFILE;
        BY_ID[69] = NOTE_BLOCK_SOUND;
        BY_ID[70] = BANNER_PATTERNS;
        BY_ID[71] = BASE_COLOR;
        BY_ID[72] = POT_DECORATIONS;
        BY_ID[73] = CONTAINER;
        BY_ID[74] = BLOCK_DATA;
        BY_ID[77] = CONTAINER_LOOT;
        BY_ID[78] = BREAK_SOUND;
        BY_ID[79] = VILLAGER_VARIANT;
        BY_ID[80] = WOLF_VARIANT;
        BY_ID[81] = WOLF_SOUND_VARIANT;
        BY_ID[82] = WOLF_COLLAR;
        BY_ID[83] = FOX_VARIANT;
        BY_ID[84] = SALMON_SIZE;
        BY_ID[85] = PARROT_VARIANT;
        BY_ID[86] = TROPICAL_FISH_PATTERN;
        BY_ID[87] = TROPICAL_FISH_BASE_COLOR;
        BY_ID[88] = TROPICAL_FISH_PATTERN_COLOR;
        BY_ID[89] = MOOSHROOM_VARIANT;
        BY_ID[90] = RABBIT_VARIANT;
        BY_ID[91] = PIG_VARIANT;
        BY_ID[92] = COW_VARIANT;
        BY_ID[93] = CHICKEN_VARIANT;
        BY_ID[95] = FROG_VARIANT;
        BY_ID[96] = HORSE_VARIANT;
        BY_ID[97] = PAINTING_VARIANT;
        BY_ID[98] = LLAMA_VARIANT;
        BY_ID[99] = AXOLOTL_VARIANT;
        BY_ID[94] = ZOMBIE_NAUTILUS_VARIANT;
        BY_ID[100] = CAT_VARIANT;
        BY_ID[101] = CAT_COLLAR;
        BY_ID[102] = SHEEP_COLOR;
        BY_ID[103] = SHULKER_COLOR;
        BY_ID[0] = new com.mcchajian.rt.inventory.ComponentTypeImpl.Valued<java.lang.Object>("custom_data", 0, true);
        BY_ID[20] = new com.mcchajian.rt.inventory.ComponentTypeImpl.Valued<java.lang.Object>("creative_slot_lock", 20, false);
        BY_ID[55] = new com.mcchajian.rt.inventory.ComponentTypeImpl.Valued<java.lang.Object>("debug_stick_state", 55, true);
        BY_ID[56] = new com.mcchajian.rt.inventory.ComponentTypeImpl.Valued<java.lang.Object>("entity_data", 56, true);
        BY_ID[57] = new com.mcchajian.rt.inventory.ComponentTypeImpl.Valued<java.lang.Object>("bucket_entity_data", 57, true);
        BY_ID[58] = new com.mcchajian.rt.inventory.ComponentTypeImpl.Valued<java.lang.Object>("block_entity_data", 58, true);
        BY_ID[75] = new com.mcchajian.rt.inventory.ComponentTypeImpl.Valued<java.lang.Object>("bees", 75, true);
        BY_ID[76] = new com.mcchajian.rt.inventory.ComponentTypeImpl.Valued<java.lang.Object>("lock", 76, true);
        for (int i = 0; i < BY_ID.length; ++i) {
            if (BY_ID[i] == null) {
                throw new IllegalStateException(
                        "DataComponentTypes.BY_ID[" + i + "] 未填充（注册表导出不完整）");
            }
        }
    }

    /** 注册表 id → 组件类型；越界返回 {@code null}（调用方按“无此组件”处理）。 */
    public static DataComponentType byId(final int id) {
        return (id >= 0 && id < BY_ID.length) ? BY_ID[id] : null;
    }

    /** 注册表组件类型总数（1.21.11 = 104）。 */
    public static int registrySize() {
        return BY_ID.length;
    }

    private DataComponentTypes() {
    }
}
