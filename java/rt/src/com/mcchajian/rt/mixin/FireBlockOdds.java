package com.mcchajian.rt.mixin;

import com.mcchajian.rt.BlockRegistry;
import com.mcchajian.rt.NativeBridge;

/** State/vanilla lookup for the Fabric FireBlock hook. All mod entries live in Fabric itself. */
public final class FireBlockOdds {
    private FireBlockOdds() {}

    private static Object[] blocks(Object fire) {
        // A mod may subclass FireBlock; use the defining loader of its shadow base.
        Class<?> type = fire.getClass();
        while (!(type.getClassLoader() instanceof ShadowClassLoader)) type = type.getSuperclass();
        return ((ShadowClassLoader) type.getClassLoader()).fireBlocks;
    }

    /** One startup snapshot, indexed by native block index. No Fabric types on the host classpath. */
    public static short[] snapshot(ShadowClassLoader shadows) throws ReflectiveOperationException {
        Object[] blocks = shadows.fireBlocks;
        if (blocks == null || !shadows.needsFireHooks()) return null;
        Object fire = blocks[BlockRegistry.findBlock("FIRE")];
        if (fire == null) return null; // Blocks was never seeded: no vanilla block registrations.
        Class<?> block = shadows.loadClass(FireBlockWeaver.BLOCK.replace('/', '.'));
        Class<?> impl = shadows.loadClass(FireBlockWeaver.REGISTRY.replace('/', '.'));
        Class<?> entry = shadows.loadClass(FireBlockWeaver.ENTRY.replace('/', '.'));
        Object registry = impl.getMethod("getInstance", block).invoke(null, fire);
        var lookup = impl.getMethod("getFabric", block);
        var ignite = entry.getMethod("getBurnChance");
        var consume = entry.getMethod("getSpreadChance");
        short[] pairs = new short[2 * blocks.length];
        for (int i = 0; i < blocks.length; i++) {
            // 只查原版单例。remove 的 (0,0) 必须保留，只有 clear 导致的缺项才回退。
            Object value = blocks[i] == null ? null : lookup.invoke(registry, blocks[i]);
            for (int j = 0; j < 2; j++) {
                int odds = value == null ? vanillaOdds(BlockRegistry.materialOf(i), j == 0)
                        : (int) (j == 0 ? ignite : consume).invoke(value);
                // Even the largest spread denominator (400 * 44) saturates below Short.MAX_VALUE.
                pairs[2 * i + j] = (short) Math.clamp(odds, 0, Short.MAX_VALUE);
            }
        }
        return pairs;
    }

    public static Object block(Object fire, Object owner, int state) {
        if (owner != null) return owner;
        if (state < 0 || state >= BlockRegistry.STATE_COUNT) {
            throw new IllegalArgumentException("invalid fire state " + state);
        }
        Object block = blocks(fire)[BlockRegistry.blockOfState(state)];
        if (block == null) throw new IllegalStateException("unseeded fire state " + state);
        return block;
    }

    public static boolean waterlogged(Object fire, Object block, int state) {
        // A mod block's default carrier has no assigned vanilla state. Do not borrow
        // properties (or the vanilla odds below) from the unrelated block at index 0.
        if (block != blocks(fire)[BlockRegistry.blockOfState(state)]) return false;
        String properties = NativeBridge.blockStateString(state);
        if (properties == null) throw new IllegalStateException("missing fire state " + state);
        return properties.contains("waterlogged=true");
    }

    public static int vanilla(Object fire, Object block, int state, boolean burn) {
        Object[] blocks = blocks(fire);
        // Only Blocks.FIRE receives the bootStrap entries. Other FireBlock instances
        // start with empty maps; vanilla Object2IntOpenHashMap's default value is zero.
        if (fire != blocks[BlockRegistry.findBlock("FIRE")]
                || block != blocks[BlockRegistry.blockOfState(state)]) return 0;
        return vanillaOdds(BlockRegistry.materialOfState(state), burn);
    }

