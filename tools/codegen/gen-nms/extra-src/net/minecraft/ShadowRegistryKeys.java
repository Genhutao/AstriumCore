package net.minecraft;

/**
 * Real ResourceKey construction plus the Registries static registry-key constants.
 *
 * <p>bigglobe creates its block keys with {@code ResourceKey.create(Registries.BLOCK, id)} and
 * validates {@code block.getDescriptionId()}. The generated tree had three gaps: the ResourceKey
 * factories were ABI-dispatch stubs returning null, {@code Registries.BLOCK} was an uninitialised
 * static field, and {@code identifier()} returned null. This helper implements the real bodies:
 * <pre>
 *   create(ResourceKey registryKey, Identifier location) = new ResourceKey(registryKey.identifier, location)
 *   create(Identifier registryName, Identifier location) = new ResourceKey(registryName, location)
 *   createRegistryKey(Identifier location) = create(Identifier("minecraft", "root"), location)
 *   identifier() = this.identifier (field_25138); registry() = this.registryName (field_25137)
 * </pre>
 *
 * <p>Registry paths are the resource paths from vanilla's {@code Registries} class (worldgen entries
 * keep their {@code worldgen/} prefix; everything else is the lowercased field name).
 */
public final class ShadowRegistryKeys {
    private ShadowRegistryKeys() {}

    private static final class_2960 ROOT = new class_2960("minecraft", "root");

    /** {@code ResourceKey.create(ResourceKey, Identifier)}. */
    public static class_5321 create(class_5321 registryKey, class_2960 location) {
        final class_2960 registryName = registryKey == null ? null : registryKey.getField_25138();
        return new class_5321(registryName, location);
    }

    /** {@code ResourceKey.create(Identifier, Identifier)} (private in vanilla, used by helpers). */
    public static class_5321 create(class_2960 registryName, class_2960 location) {
        return new class_5321(registryName, location);
    }

    /** {@code ResourceKey.createRegistryKey(Identifier)}. */
    public static class_5321 createRegistryKey(class_2960 location) {
        return new class_5321(ROOT, location);
    }

    /** {@code ResourceKey.registryKey()} = createRegistryKey(this.registryName). */
    public static class_5321 registryKeyOf(class_5321 self) {
        return createRegistryKey(self == null ? null : self.getField_25137());
    }

    /**
     * A Biomes constant ({@code net.minecraft.world.level.biome.Biomes}): vanilla builds every
     * one with {@code register("<lowercase field name>")} =
     * ResourceKey.create(Registries.BIOME, Identifier.withDefaultNamespace(path)). Mods read
     * these static fields (critters passes Biomes.PLAINS etc. to CACSpawnConfig.biome()).
     */
    public static class_5321 biomeKey(String fieldName) {
        return new class_5321(new class_2960("minecraft", "worldgen/biome"),
                new class_2960("minecraft", fieldName.toLowerCase(java.util.Locale.ROOT)));
    }

    /** A registry key for {@code Registries.<FIELD>}, e.g. BLOCK -> minecraft:block. */
    public static class_5321 registryKey(String fieldName) {
        return new class_5321(ROOT, new class_2960("minecraft", pathFor(fieldName)));
    }

    private static String pathFor(String fieldName) {
        switch (fieldName) {
            case "BIOME_SOURCE": return "worldgen/biome_source";
            case "BLOCK_STATE_PROVIDER_TYPE": return "worldgen/block_state_provider_type";
            case "CARVER": return "worldgen/carver";
            case "CHUNK_GENERATOR": return "worldgen/chunk_generator";
            case "DENSITY_FUNCTION_TYPE": return "worldgen/density_function_type";
            case "FEATURE_SIZE_TYPE": return "worldgen/feature_size_type";
            case "FEATURE": return "worldgen/feature";
            case "FOLIAGE_PLACER_TYPE": return "worldgen/foliage_placer_type";
            case "MATERIAL_RULE": return "worldgen/material_rule";
            case "PLACEMENT_MODIFIER_TYPE": return "worldgen/placement_modifier_type";
            case "POOL_ALIAS_BINDING": return "worldgen/pool_alias_binding";
            case "ROOT_PLACER_TYPE": return "worldgen/root_placer_type";
            case "STRUCTURE_PIECE": return "worldgen/structure_piece";
            case "STRUCTURE_PLACEMENT": return "worldgen/structure_placement";
            case "STRUCTURE_POOL_ELEMENT": return "worldgen/structure_pool_element";
            case "STRUCTURE_PROCESSOR": return "worldgen/structure_processor";
            case "STRUCTURE_TYPE": return "worldgen/structure_type";
            case "TREE_DECORATOR_TYPE": return "worldgen/tree_decorator_type";
            case "TRUNK_PLACER_TYPE": return "worldgen/trunk_placer_type";
            case "BIOME": return "worldgen/biome";
            case "CONFIGURED_CARVER": return "worldgen/configured_carver";
            case "CONFIGURED_FEATURE": return "worldgen/configured_feature";
            case "DENSITY_FUNCTION": return "worldgen/density_function";
            case "FLAT_LEVEL_GENERATOR_PRESET": return "worldgen/flat_level_generator_preset";
            case "NOISE_SETTINGS": return "worldgen/noise_settings";
            case "NOISE": return "worldgen/noise";
            case "PLACED_FEATURE": return "worldgen/placed_feature";
            case "PROCESSOR_LIST": return "worldgen/processor_list";
            case "STRUCTURE_SET": return "worldgen/structure_set";
            case "STRUCTURE": return "worldgen/structure";
            case "TEMPLATE_POOL": return "worldgen/template_pool";
            case "WORLD_PRESET": return "worldgen/world_preset";
            default: return fieldName.toLowerCase(java.util.Locale.ROOT);
        }
    }
}