    private static int vanillaOdds(org.bukkit.Material material, boolean burn) {
        // FireBlock.bootStrap(), 1.21.11, all 206 setFlammable calls, grouped by pair.
        // Decompiled FireBlock.java SHA-256 0f45b31f1f46e7bee2e40cda22f1e92101e34170c09794b62b2bc561f2af69da.
        // Fabric Entry(burn, spread) = (method_10191/getIgniteOdds, method_10190/getBurnOdds).
        return switch (material) {
            case OAK_PLANKS, SPRUCE_PLANKS, BIRCH_PLANKS, JUNGLE_PLANKS, ACACIA_PLANKS, CHERRY_PLANKS,
                    DARK_OAK_PLANKS, PALE_OAK_PLANKS, MANGROVE_PLANKS, BAMBOO_PLANKS, BAMBOO_MOSAIC, OAK_SLAB,
                    SPRUCE_SLAB, BIRCH_SLAB, JUNGLE_SLAB, ACACIA_SLAB, CHERRY_SLAB, DARK_OAK_SLAB,
                    PALE_OAK_SLAB, MANGROVE_SLAB, BAMBOO_SLAB, BAMBOO_MOSAIC_SLAB, OAK_FENCE_GATE,
                    SPRUCE_FENCE_GATE, BIRCH_FENCE_GATE, JUNGLE_FENCE_GATE, ACACIA_FENCE_GATE,
                    CHERRY_FENCE_GATE, DARK_OAK_FENCE_GATE, PALE_OAK_FENCE_GATE, MANGROVE_FENCE_GATE,
                    BAMBOO_FENCE_GATE, OAK_FENCE, SPRUCE_FENCE, BIRCH_FENCE, JUNGLE_FENCE, ACACIA_FENCE,
                    CHERRY_FENCE, DARK_OAK_FENCE, PALE_OAK_FENCE, MANGROVE_FENCE, BAMBOO_FENCE, OAK_STAIRS,
                    BIRCH_STAIRS, SPRUCE_STAIRS, JUNGLE_STAIRS, ACACIA_STAIRS, CHERRY_STAIRS, DARK_OAK_STAIRS,
                    PALE_OAK_STAIRS, MANGROVE_STAIRS, BAMBOO_STAIRS, BAMBOO_MOSAIC_STAIRS, MANGROVE_ROOTS,
                    COMPOSTER, BEEHIVE -> burn ? 5 : 20;
            case OAK_LOG, SPRUCE_LOG, BIRCH_LOG, JUNGLE_LOG, ACACIA_LOG, CHERRY_LOG, PALE_OAK_LOG,
                    DARK_OAK_LOG, MANGROVE_LOG, BAMBOO_BLOCK, STRIPPED_OAK_LOG, STRIPPED_SPRUCE_LOG,
                    STRIPPED_BIRCH_LOG, STRIPPED_JUNGLE_LOG, STRIPPED_ACACIA_LOG, STRIPPED_CHERRY_LOG,
                    STRIPPED_DARK_OAK_LOG, STRIPPED_PALE_OAK_LOG, STRIPPED_MANGROVE_LOG,
                    STRIPPED_BAMBOO_BLOCK, STRIPPED_OAK_WOOD, STRIPPED_SPRUCE_WOOD, STRIPPED_BIRCH_WOOD,
                    STRIPPED_JUNGLE_WOOD, STRIPPED_ACACIA_WOOD, STRIPPED_CHERRY_WOOD, STRIPPED_DARK_OAK_WOOD,
                    STRIPPED_PALE_OAK_WOOD, STRIPPED_MANGROVE_WOOD, OAK_WOOD, SPRUCE_WOOD, BIRCH_WOOD,
                    JUNGLE_WOOD, ACACIA_WOOD, CHERRY_WOOD, PALE_OAK_WOOD, DARK_OAK_WOOD, MANGROVE_WOOD,
                    COAL_BLOCK -> 5;
            case OAK_LEAVES, SPRUCE_LEAVES, BIRCH_LEAVES, JUNGLE_LEAVES, ACACIA_LEAVES, CHERRY_LEAVES,
                    DARK_OAK_LEAVES, PALE_OAK_LEAVES, MANGROVE_LEAVES, WHITE_WOOL, ORANGE_WOOL, MAGENTA_WOOL,
                    LIGHT_BLUE_WOOL, YELLOW_WOOL, LIME_WOOL, PINK_WOOL, GRAY_WOOL, LIGHT_GRAY_WOOL, CYAN_WOOL,
                    PURPLE_WOOL, BLUE_WOOL, BROWN_WOOL, GREEN_WOOL, RED_WOOL, BLACK_WOOL, DRIED_KELP_BLOCK,
                    AZALEA_LEAVES, FLOWERING_AZALEA_LEAVES, AZALEA, FLOWERING_AZALEA, HANGING_ROOTS -> burn ? 30 : 60;
            case BOOKSHELF, LECTERN, BEE_NEST, ACACIA_SHELF, BAMBOO_SHELF, BIRCH_SHELF, CHERRY_SHELF,
                    DARK_OAK_SHELF, JUNGLE_SHELF, MANGROVE_SHELF, OAK_SHELF, PALE_OAK_SHELF, SPRUCE_SHELF ->
                    burn ? 30 : 20;
            case TNT, VINE, GLOW_LICHEN -> burn ? 15 : 100;
            case SHORT_GRASS, FERN, DEAD_BUSH, SHORT_DRY_GRASS, TALL_DRY_GRASS, SUNFLOWER, LILAC, ROSE_BUSH,
                    PEONY, TALL_GRASS, LARGE_FERN, DANDELION, POPPY, OPEN_EYEBLOSSOM, CLOSED_EYEBLOSSOM,
                    BLUE_ORCHID, ALLIUM, AZURE_BLUET, RED_TULIP, ORANGE_TULIP, WHITE_TULIP, PINK_TULIP,
                    OXEYE_DAISY, CORNFLOWER, LILY_OF_THE_VALLEY, TORCHFLOWER, PITCHER_PLANT, WITHER_ROSE,
                    PINK_PETALS, WILDFLOWERS, LEAF_LITTER, CACTUS_FLOWER, SWEET_BERRY_BUSH, SPORE_BLOSSOM,
                    BIG_DRIPLEAF, BIG_DRIPLEAF_STEM, SMALL_DRIPLEAF, FIREFLY_BUSH, BUSH -> burn ? 60 : 100;
            case HAY_BLOCK, WHITE_CARPET, ORANGE_CARPET, MAGENTA_CARPET, LIGHT_BLUE_CARPET, YELLOW_CARPET,
                    LIME_CARPET, PINK_CARPET, GRAY_CARPET, LIGHT_GRAY_CARPET, CYAN_CARPET, PURPLE_CARPET,
                    BLUE_CARPET, BROWN_CARPET, GREEN_CARPET, RED_CARPET, BLACK_CARPET -> burn ? 60 : 20;
            case TARGET -> burn ? 15 : 20;
            case PALE_MOSS_BLOCK, PALE_MOSS_CARPET, PALE_HANGING_MOSS -> burn ? 5 : 100;
            case BAMBOO, SCAFFOLDING -> 60;
            case CAVE_VINES, CAVE_VINES_PLANT -> burn ? 15 : 60;
            default -> 0;
        };
    }
}
