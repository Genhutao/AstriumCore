// ============================================================================
//  本文件由 tools/regigen/gen_registry.py 生成（薄镜像模板），请勿手改。
//  注册表镜像（第 4 轮 A-1/A-2 + P1 修 A-5/algoA#9 + 第 7 轮 P1 紧凑读缓存）；
//  契约 docs/contracts/registry-mirror-v1.md v1.1
//
//  唯一真源在 C++，宿主在 JVM 创建前把两张只读表地址写入环境变量（十进制字符串）：
//    MCCHAJIAN_REG_TABLE     → u16[29671]：state → blockIndex
//    MCCHAJIAN_DEFAULT_STATE → u16[1166] ：blockIndex → default state（**真实默认组合**）
//  Java 侧用 UnsafeAccess.getShort(base + i*2) 直读，读路径 0 次 JNI、0 字节分配。
//
//  索引（启动期各建一次，之后 O(1)、无分配）：
//    MATERIALS    blockIndex → Material（**生成期常量表**：blocks.json name 序 =
//                 注册表 blockIndex 序；生成器直接写 Material.<NAME> 常量引用，
//                 不再反射 BlockType 字段/排序/valueOf）
//    ORD_TO_BLOCK Material.ordinal → blockIndex（short[]，-1 = 不在注册表；由
//                 MATERIALS 反建，0 反射、0 valueOf）
//  state → Material 的热路径**不加缓存**：直接 MATERIALS[getShort(TABLE_BASE+state*2)]
//  （第 7 轮实测：0.609 ns，优于 59 KiB 惰性缓存的 0.718–0.959 ns）。
//
//  第 7 轮 P1 起**不再有**常驻名字表/最小 state 表：名字解析交给 L2
//  {@code Material.valueOf}（枚举内建静态表）再经 ORD_TO_BLOCK 直取；min ≠ default，
//  故 minState 反建表整体删除（契约 registry-mirror-v1.1 §4）。
//
//  环境变量缺失时**可判定地降级**（抛清晰异常），绝不返回猜测值。
//
//  G3（本轮，真实 bug 修复）：新增 **方块物品别名表**（BlockItem：item 名 != block 名，
//  如 minecraft:redstone→minecraft:redstone_wire）。权威来源 reference/mcdata/item_block_alias.json（sha256=5af1b4d8ee6279f8d2b25351dec17e9235aee2bea8ac95250a0a869f16b5ad19，14 条）。
//  blockIndexOf 仅在"直接映射不存在"时回退别名表，既有 block material 逐项不变。
// ============================================================================
package com.mcchajian.rt;

import java.util.Arrays;
import java.util.Locale;

import org.bukkit.Material;

public final class BlockRegistry {

    /**
     * 生成期数据指纹：状态总数（= blocks.json 的 state 覆盖数）。
     *
     * <p>R3（P1，修审查 B7/Q5）：**不再**把 29671 当运行期硬编码上限 —— 真正的运行期
     * 真源是 MCLAYOUT 清单的 {@code REGTABLE.capacity}（见 {@link #STATE_COUNT}）；
     * 本常量只用于"生成期数据 ↔ 运行期清单"的双向校验（fail-fast）。
     */
    private static final int GEN_EXPECT_STATE_COUNT = 29671;
    /** 生成期数据指纹：方块总数（= blocks.json 条目数）；作用同上。 */
    private static final int GEN_EXPECT_BLOCK_COUNT = 1166;

    /**
     * 状态总数：运行期从 MCLAYOUT 清单 {@code REGTABLE.capacity} 读取（单一真源）；
     * 清单缺失时回退生成期指纹（旧硬编码 fallback 保留一版过渡）。
     */
    public static final int STATE_COUNT =
            ShmLayout.capacityOr(ShmLayout.REGTABLE, GEN_EXPECT_STATE_COUNT);
    /**
     * 方块总数：运行期从 MCLAYOUT 清单 {@code DEFAULTSTATE.capacity} 读取；
     * 清单缺失时回退生成期指纹。
     */
    public static final int BLOCK_COUNT =
            ShmLayout.capacityOr(ShmLayout.DEFAULTSTATE, GEN_EXPECT_BLOCK_COUNT);
    /** air 在名字序下的 blockIndex（C++ mc_reg_block_of_state_exact 越界同值）。 */
    private static final int AIR_BLOCK_INDEX = 19;

    /** C++ state 表基址（0 = 环境变量缺失）。 */
    private static final long TABLE_BASE = readEnvBase("MCCHAJIAN_REG_TABLE");
    /** C++ default state 表基址（0 = 环境变量缺失）。 */
    private static final long DEFAULT_BASE = readEnvBase("MCCHAJIAN_DEFAULT_STATE");
    /**
     * blockIndex → Material（**生成期常量表**：顺序 = blocks.json 的 name 序 =
     * 注册表 blockIndex 序）。
     *
     * <p>与旧实现"反射 {@code BlockType.getDeclaredFields()} + 1,166 名小写
     * TimSort + 1,166×{@code Material.valueOf}"的结果**逐项相同**，但启动期只剩
     * 数组常量赋值：0 反射、0 排序、0 {@code valueOf}，也不再触发
     * {@code BlockType} 枚举初始化（省下 ≈30–70 ms 启动时间）。
     */
    private static final Material[] MATERIALS = {
        Material.ACACIA_BUTTON, Material.ACACIA_DOOR, Material.ACACIA_FENCE, Material.ACACIA_FENCE_GATE,
        Material.ACACIA_HANGING_SIGN, Material.ACACIA_LEAVES, Material.ACACIA_LOG, Material.ACACIA_PLANKS,
        Material.ACACIA_PRESSURE_PLATE, Material.ACACIA_SAPLING, Material.ACACIA_SHELF, Material.ACACIA_SIGN,
        Material.ACACIA_SLAB, Material.ACACIA_STAIRS, Material.ACACIA_TRAPDOOR, Material.ACACIA_WALL_HANGING_SIGN,
        Material.ACACIA_WALL_SIGN, Material.ACACIA_WOOD, Material.ACTIVATOR_RAIL, Material.AIR,
        Material.ALLIUM, Material.AMETHYST_BLOCK, Material.AMETHYST_CLUSTER, Material.ANCIENT_DEBRIS,
        Material.ANDESITE, Material.ANDESITE_SLAB, Material.ANDESITE_STAIRS, Material.ANDESITE_WALL,
        Material.ANVIL, Material.ATTACHED_MELON_STEM, Material.ATTACHED_PUMPKIN_STEM, Material.AZALEA,
        Material.AZALEA_LEAVES, Material.AZURE_BLUET, Material.BAMBOO, Material.BAMBOO_BLOCK,
        Material.BAMBOO_BUTTON, Material.BAMBOO_DOOR, Material.BAMBOO_FENCE, Material.BAMBOO_FENCE_GATE,
        Material.BAMBOO_HANGING_SIGN, Material.BAMBOO_MOSAIC, Material.BAMBOO_MOSAIC_SLAB, Material.BAMBOO_MOSAIC_STAIRS,
        Material.BAMBOO_PLANKS, Material.BAMBOO_PRESSURE_PLATE, Material.BAMBOO_SAPLING, Material.BAMBOO_SHELF,
        Material.BAMBOO_SIGN, Material.BAMBOO_SLAB, Material.BAMBOO_STAIRS, Material.BAMBOO_TRAPDOOR,
        Material.BAMBOO_WALL_HANGING_SIGN, Material.BAMBOO_WALL_SIGN, Material.BARREL, Material.BARRIER,
        Material.BASALT, Material.BEACON, Material.BEDROCK, Material.BEE_NEST,
        Material.BEEHIVE, Material.BEETROOTS, Material.BELL, Material.BIG_DRIPLEAF,
        Material.BIG_DRIPLEAF_STEM, Material.BIRCH_BUTTON, Material.BIRCH_DOOR, Material.BIRCH_FENCE,
        Material.BIRCH_FENCE_GATE, Material.BIRCH_HANGING_SIGN, Material.BIRCH_LEAVES, Material.BIRCH_LOG,
        Material.BIRCH_PLANKS, Material.BIRCH_PRESSURE_PLATE, Material.BIRCH_SAPLING, Material.BIRCH_SHELF,
        Material.BIRCH_SIGN, Material.BIRCH_SLAB, Material.BIRCH_STAIRS, Material.BIRCH_TRAPDOOR,
        Material.BIRCH_WALL_HANGING_SIGN, Material.BIRCH_WALL_SIGN, Material.BIRCH_WOOD, Material.BLACK_BANNER,
        Material.BLACK_BED, Material.BLACK_CANDLE, Material.BLACK_CANDLE_CAKE, Material.BLACK_CARPET,
        Material.BLACK_CONCRETE, Material.BLACK_CONCRETE_POWDER, Material.BLACK_GLAZED_TERRACOTTA, Material.BLACK_SHULKER_BOX,
        Material.BLACK_STAINED_GLASS, Material.BLACK_STAINED_GLASS_PANE, Material.BLACK_TERRACOTTA, Material.BLACK_WALL_BANNER,
        Material.BLACK_WOOL, Material.BLACKSTONE, Material.BLACKSTONE_SLAB, Material.BLACKSTONE_STAIRS,
        Material.BLACKSTONE_WALL, Material.BLAST_FURNACE, Material.BLUE_BANNER, Material.BLUE_BED,
        Material.BLUE_CANDLE, Material.BLUE_CANDLE_CAKE, Material.BLUE_CARPET, Material.BLUE_CONCRETE,
        Material.BLUE_CONCRETE_POWDER, Material.BLUE_GLAZED_TERRACOTTA, Material.BLUE_ICE, Material.BLUE_ORCHID,
        Material.BLUE_SHULKER_BOX, Material.BLUE_STAINED_GLASS, Material.BLUE_STAINED_GLASS_PANE, Material.BLUE_TERRACOTTA,
        Material.BLUE_WALL_BANNER, Material.BLUE_WOOL, Material.BONE_BLOCK, Material.BOOKSHELF,
        Material.BRAIN_CORAL, Material.BRAIN_CORAL_BLOCK, Material.BRAIN_CORAL_FAN, Material.BRAIN_CORAL_WALL_FAN,
        Material.BREWING_STAND, Material.BRICK_SLAB, Material.BRICK_STAIRS, Material.BRICK_WALL,
        Material.BRICKS, Material.BROWN_BANNER, Material.BROWN_BED, Material.BROWN_CANDLE,
        Material.BROWN_CANDLE_CAKE, Material.BROWN_CARPET, Material.BROWN_CONCRETE, Material.BROWN_CONCRETE_POWDER,
        Material.BROWN_GLAZED_TERRACOTTA, Material.BROWN_MUSHROOM, Material.BROWN_MUSHROOM_BLOCK, Material.BROWN_SHULKER_BOX,
        Material.BROWN_STAINED_GLASS, Material.BROWN_STAINED_GLASS_PANE, Material.BROWN_TERRACOTTA, Material.BROWN_WALL_BANNER,
        Material.BROWN_WOOL, Material.BUBBLE_COLUMN, Material.BUBBLE_CORAL, Material.BUBBLE_CORAL_BLOCK,
        Material.BUBBLE_CORAL_FAN, Material.BUBBLE_CORAL_WALL_FAN, Material.BUDDING_AMETHYST, Material.BUSH,
        Material.CACTUS, Material.CACTUS_FLOWER, Material.CAKE, Material.CALCITE,
        Material.CALIBRATED_SCULK_SENSOR, Material.CAMPFIRE, Material.CANDLE, Material.CANDLE_CAKE,
        Material.CARROTS, Material.CARTOGRAPHY_TABLE, Material.CARVED_PUMPKIN, Material.CAULDRON,
        Material.CAVE_AIR, Material.CAVE_VINES, Material.CAVE_VINES_PLANT, Material.CHAIN_COMMAND_BLOCK,
        Material.CHERRY_BUTTON, Material.CHERRY_DOOR, Material.CHERRY_FENCE, Material.CHERRY_FENCE_GATE,
        Material.CHERRY_HANGING_SIGN, Material.CHERRY_LEAVES, Material.CHERRY_LOG, Material.CHERRY_PLANKS,
        Material.CHERRY_PRESSURE_PLATE, Material.CHERRY_SAPLING, Material.CHERRY_SHELF, Material.CHERRY_SIGN,
        Material.CHERRY_SLAB, Material.CHERRY_STAIRS, Material.CHERRY_TRAPDOOR, Material.CHERRY_WALL_HANGING_SIGN,
        Material.CHERRY_WALL_SIGN, Material.CHERRY_WOOD, Material.CHEST, Material.CHIPPED_ANVIL,
        Material.CHISELED_BOOKSHELF, Material.CHISELED_COPPER, Material.CHISELED_DEEPSLATE, Material.CHISELED_NETHER_BRICKS,
        Material.CHISELED_POLISHED_BLACKSTONE, Material.CHISELED_QUARTZ_BLOCK, Material.CHISELED_RED_SANDSTONE, Material.CHISELED_RESIN_BRICKS,
        Material.CHISELED_SANDSTONE, Material.CHISELED_STONE_BRICKS, Material.CHISELED_TUFF, Material.CHISELED_TUFF_BRICKS,
        Material.CHORUS_FLOWER, Material.CHORUS_PLANT, Material.CLAY, Material.CLOSED_EYEBLOSSOM,
        Material.COAL_BLOCK, Material.COAL_ORE, Material.COARSE_DIRT, Material.COBBLED_DEEPSLATE,
        Material.COBBLED_DEEPSLATE_SLAB, Material.COBBLED_DEEPSLATE_STAIRS, Material.COBBLED_DEEPSLATE_WALL, Material.COBBLESTONE,
        Material.COBBLESTONE_SLAB, Material.COBBLESTONE_STAIRS, Material.COBBLESTONE_WALL, Material.COBWEB,
        Material.COCOA, Material.COMMAND_BLOCK, Material.COMPARATOR, Material.COMPOSTER,
        Material.CONDUIT, Material.COPPER_BARS, Material.COPPER_BLOCK, Material.COPPER_BULB,
        Material.COPPER_CHAIN, Material.COPPER_CHEST, Material.COPPER_DOOR, Material.COPPER_GOLEM_STATUE,
        Material.COPPER_GRATE, Material.COPPER_LANTERN, Material.COPPER_ORE, Material.COPPER_TORCH,
        Material.COPPER_TRAPDOOR, Material.COPPER_WALL_TORCH, Material.CORNFLOWER, Material.CRACKED_DEEPSLATE_BRICKS,
        Material.CRACKED_DEEPSLATE_TILES, Material.CRACKED_NETHER_BRICKS, Material.CRACKED_POLISHED_BLACKSTONE_BRICKS, Material.CRACKED_STONE_BRICKS,
        Material.CRAFTER, Material.CRAFTING_TABLE, Material.CREAKING_HEART, Material.CREEPER_HEAD,
        Material.CREEPER_WALL_HEAD, Material.CRIMSON_BUTTON, Material.CRIMSON_DOOR, Material.CRIMSON_FENCE,
        Material.CRIMSON_FENCE_GATE, Material.CRIMSON_FUNGUS, Material.CRIMSON_HANGING_SIGN, Material.CRIMSON_HYPHAE,
        Material.CRIMSON_NYLIUM, Material.CRIMSON_PLANKS, Material.CRIMSON_PRESSURE_PLATE, Material.CRIMSON_ROOTS,
        Material.CRIMSON_SHELF, Material.CRIMSON_SIGN, Material.CRIMSON_SLAB, Material.CRIMSON_STAIRS,
        Material.CRIMSON_STEM, Material.CRIMSON_TRAPDOOR, Material.CRIMSON_WALL_HANGING_SIGN, Material.CRIMSON_WALL_SIGN,
        Material.CRYING_OBSIDIAN, Material.CUT_COPPER, Material.CUT_COPPER_SLAB, Material.CUT_COPPER_STAIRS,
        Material.CUT_RED_SANDSTONE, Material.CUT_RED_SANDSTONE_SLAB, Material.CUT_SANDSTONE, Material.CUT_SANDSTONE_SLAB,
        Material.CYAN_BANNER, Material.CYAN_BED, Material.CYAN_CANDLE, Material.CYAN_CANDLE_CAKE,
        Material.CYAN_CARPET, Material.CYAN_CONCRETE, Material.CYAN_CONCRETE_POWDER, Material.CYAN_GLAZED_TERRACOTTA,
        Material.CYAN_SHULKER_BOX, Material.CYAN_STAINED_GLASS, Material.CYAN_STAINED_GLASS_PANE, Material.CYAN_TERRACOTTA,
        Material.CYAN_WALL_BANNER, Material.CYAN_WOOL, Material.DAMAGED_ANVIL, Material.DANDELION,
        Material.DARK_OAK_BUTTON, Material.DARK_OAK_DOOR, Material.DARK_OAK_FENCE, Material.DARK_OAK_FENCE_GATE,
        Material.DARK_OAK_HANGING_SIGN, Material.DARK_OAK_LEAVES, Material.DARK_OAK_LOG, Material.DARK_OAK_PLANKS,
        Material.DARK_OAK_PRESSURE_PLATE, Material.DARK_OAK_SAPLING, Material.DARK_OAK_SHELF, Material.DARK_OAK_SIGN,
        Material.DARK_OAK_SLAB, Material.DARK_OAK_STAIRS, Material.DARK_OAK_TRAPDOOR, Material.DARK_OAK_WALL_HANGING_SIGN,
        Material.DARK_OAK_WALL_SIGN, Material.DARK_OAK_WOOD, Material.DARK_PRISMARINE, Material.DARK_PRISMARINE_SLAB,
        Material.DARK_PRISMARINE_STAIRS, Material.DAYLIGHT_DETECTOR, Material.DEAD_BRAIN_CORAL, Material.DEAD_BRAIN_CORAL_BLOCK,
        Material.DEAD_BRAIN_CORAL_FAN, Material.DEAD_BRAIN_CORAL_WALL_FAN, Material.DEAD_BUBBLE_CORAL, Material.DEAD_BUBBLE_CORAL_BLOCK,
        Material.DEAD_BUBBLE_CORAL_FAN, Material.DEAD_BUBBLE_CORAL_WALL_FAN, Material.DEAD_BUSH, Material.DEAD_FIRE_CORAL,
        Material.DEAD_FIRE_CORAL_BLOCK, Material.DEAD_FIRE_CORAL_FAN, Material.DEAD_FIRE_CORAL_WALL_FAN, Material.DEAD_HORN_CORAL,
        Material.DEAD_HORN_CORAL_BLOCK, Material.DEAD_HORN_CORAL_FAN, Material.DEAD_HORN_CORAL_WALL_FAN, Material.DEAD_TUBE_CORAL,
        Material.DEAD_TUBE_CORAL_BLOCK, Material.DEAD_TUBE_CORAL_FAN, Material.DEAD_TUBE_CORAL_WALL_FAN, Material.DECORATED_POT,
        Material.DEEPSLATE, Material.DEEPSLATE_BRICK_SLAB, Material.DEEPSLATE_BRICK_STAIRS, Material.DEEPSLATE_BRICK_WALL,
        Material.DEEPSLATE_BRICKS, Material.DEEPSLATE_COAL_ORE, Material.DEEPSLATE_COPPER_ORE, Material.DEEPSLATE_DIAMOND_ORE,
        Material.DEEPSLATE_EMERALD_ORE, Material.DEEPSLATE_GOLD_ORE, Material.DEEPSLATE_IRON_ORE, Material.DEEPSLATE_LAPIS_ORE,
        Material.DEEPSLATE_REDSTONE_ORE, Material.DEEPSLATE_TILE_SLAB, Material.DEEPSLATE_TILE_STAIRS, Material.DEEPSLATE_TILE_WALL,
        Material.DEEPSLATE_TILES, Material.DETECTOR_RAIL, Material.DIAMOND_BLOCK, Material.DIAMOND_ORE,
        Material.DIORITE, Material.DIORITE_SLAB, Material.DIORITE_STAIRS, Material.DIORITE_WALL,
        Material.DIRT, Material.DIRT_PATH, Material.DISPENSER, Material.DRAGON_EGG,
        Material.DRAGON_HEAD, Material.DRAGON_WALL_HEAD, Material.DRIED_GHAST, Material.DRIED_KELP_BLOCK,
        Material.DRIPSTONE_BLOCK, Material.DROPPER, Material.EMERALD_BLOCK, Material.EMERALD_ORE,
        Material.ENCHANTING_TABLE, Material.END_GATEWAY, Material.END_PORTAL, Material.END_PORTAL_FRAME,
        Material.END_ROD, Material.END_STONE, Material.END_STONE_BRICK_SLAB, Material.END_STONE_BRICK_STAIRS,
        Material.END_STONE_BRICK_WALL, Material.END_STONE_BRICKS, Material.ENDER_CHEST, Material.EXPOSED_CHISELED_COPPER,
        Material.EXPOSED_COPPER, Material.EXPOSED_COPPER_BARS, Material.EXPOSED_COPPER_BULB, Material.EXPOSED_COPPER_CHAIN,
        Material.EXPOSED_COPPER_CHEST, Material.EXPOSED_COPPER_DOOR, Material.EXPOSED_COPPER_GOLEM_STATUE, Material.EXPOSED_COPPER_GRATE,
        Material.EXPOSED_COPPER_LANTERN, Material.EXPOSED_COPPER_TRAPDOOR, Material.EXPOSED_CUT_COPPER, Material.EXPOSED_CUT_COPPER_SLAB,
        Material.EXPOSED_CUT_COPPER_STAIRS, Material.EXPOSED_LIGHTNING_ROD, Material.FARMLAND, Material.FERN,
        Material.FIRE, Material.FIRE_CORAL, Material.FIRE_CORAL_BLOCK, Material.FIRE_CORAL_FAN,
        Material.FIRE_CORAL_WALL_FAN, Material.FIREFLY_BUSH, Material.FLETCHING_TABLE, Material.FLOWER_POT,
        Material.FLOWERING_AZALEA, Material.FLOWERING_AZALEA_LEAVES, Material.FROGSPAWN, Material.FROSTED_ICE,
        Material.FURNACE, Material.GILDED_BLACKSTONE, Material.GLASS, Material.GLASS_PANE,
        Material.GLOW_LICHEN, Material.GLOWSTONE, Material.GOLD_BLOCK, Material.GOLD_ORE,
        Material.GRANITE, Material.GRANITE_SLAB, Material.GRANITE_STAIRS, Material.GRANITE_WALL,
        Material.GRASS_BLOCK, Material.GRAVEL, Material.GRAY_BANNER, Material.GRAY_BED,
        Material.GRAY_CANDLE, Material.GRAY_CANDLE_CAKE, Material.GRAY_CARPET, Material.GRAY_CONCRETE,
        Material.GRAY_CONCRETE_POWDER, Material.GRAY_GLAZED_TERRACOTTA, Material.GRAY_SHULKER_BOX, Material.GRAY_STAINED_GLASS,
        Material.GRAY_STAINED_GLASS_PANE, Material.GRAY_TERRACOTTA, Material.GRAY_WALL_BANNER, Material.GRAY_WOOL,
        Material.GREEN_BANNER, Material.GREEN_BED, Material.GREEN_CANDLE, Material.GREEN_CANDLE_CAKE,
        Material.GREEN_CARPET, Material.GREEN_CONCRETE, Material.GREEN_CONCRETE_POWDER, Material.GREEN_GLAZED_TERRACOTTA,
        Material.GREEN_SHULKER_BOX, Material.GREEN_STAINED_GLASS, Material.GREEN_STAINED_GLASS_PANE, Material.GREEN_TERRACOTTA,
        Material.GREEN_WALL_BANNER, Material.GREEN_WOOL, Material.GRINDSTONE, Material.HANGING_ROOTS,
        Material.HAY_BLOCK, Material.HEAVY_CORE, Material.HEAVY_WEIGHTED_PRESSURE_PLATE, Material.HONEY_BLOCK,
        Material.HONEYCOMB_BLOCK, Material.HOPPER, Material.HORN_CORAL, Material.HORN_CORAL_BLOCK,
        Material.HORN_CORAL_FAN, Material.HORN_CORAL_WALL_FAN, Material.ICE, Material.INFESTED_CHISELED_STONE_BRICKS,
        Material.INFESTED_COBBLESTONE, Material.INFESTED_CRACKED_STONE_BRICKS, Material.INFESTED_DEEPSLATE, Material.INFESTED_MOSSY_STONE_BRICKS,
        Material.INFESTED_STONE, Material.INFESTED_STONE_BRICKS, Material.IRON_BARS, Material.IRON_BLOCK,
        Material.IRON_CHAIN, Material.IRON_DOOR, Material.IRON_ORE, Material.IRON_TRAPDOOR,
        Material.JACK_O_LANTERN, Material.JIGSAW, Material.JUKEBOX, Material.JUNGLE_BUTTON,
        Material.JUNGLE_DOOR, Material.JUNGLE_FENCE, Material.JUNGLE_FENCE_GATE, Material.JUNGLE_HANGING_SIGN,
        Material.JUNGLE_LEAVES, Material.JUNGLE_LOG, Material.JUNGLE_PLANKS, Material.JUNGLE_PRESSURE_PLATE,
        Material.JUNGLE_SAPLING, Material.JUNGLE_SHELF, Material.JUNGLE_SIGN, Material.JUNGLE_SLAB,
        Material.JUNGLE_STAIRS, Material.JUNGLE_TRAPDOOR, Material.JUNGLE_WALL_HANGING_SIGN, Material.JUNGLE_WALL_SIGN,
        Material.JUNGLE_WOOD, Material.KELP, Material.KELP_PLANT, Material.LADDER,
        Material.LANTERN, Material.LAPIS_BLOCK, Material.LAPIS_ORE, Material.LARGE_AMETHYST_BUD,
        Material.LARGE_FERN, Material.LAVA, Material.LAVA_CAULDRON, Material.LEAF_LITTER,
        Material.LECTERN, Material.LEVER, Material.LIGHT, Material.LIGHT_BLUE_BANNER,
        Material.LIGHT_BLUE_BED, Material.LIGHT_BLUE_CANDLE, Material.LIGHT_BLUE_CANDLE_CAKE, Material.LIGHT_BLUE_CARPET,
        Material.LIGHT_BLUE_CONCRETE, Material.LIGHT_BLUE_CONCRETE_POWDER, Material.LIGHT_BLUE_GLAZED_TERRACOTTA, Material.LIGHT_BLUE_SHULKER_BOX,
        Material.LIGHT_BLUE_STAINED_GLASS, Material.LIGHT_BLUE_STAINED_GLASS_PANE, Material.LIGHT_BLUE_TERRACOTTA, Material.LIGHT_BLUE_WALL_BANNER,
        Material.LIGHT_BLUE_WOOL, Material.LIGHT_GRAY_BANNER, Material.LIGHT_GRAY_BED, Material.LIGHT_GRAY_CANDLE,
        Material.LIGHT_GRAY_CANDLE_CAKE, Material.LIGHT_GRAY_CARPET, Material.LIGHT_GRAY_CONCRETE, Material.LIGHT_GRAY_CONCRETE_POWDER,
        Material.LIGHT_GRAY_GLAZED_TERRACOTTA, Material.LIGHT_GRAY_SHULKER_BOX, Material.LIGHT_GRAY_STAINED_GLASS, Material.LIGHT_GRAY_STAINED_GLASS_PANE,
        Material.LIGHT_GRAY_TERRACOTTA, Material.LIGHT_GRAY_WALL_BANNER, Material.LIGHT_GRAY_WOOL, Material.LIGHT_WEIGHTED_PRESSURE_PLATE,
        Material.LIGHTNING_ROD, Material.LILAC, Material.LILY_OF_THE_VALLEY, Material.LILY_PAD,
        Material.LIME_BANNER, Material.LIME_BED, Material.LIME_CANDLE, Material.LIME_CANDLE_CAKE,
        Material.LIME_CARPET, Material.LIME_CONCRETE, Material.LIME_CONCRETE_POWDER, Material.LIME_GLAZED_TERRACOTTA,
        Material.LIME_SHULKER_BOX, Material.LIME_STAINED_GLASS, Material.LIME_STAINED_GLASS_PANE, Material.LIME_TERRACOTTA,
        Material.LIME_WALL_BANNER, Material.LIME_WOOL, Material.LODESTONE, Material.LOOM,
        Material.MAGENTA_BANNER, Material.MAGENTA_BED, Material.MAGENTA_CANDLE, Material.MAGENTA_CANDLE_CAKE,
        Material.MAGENTA_CARPET, Material.MAGENTA_CONCRETE, Material.MAGENTA_CONCRETE_POWDER, Material.MAGENTA_GLAZED_TERRACOTTA,
        Material.MAGENTA_SHULKER_BOX, Material.MAGENTA_STAINED_GLASS, Material.MAGENTA_STAINED_GLASS_PANE, Material.MAGENTA_TERRACOTTA,
        Material.MAGENTA_WALL_BANNER, Material.MAGENTA_WOOL, Material.MAGMA_BLOCK, Material.MANGROVE_BUTTON,
        Material.MANGROVE_DOOR, Material.MANGROVE_FENCE, Material.MANGROVE_FENCE_GATE, Material.MANGROVE_HANGING_SIGN,
        Material.MANGROVE_LEAVES, Material.MANGROVE_LOG, Material.MANGROVE_PLANKS, Material.MANGROVE_PRESSURE_PLATE,
        Material.MANGROVE_PROPAGULE, Material.MANGROVE_ROOTS, Material.MANGROVE_SHELF, Material.MANGROVE_SIGN,
        Material.MANGROVE_SLAB, Material.MANGROVE_STAIRS, Material.MANGROVE_TRAPDOOR, Material.MANGROVE_WALL_HANGING_SIGN,
        Material.MANGROVE_WALL_SIGN, Material.MANGROVE_WOOD, Material.MEDIUM_AMETHYST_BUD, Material.MELON,
        Material.MELON_STEM, Material.MOSS_BLOCK, Material.MOSS_CARPET, Material.MOSSY_COBBLESTONE,
        Material.MOSSY_COBBLESTONE_SLAB, Material.MOSSY_COBBLESTONE_STAIRS, Material.MOSSY_COBBLESTONE_WALL, Material.MOSSY_STONE_BRICK_SLAB,
        Material.MOSSY_STONE_BRICK_STAIRS, Material.MOSSY_STONE_BRICK_WALL, Material.MOSSY_STONE_BRICKS, Material.MOVING_PISTON,
        Material.MUD, Material.MUD_BRICK_SLAB, Material.MUD_BRICK_STAIRS, Material.MUD_BRICK_WALL,
        Material.MUD_BRICKS, Material.MUDDY_MANGROVE_ROOTS, Material.MUSHROOM_STEM, Material.MYCELIUM,
        Material.NETHER_BRICK_FENCE, Material.NETHER_BRICK_SLAB, Material.NETHER_BRICK_STAIRS, Material.NETHER_BRICK_WALL,
        Material.NETHER_BRICKS, Material.NETHER_GOLD_ORE, Material.NETHER_PORTAL, Material.NETHER_QUARTZ_ORE,
        Material.NETHER_SPROUTS, Material.NETHER_WART, Material.NETHER_WART_BLOCK, Material.NETHERITE_BLOCK,
        Material.NETHERRACK, Material.NOTE_BLOCK, Material.OAK_BUTTON, Material.OAK_DOOR,
        Material.OAK_FENCE, Material.OAK_FENCE_GATE, Material.OAK_HANGING_SIGN, Material.OAK_LEAVES,
        Material.OAK_LOG, Material.OAK_PLANKS, Material.OAK_PRESSURE_PLATE, Material.OAK_SAPLING,
        Material.OAK_SHELF, Material.OAK_SIGN, Material.OAK_SLAB, Material.OAK_STAIRS,
        Material.OAK_TRAPDOOR, Material.OAK_WALL_HANGING_SIGN, Material.OAK_WALL_SIGN, Material.OAK_WOOD,
        Material.OBSERVER, Material.OBSIDIAN, Material.OCHRE_FROGLIGHT, Material.OPEN_EYEBLOSSOM,
        Material.ORANGE_BANNER, Material.ORANGE_BED, Material.ORANGE_CANDLE, Material.ORANGE_CANDLE_CAKE,
        Material.ORANGE_CARPET, Material.ORANGE_CONCRETE, Material.ORANGE_CONCRETE_POWDER, Material.ORANGE_GLAZED_TERRACOTTA,
        Material.ORANGE_SHULKER_BOX, Material.ORANGE_STAINED_GLASS, Material.ORANGE_STAINED_GLASS_PANE, Material.ORANGE_TERRACOTTA,
        Material.ORANGE_TULIP, Material.ORANGE_WALL_BANNER, Material.ORANGE_WOOL, Material.OXEYE_DAISY,
        Material.OXIDIZED_CHISELED_COPPER, Material.OXIDIZED_COPPER, Material.OXIDIZED_COPPER_BARS, Material.OXIDIZED_COPPER_BULB,
        Material.OXIDIZED_COPPER_CHAIN, Material.OXIDIZED_COPPER_CHEST, Material.OXIDIZED_COPPER_DOOR, Material.OXIDIZED_COPPER_GOLEM_STATUE,
        Material.OXIDIZED_COPPER_GRATE, Material.OXIDIZED_COPPER_LANTERN, Material.OXIDIZED_COPPER_TRAPDOOR, Material.OXIDIZED_CUT_COPPER,
        Material.OXIDIZED_CUT_COPPER_SLAB, Material.OXIDIZED_CUT_COPPER_STAIRS, Material.OXIDIZED_LIGHTNING_ROD, Material.PACKED_ICE,
        Material.PACKED_MUD, Material.PALE_HANGING_MOSS, Material.PALE_MOSS_BLOCK, Material.PALE_MOSS_CARPET,
        Material.PALE_OAK_BUTTON, Material.PALE_OAK_DOOR, Material.PALE_OAK_FENCE, Material.PALE_OAK_FENCE_GATE,
        Material.PALE_OAK_HANGING_SIGN, Material.PALE_OAK_LEAVES, Material.PALE_OAK_LOG, Material.PALE_OAK_PLANKS,
        Material.PALE_OAK_PRESSURE_PLATE, Material.PALE_OAK_SAPLING, Material.PALE_OAK_SHELF, Material.PALE_OAK_SIGN,
        Material.PALE_OAK_SLAB, Material.PALE_OAK_STAIRS, Material.PALE_OAK_TRAPDOOR, Material.PALE_OAK_WALL_HANGING_SIGN,
        Material.PALE_OAK_WALL_SIGN, Material.PALE_OAK_WOOD, Material.PEARLESCENT_FROGLIGHT, Material.PEONY,
        Material.PETRIFIED_OAK_SLAB, Material.PIGLIN_HEAD, Material.PIGLIN_WALL_HEAD, Material.PINK_BANNER,
        Material.PINK_BED, Material.PINK_CANDLE, Material.PINK_CANDLE_CAKE, Material.PINK_CARPET,
        Material.PINK_CONCRETE, Material.PINK_CONCRETE_POWDER, Material.PINK_GLAZED_TERRACOTTA, Material.PINK_PETALS,
        Material.PINK_SHULKER_BOX, Material.PINK_STAINED_GLASS, Material.PINK_STAINED_GLASS_PANE, Material.PINK_TERRACOTTA,
        Material.PINK_TULIP, Material.PINK_WALL_BANNER, Material.PINK_WOOL, Material.PISTON,
        Material.PISTON_HEAD, Material.PITCHER_CROP, Material.PITCHER_PLANT, Material.PLAYER_HEAD,
        Material.PLAYER_WALL_HEAD, Material.PODZOL, Material.POINTED_DRIPSTONE, Material.POLISHED_ANDESITE,
        Material.POLISHED_ANDESITE_SLAB, Material.POLISHED_ANDESITE_STAIRS, Material.POLISHED_BASALT, Material.POLISHED_BLACKSTONE,
        Material.POLISHED_BLACKSTONE_BRICK_SLAB, Material.POLISHED_BLACKSTONE_BRICK_STAIRS, Material.POLISHED_BLACKSTONE_BRICK_WALL, Material.POLISHED_BLACKSTONE_BRICKS,
        Material.POLISHED_BLACKSTONE_BUTTON, Material.POLISHED_BLACKSTONE_PRESSURE_PLATE, Material.POLISHED_BLACKSTONE_SLAB, Material.POLISHED_BLACKSTONE_STAIRS,
        Material.POLISHED_BLACKSTONE_WALL, Material.POLISHED_DEEPSLATE, Material.POLISHED_DEEPSLATE_SLAB, Material.POLISHED_DEEPSLATE_STAIRS,
        Material.POLISHED_DEEPSLATE_WALL, Material.POLISHED_DIORITE, Material.POLISHED_DIORITE_SLAB, Material.POLISHED_DIORITE_STAIRS,
        Material.POLISHED_GRANITE, Material.POLISHED_GRANITE_SLAB, Material.POLISHED_GRANITE_STAIRS, Material.POLISHED_TUFF,
        Material.POLISHED_TUFF_SLAB, Material.POLISHED_TUFF_STAIRS, Material.POLISHED_TUFF_WALL, Material.POPPY,
        Material.POTATOES, Material.POTTED_ACACIA_SAPLING, Material.POTTED_ALLIUM, Material.POTTED_AZALEA_BUSH,
        Material.POTTED_AZURE_BLUET, Material.POTTED_BAMBOO, Material.POTTED_BIRCH_SAPLING, Material.POTTED_BLUE_ORCHID,
        Material.POTTED_BROWN_MUSHROOM, Material.POTTED_CACTUS, Material.POTTED_CHERRY_SAPLING, Material.POTTED_CLOSED_EYEBLOSSOM,
        Material.POTTED_CORNFLOWER, Material.POTTED_CRIMSON_FUNGUS, Material.POTTED_CRIMSON_ROOTS, Material.POTTED_DANDELION,
        Material.POTTED_DARK_OAK_SAPLING, Material.POTTED_DEAD_BUSH, Material.POTTED_FERN, Material.POTTED_FLOWERING_AZALEA_BUSH,
        Material.POTTED_JUNGLE_SAPLING, Material.POTTED_LILY_OF_THE_VALLEY, Material.POTTED_MANGROVE_PROPAGULE, Material.POTTED_OAK_SAPLING,
        Material.POTTED_OPEN_EYEBLOSSOM, Material.POTTED_ORANGE_TULIP, Material.POTTED_OXEYE_DAISY, Material.POTTED_PALE_OAK_SAPLING,
        Material.POTTED_PINK_TULIP, Material.POTTED_POPPY, Material.POTTED_RED_MUSHROOM, Material.POTTED_RED_TULIP,
        Material.POTTED_SPRUCE_SAPLING, Material.POTTED_TORCHFLOWER, Material.POTTED_WARPED_FUNGUS, Material.POTTED_WARPED_ROOTS,
        Material.POTTED_WHITE_TULIP, Material.POTTED_WITHER_ROSE, Material.POWDER_SNOW, Material.POWDER_SNOW_CAULDRON,
        Material.POWERED_RAIL, Material.PRISMARINE, Material.PRISMARINE_BRICK_SLAB, Material.PRISMARINE_BRICK_STAIRS,
        Material.PRISMARINE_BRICKS, Material.PRISMARINE_SLAB, Material.PRISMARINE_STAIRS, Material.PRISMARINE_WALL,
        Material.PUMPKIN, Material.PUMPKIN_STEM, Material.PURPLE_BANNER, Material.PURPLE_BED,
        Material.PURPLE_CANDLE, Material.PURPLE_CANDLE_CAKE, Material.PURPLE_CARPET, Material.PURPLE_CONCRETE,
        Material.PURPLE_CONCRETE_POWDER, Material.PURPLE_GLAZED_TERRACOTTA, Material.PURPLE_SHULKER_BOX, Material.PURPLE_STAINED_GLASS,
        Material.PURPLE_STAINED_GLASS_PANE, Material.PURPLE_TERRACOTTA, Material.PURPLE_WALL_BANNER, Material.PURPLE_WOOL,
        Material.PURPUR_BLOCK, Material.PURPUR_PILLAR, Material.PURPUR_SLAB, Material.PURPUR_STAIRS,
        Material.QUARTZ_BLOCK, Material.QUARTZ_BRICKS, Material.QUARTZ_PILLAR, Material.QUARTZ_SLAB,
        Material.QUARTZ_STAIRS, Material.RAIL, Material.RAW_COPPER_BLOCK, Material.RAW_GOLD_BLOCK,
        Material.RAW_IRON_BLOCK, Material.RED_BANNER, Material.RED_BED, Material.RED_CANDLE,
        Material.RED_CANDLE_CAKE, Material.RED_CARPET, Material.RED_CONCRETE, Material.RED_CONCRETE_POWDER,
        Material.RED_GLAZED_TERRACOTTA, Material.RED_MUSHROOM, Material.RED_MUSHROOM_BLOCK, Material.RED_NETHER_BRICK_SLAB,
        Material.RED_NETHER_BRICK_STAIRS, Material.RED_NETHER_BRICK_WALL, Material.RED_NETHER_BRICKS, Material.RED_SAND,
        Material.RED_SANDSTONE, Material.RED_SANDSTONE_SLAB, Material.RED_SANDSTONE_STAIRS, Material.RED_SANDSTONE_WALL,
        Material.RED_SHULKER_BOX, Material.RED_STAINED_GLASS, Material.RED_STAINED_GLASS_PANE, Material.RED_TERRACOTTA,
        Material.RED_TULIP, Material.RED_WALL_BANNER, Material.RED_WOOL, Material.REDSTONE_BLOCK,
        Material.REDSTONE_LAMP, Material.REDSTONE_ORE, Material.REDSTONE_TORCH, Material.REDSTONE_WALL_TORCH,
        Material.REDSTONE_WIRE, Material.REINFORCED_DEEPSLATE, Material.REPEATER, Material.REPEATING_COMMAND_BLOCK,
        Material.RESIN_BLOCK, Material.RESIN_BRICK_SLAB, Material.RESIN_BRICK_STAIRS, Material.RESIN_BRICK_WALL,
        Material.RESIN_BRICKS, Material.RESIN_CLUMP, Material.RESPAWN_ANCHOR, Material.ROOTED_DIRT,
        Material.ROSE_BUSH, Material.SAND, Material.SANDSTONE, Material.SANDSTONE_SLAB,
        Material.SANDSTONE_STAIRS, Material.SANDSTONE_WALL, Material.SCAFFOLDING, Material.SCULK,
        Material.SCULK_CATALYST, Material.SCULK_SENSOR, Material.SCULK_SHRIEKER, Material.SCULK_VEIN,
        Material.SEA_LANTERN, Material.SEA_PICKLE, Material.SEAGRASS, Material.SHORT_DRY_GRASS,
        Material.SHORT_GRASS, Material.SHROOMLIGHT, Material.SHULKER_BOX, Material.SKELETON_SKULL,
        Material.SKELETON_WALL_SKULL, Material.SLIME_BLOCK, Material.SMALL_AMETHYST_BUD, Material.SMALL_DRIPLEAF,
        Material.SMITHING_TABLE, Material.SMOKER, Material.SMOOTH_BASALT, Material.SMOOTH_QUARTZ,
        Material.SMOOTH_QUARTZ_SLAB, Material.SMOOTH_QUARTZ_STAIRS, Material.SMOOTH_RED_SANDSTONE, Material.SMOOTH_RED_SANDSTONE_SLAB,
        Material.SMOOTH_RED_SANDSTONE_STAIRS, Material.SMOOTH_SANDSTONE, Material.SMOOTH_SANDSTONE_SLAB, Material.SMOOTH_SANDSTONE_STAIRS,
        Material.SMOOTH_STONE, Material.SMOOTH_STONE_SLAB, Material.SNIFFER_EGG, Material.SNOW,
        Material.SNOW_BLOCK, Material.SOUL_CAMPFIRE, Material.SOUL_FIRE, Material.SOUL_LANTERN,
        Material.SOUL_SAND, Material.SOUL_SOIL, Material.SOUL_TORCH, Material.SOUL_WALL_TORCH,
        Material.SPAWNER, Material.SPONGE, Material.SPORE_BLOSSOM, Material.SPRUCE_BUTTON,
        Material.SPRUCE_DOOR, Material.SPRUCE_FENCE, Material.SPRUCE_FENCE_GATE, Material.SPRUCE_HANGING_SIGN,
        Material.SPRUCE_LEAVES, Material.SPRUCE_LOG, Material.SPRUCE_PLANKS, Material.SPRUCE_PRESSURE_PLATE,
        Material.SPRUCE_SAPLING, Material.SPRUCE_SHELF, Material.SPRUCE_SIGN, Material.SPRUCE_SLAB,
        Material.SPRUCE_STAIRS, Material.SPRUCE_TRAPDOOR, Material.SPRUCE_WALL_HANGING_SIGN, Material.SPRUCE_WALL_SIGN,
        Material.SPRUCE_WOOD, Material.STICKY_PISTON, Material.STONE, Material.STONE_BRICK_SLAB,
        Material.STONE_BRICK_STAIRS, Material.STONE_BRICK_WALL, Material.STONE_BRICKS, Material.STONE_BUTTON,
        Material.STONE_PRESSURE_PLATE, Material.STONE_SLAB, Material.STONE_STAIRS, Material.STONECUTTER,
        Material.STRIPPED_ACACIA_LOG, Material.STRIPPED_ACACIA_WOOD, Material.STRIPPED_BAMBOO_BLOCK, Material.STRIPPED_BIRCH_LOG,
        Material.STRIPPED_BIRCH_WOOD, Material.STRIPPED_CHERRY_LOG, Material.STRIPPED_CHERRY_WOOD, Material.STRIPPED_CRIMSON_HYPHAE,
        Material.STRIPPED_CRIMSON_STEM, Material.STRIPPED_DARK_OAK_LOG, Material.STRIPPED_DARK_OAK_WOOD, Material.STRIPPED_JUNGLE_LOG,
        Material.STRIPPED_JUNGLE_WOOD, Material.STRIPPED_MANGROVE_LOG, Material.STRIPPED_MANGROVE_WOOD, Material.STRIPPED_OAK_LOG,
        Material.STRIPPED_OAK_WOOD, Material.STRIPPED_PALE_OAK_LOG, Material.STRIPPED_PALE_OAK_WOOD, Material.STRIPPED_SPRUCE_LOG,
        Material.STRIPPED_SPRUCE_WOOD, Material.STRIPPED_WARPED_HYPHAE, Material.STRIPPED_WARPED_STEM, Material.STRUCTURE_BLOCK,
        Material.STRUCTURE_VOID, Material.SUGAR_CANE, Material.SUNFLOWER, Material.SUSPICIOUS_GRAVEL,
        Material.SUSPICIOUS_SAND, Material.SWEET_BERRY_BUSH, Material.TALL_DRY_GRASS, Material.TALL_GRASS,
        Material.TALL_SEAGRASS, Material.TARGET, Material.TERRACOTTA, Material.TEST_BLOCK,
        Material.TEST_INSTANCE_BLOCK, Material.TINTED_GLASS, Material.TNT, Material.TORCH,
        Material.TORCHFLOWER, Material.TORCHFLOWER_CROP, Material.TRAPPED_CHEST, Material.TRIAL_SPAWNER,
        Material.TRIPWIRE, Material.TRIPWIRE_HOOK, Material.TUBE_CORAL, Material.TUBE_CORAL_BLOCK,
        Material.TUBE_CORAL_FAN, Material.TUBE_CORAL_WALL_FAN, Material.TUFF, Material.TUFF_BRICK_SLAB,
        Material.TUFF_BRICK_STAIRS, Material.TUFF_BRICK_WALL, Material.TUFF_BRICKS, Material.TUFF_SLAB,
        Material.TUFF_STAIRS, Material.TUFF_WALL, Material.TURTLE_EGG, Material.TWISTING_VINES,
        Material.TWISTING_VINES_PLANT, Material.VAULT, Material.VERDANT_FROGLIGHT, Material.VINE,
        Material.VOID_AIR, Material.WALL_TORCH, Material.WARPED_BUTTON, Material.WARPED_DOOR,
        Material.WARPED_FENCE, Material.WARPED_FENCE_GATE, Material.WARPED_FUNGUS, Material.WARPED_HANGING_SIGN,
        Material.WARPED_HYPHAE, Material.WARPED_NYLIUM, Material.WARPED_PLANKS, Material.WARPED_PRESSURE_PLATE,
        Material.WARPED_ROOTS, Material.WARPED_SHELF, Material.WARPED_SIGN, Material.WARPED_SLAB,
        Material.WARPED_STAIRS, Material.WARPED_STEM, Material.WARPED_TRAPDOOR, Material.WARPED_WALL_HANGING_SIGN,
        Material.WARPED_WALL_SIGN, Material.WARPED_WART_BLOCK, Material.WATER, Material.WATER_CAULDRON,
        Material.WAXED_CHISELED_COPPER, Material.WAXED_COPPER_BARS, Material.WAXED_COPPER_BLOCK, Material.WAXED_COPPER_BULB,
        Material.WAXED_COPPER_CHAIN, Material.WAXED_COPPER_CHEST, Material.WAXED_COPPER_DOOR, Material.WAXED_COPPER_GOLEM_STATUE,
        Material.WAXED_COPPER_GRATE, Material.WAXED_COPPER_LANTERN, Material.WAXED_COPPER_TRAPDOOR, Material.WAXED_CUT_COPPER,
        Material.WAXED_CUT_COPPER_SLAB, Material.WAXED_CUT_COPPER_STAIRS, Material.WAXED_EXPOSED_CHISELED_COPPER, Material.WAXED_EXPOSED_COPPER,
        Material.WAXED_EXPOSED_COPPER_BARS, Material.WAXED_EXPOSED_COPPER_BULB, Material.WAXED_EXPOSED_COPPER_CHAIN, Material.WAXED_EXPOSED_COPPER_CHEST,
        Material.WAXED_EXPOSED_COPPER_DOOR, Material.WAXED_EXPOSED_COPPER_GOLEM_STATUE, Material.WAXED_EXPOSED_COPPER_GRATE, Material.WAXED_EXPOSED_COPPER_LANTERN,
        Material.WAXED_EXPOSED_COPPER_TRAPDOOR, Material.WAXED_EXPOSED_CUT_COPPER, Material.WAXED_EXPOSED_CUT_COPPER_SLAB, Material.WAXED_EXPOSED_CUT_COPPER_STAIRS,
        Material.WAXED_EXPOSED_LIGHTNING_ROD, Material.WAXED_LIGHTNING_ROD, Material.WAXED_OXIDIZED_CHISELED_COPPER, Material.WAXED_OXIDIZED_COPPER,
        Material.WAXED_OXIDIZED_COPPER_BARS, Material.WAXED_OXIDIZED_COPPER_BULB, Material.WAXED_OXIDIZED_COPPER_CHAIN, Material.WAXED_OXIDIZED_COPPER_CHEST,
        Material.WAXED_OXIDIZED_COPPER_DOOR, Material.WAXED_OXIDIZED_COPPER_GOLEM_STATUE, Material.WAXED_OXIDIZED_COPPER_GRATE, Material.WAXED_OXIDIZED_COPPER_LANTERN,
        Material.WAXED_OXIDIZED_COPPER_TRAPDOOR, Material.WAXED_OXIDIZED_CUT_COPPER, Material.WAXED_OXIDIZED_CUT_COPPER_SLAB, Material.WAXED_OXIDIZED_CUT_COPPER_STAIRS,
        Material.WAXED_OXIDIZED_LIGHTNING_ROD, Material.WAXED_WEATHERED_CHISELED_COPPER, Material.WAXED_WEATHERED_COPPER, Material.WAXED_WEATHERED_COPPER_BARS,
        Material.WAXED_WEATHERED_COPPER_BULB, Material.WAXED_WEATHERED_COPPER_CHAIN, Material.WAXED_WEATHERED_COPPER_CHEST, Material.WAXED_WEATHERED_COPPER_DOOR,
        Material.WAXED_WEATHERED_COPPER_GOLEM_STATUE, Material.WAXED_WEATHERED_COPPER_GRATE, Material.WAXED_WEATHERED_COPPER_LANTERN, Material.WAXED_WEATHERED_COPPER_TRAPDOOR,
        Material.WAXED_WEATHERED_CUT_COPPER, Material.WAXED_WEATHERED_CUT_COPPER_SLAB, Material.WAXED_WEATHERED_CUT_COPPER_STAIRS, Material.WAXED_WEATHERED_LIGHTNING_ROD,
        Material.WEATHERED_CHISELED_COPPER, Material.WEATHERED_COPPER, Material.WEATHERED_COPPER_BARS, Material.WEATHERED_COPPER_BULB,
        Material.WEATHERED_COPPER_CHAIN, Material.WEATHERED_COPPER_CHEST, Material.WEATHERED_COPPER_DOOR, Material.WEATHERED_COPPER_GOLEM_STATUE,
        Material.WEATHERED_COPPER_GRATE, Material.WEATHERED_COPPER_LANTERN, Material.WEATHERED_COPPER_TRAPDOOR, Material.WEATHERED_CUT_COPPER,
        Material.WEATHERED_CUT_COPPER_SLAB, Material.WEATHERED_CUT_COPPER_STAIRS, Material.WEATHERED_LIGHTNING_ROD, Material.WEEPING_VINES,
        Material.WEEPING_VINES_PLANT, Material.WET_SPONGE, Material.WHEAT, Material.WHITE_BANNER,
        Material.WHITE_BED, Material.WHITE_CANDLE, Material.WHITE_CANDLE_CAKE, Material.WHITE_CARPET,
        Material.WHITE_CONCRETE, Material.WHITE_CONCRETE_POWDER, Material.WHITE_GLAZED_TERRACOTTA, Material.WHITE_SHULKER_BOX,
        Material.WHITE_STAINED_GLASS, Material.WHITE_STAINED_GLASS_PANE, Material.WHITE_TERRACOTTA, Material.WHITE_TULIP,
        Material.WHITE_WALL_BANNER, Material.WHITE_WOOL, Material.WILDFLOWERS, Material.WITHER_ROSE,
        Material.WITHER_SKELETON_SKULL, Material.WITHER_SKELETON_WALL_SKULL, Material.YELLOW_BANNER, Material.YELLOW_BED,
        Material.YELLOW_CANDLE, Material.YELLOW_CANDLE_CAKE, Material.YELLOW_CARPET, Material.YELLOW_CONCRETE,
        Material.YELLOW_CONCRETE_POWDER, Material.YELLOW_GLAZED_TERRACOTTA, Material.YELLOW_SHULKER_BOX, Material.YELLOW_STAINED_GLASS,
        Material.YELLOW_STAINED_GLASS_PANE, Material.YELLOW_TERRACOTTA, Material.YELLOW_WALL_BANNER, Material.YELLOW_WOOL,
        Material.ZOMBIE_HEAD, Material.ZOMBIE_WALL_HEAD,
    };
    /** Material.ordinal → blockIndex（类初始化时由 {@link #MATERIALS} 反建；-1 = 不在注册表）。 */
    private static final short[] ORD_TO_BLOCK = buildOrdToBlock();

    // ------------------------------------------------------------------
    //  G3（真实 bug 修复，append-only）：**方块物品别名**。
    //
    //  为什么需要：BlockItem 的 item 注册名不一定等于它放置出的 block 注册名，例如
    //  item minecraft:redstone（红石粉）放置得到 minecraft:redstone_wire。旧实现
    //  只有 "Material.ordinal → blocks.json 的 block 名" 一张表，Material.REDSTONE
    //  不是 block material（无对应 block 条目）→ blockIndexOf 返回 -1 →
    //  InventoryBridge.placeHeldBlock 把红石粉判成"非方块不可放置"。
    //
    //  权威来源（铁律第四条）：reference/mcdata/item_block_alias.json，由 NMS 探针
    //  tools/codegen/lootgen/probe/ItemBlockAliasProbe.java 遍历
    //  BuiltInRegistries.ITEM 的 instanceof BlockItem 导出（Paper 1.21.11）。
    //  只记录 itemName != blockName 的条目；同名条目不需要别名。
    //
    //  影响面（诚实声明）：blockIndexOf 在"直接映射不存在"时才回退别名表 ——
    //  既有 block material 的返回值逐项不变；只是 14 个 BlockItem 物品材料
    //  （REDSTONE/STRING/WHEAT_SEEDS/...) 从 -1 变成其真实方块索引。
    //  这也会让 Material.isBlock() 对这 14 项返回 true（Bukkit 语义偏差，但
    //  与"它们确实是可放置方块物品"的 vanilla 事实一致）。
    // ------------------------------------------------------------------
    /** 别名表 item 名（Material 枚举名）。 */
    private static final String[] ITEM_ALIAS_NAMES = {
        "BEETROOT_SEEDS", "CARROT", "COCOA_BEANS", "GLOW_BERRIES",
        "MELON_SEEDS", "PITCHER_POD", "POTATO", "POWDER_SNOW_BUCKET",
        "PUMPKIN_SEEDS", "REDSTONE", "STRING", "SWEET_BERRIES",
        "TORCHFLOWER_SEEDS", "WHEAT_SEEDS",
    };
    /** 别名表 Material（与 ITEM_ALIAS_NAMES 一一对应）。 */
    private static final Material[] ITEM_ALIAS_MATERIALS = {
        Material.BEETROOT_SEEDS, Material.CARROT, Material.COCOA_BEANS, Material.GLOW_BERRIES,
        Material.MELON_SEEDS, Material.PITCHER_POD, Material.POTATO, Material.POWDER_SNOW_BUCKET,
        Material.PUMPKIN_SEEDS, Material.REDSTONE, Material.STRING, Material.SWEET_BERRIES,
        Material.TORCHFLOWER_SEEDS, Material.WHEAT_SEEDS,
    };
    /** 别名表目标 blockIndex（与 ITEM_ALIAS_MATERIALS 一一对应，blocks.json name 序）。 */
    private static final short[] ITEM_ALIAS_BLOCKS = {
        61, 160, 216, 165,
        596, 729, 764, 802,
        813, 872, 1008, 993,
        1005, 1130,
    };
    /** Material.ordinal → 别名 blockIndex（-1 = 无别名）；类初始化时反建，O(1)。 */
    private static final short[] ORD_TO_BLOCK_ALIAS = buildOrdToAlias();
    static {
        // R3（P1，修审查 B7/Q5）：类加载期做"生成期数据指纹 ↔ 运行期 MCLAYOUT 清单"
        // 双向校验（fail-fast）。清单存在时，任一区 capacity/bytes 被篡改或与生成期
        // 注册表漂移 -> 直接抛 IllegalStateException，绝不按错误的容量静默越界读。
        ShmLayout.requireCapacity(ShmLayout.REGTABLE, GEN_EXPECT_STATE_COUNT, "state→blockIndex");
        ShmLayout.requireCapacity(ShmLayout.DEFAULTSTATE, GEN_EXPECT_BLOCK_COUNT, "blockIndex→defaultState");
        ShmLayout.requireU16TableBytes(ShmLayout.REGTABLE, GEN_EXPECT_STATE_COUNT);
        ShmLayout.requireU16TableBytes(ShmLayout.DEFAULTSTATE, GEN_EXPECT_BLOCK_COUNT);
        if (STATE_COUNT != GEN_EXPECT_STATE_COUNT || BLOCK_COUNT != GEN_EXPECT_BLOCK_COUNT) {
            throw new IllegalStateException("MCLAYOUT 容量 " + STATE_COUNT + "/" + BLOCK_COUNT
                    + " 与生成期注册表 " + GEN_EXPECT_STATE_COUNT + "/" + GEN_EXPECT_BLOCK_COUNT
                    + " 不一致（清单被篡改或版本漂移）");
        }
        // 类加载期就校验两张 C++ 表可用（fail-fast），把校验从每条读路径上摘掉。
        requireTable();
        requireDefaultTable();
    }

    private BlockRegistry() {
    }

    private static long readEnvBase(final String var) {
        final String raw = System.getenv(var);
        if (raw == null || raw.trim().isEmpty()) {
            return 0L;
        }
        try {
            return Long.parseLong(raw.trim());
        } catch (NumberFormatException ex) {
            return 0L;
        }
    }

    /** state 表不可用时抛清晰异常（可判定降级，不静默给错值）。 */
    private static void requireTable() {
        if (TABLE_BASE == 0L) {
            throw new IllegalStateException(
                    "MCCHAJIAN_REG_TABLE 未设置：注册表 state 表不可用。"
                    + " 需由宿主在 JVM 创建前导出 C++ mc_reg_state_table() 地址（十进制）。");
        }
        if (!UnsafeAccess.available()) {
            throw new IllegalStateException(
                    "sun.misc.Unsafe 不可用：无法 0-JNI 直读注册表 state 表。");
        }
    }

    /** default state 表不可用时抛清晰异常（A-5：绝不退化为 minState 猜值）。 */
    private static void requireDefaultTable() {
        if (DEFAULT_BASE == 0L) {
            throw new IllegalStateException(
                    "MCCHAJIAN_DEFAULT_STATE 未设置：默认 state 表不可用。"
                    + " 需由宿主在 JVM 创建前导出 C++ mc_reg_default_state_table() 地址（十进制）。");
        }
        if (!UnsafeAccess.available()) {
            throw new IllegalStateException(
                    "sun.misc.Unsafe 不可用：无法 0-JNI 直读注册表 default state 表。");
        }
    }

    /** 一次性构建 Material.ordinal → blockIndex（-1 = 不在注册表；之后 O(1)、无分配）。 */
    private static short[] buildOrdToBlock() {
        final short[] out = new short[Material.values().length];
        Arrays.fill(out, (short) -1);
        for (int i = 0; i < MATERIALS.length; i++) {
            out[MATERIALS[i].ordinal()] = (short) i;
        }
        return out;
    }

    /** 一次性构建 Material.ordinal → 别名 blockIndex（-1 = 无别名；之后 O(1)、无分配）。 */
    private static short[] buildOrdToAlias() {
        final short[] out = new short[Material.values().length];
        Arrays.fill(out, (short) -1);
        for (int i = 0; i < ITEM_ALIAS_MATERIALS.length; i++) {
            out[ITEM_ALIAS_MATERIALS[i].ordinal()] = ITEM_ALIAS_BLOCKS[i];
        }
        return out;
    }

    /** state → blockIndex（0 JNI 直读；越界回 air）。 */
    public static int blockOfState(int state) {
        if (state < 0 || state >= STATE_COUNT) {
            return AIR_BLOCK_INDEX;
        }
        requireTable();
        return UnsafeAccess.getShort(TABLE_BASE + ((long) state << 1)) & 0xFFFF;
    }

    /** blockIndex → Material；越界回 {@link Material#AIR}。 */
    public static Material materialOf(int blockIndex) {
        if (blockIndex < 0 || blockIndex >= MATERIALS.length) {
            return Material.AIR;
        }
        return MATERIALS[blockIndex];
    }

    /**
     * state → Material：**无缓存直读**（第 7 轮实测最优形态）。
     *
     * <p>热路径 = 一次边界分支 + 一次 u16 表 load + 一次 {@code MATERIALS} 依赖 load，
     * **0 JNI、0 分配、0 常驻缓存**。实测 0.609 ns/op，优于 59 KiB 惰性缓存的
     * 0.718–0.959 ns（缓存版多一个 {@code != 0} 分支，且第三个数组与热数据争 cache line）。
     * 表可用性在类加载期由静态块 {@code requireTable()} 保证，故此处不必重复校验。
     * 越界 state 恒回 {@link Material#AIR}。
     */
    public static Material materialOfState(final int state) {
        if (state < 0 || state >= STATE_COUNT) {
            return Material.AIR;
        }
        return MATERIALS[UnsafeAccess.getShort(TABLE_BASE + ((long) state << 1)) & 0xFFFF];
    }

    /** 注册表方块名（小写）；越界回 ""。 */
    public static String blockName(int blockIndex) {
        if (blockIndex < 0 || blockIndex >= MATERIALS.length) {
            return "";
        }
        return MATERIALS[blockIndex].name().toLowerCase(Locale.ROOT);
    }

    /** state → 方块名（保留旧 API）。 */
    public static String nameOfState(int state) {
        return blockName(blockOfState(state));
    }

    /**
     * 名字（{@code Material} 枚举名，精确大小写） → blockIndex；未知 -1。
     *
     * <p>第 7 轮 P1：**删除**常驻名表（{@code short[4096]} 开放寻址，8,216 B）。名字解析直接交给 L2
     * {@code Material.valueOf}（枚举内建静态表，0 常驻副本），再经 {@link #ORD_TO_BLOCK}
     * 一次数组直取；非法名（枚举里不存在）回 -1。O(1)、0 分配、0 JNI。
     */
    public static int findBlock(final String name) {
        if (name == null || name.isEmpty()) {
            return -1;
        }
        final Material material;
        try {
            material = Material.valueOf(name);
        } catch (IllegalArgumentException notFound) {
            return -1;
        }
        return blockIndexOf(material);
    }

    /**
     * Material → blockIndex（ordinal 直取一次性数组）；未知材料 -1。
     *
     * <p>G3：直接映射不存在时回退**方块物品别名表**（见 {@link #ITEM_ALIAS_MATERIALS}）——
     * 这是"红石粉放不下去"的真实 bug 修复点；既有 block material 的返回值逐项不变。
     */
    public static int blockIndexOf(final Material material) {
        final int direct = blockIndexOfDirect(material);
        if (direct >= 0) {
            return direct;
        }
        return blockIndexOfItemAlias(material);
    }

    /** 直接映射（blocks.json 的 block 名表）；无则 -1。语义与 G3 之前的 blockIndexOf 完全一致。 */
    public static int blockIndexOfDirect(final Material material) {
        if (material == null) {
            return -1;
        }
        final int ord = material.ordinal();
        if (ord < 0 || ord >= ORD_TO_BLOCK.length) {
            return -1;
        }
        return ORD_TO_BLOCK[ord];
    }

    /** 方块物品别名映射（BlockItem：item 名 != block 名时）；无别名 -1。 */
    public static int blockIndexOfItemAlias(final Material material) {
        if (material == null) {
            return -1;
        }
        final int ord = material.ordinal();
        if (ord < 0 || ord >= ORD_TO_BLOCK_ALIAS.length) {
            return -1;
        }
        return ORD_TO_BLOCK_ALIAS[ord];
    }

    /** 别名条目数（诊断；0 = 生成期没有 item_block_alias.json）。 */
    public static int itemAliasCount() {
        return ITEM_ALIAS_MATERIALS.length;
    }

    /**
     * blockIndex → <b>默认</b> state（直读 C++ default state 表，0 JNI）。
     *
     * <p>A-5 契约：{@code blocks.json} 中同一方块的默认 state 并不总等于其最小 state
     * ——1166 个方块里 626 个不同（如 {@code grass_block}：min=8、default=9）。故本值
     * **不能**由 state→blockIndex 表反推，也**不得**退化为 {@code minState}。表由
     * C++ {@code mc_reg_block_default_state(block)} 逐块填充，宿主经环境变量
     * {@code MCCHAJIAN_DEFAULT_STATE} 交出地址；缺失时抛清晰异常（不猜值）。
     */
    public static int defaultState(final int blockIndex) {
        if (blockIndex < 0 || blockIndex >= BLOCK_COUNT) {
            return 0;
        }
        requireDefaultTable();
        return UnsafeAccess.getShort(DEFAULT_BASE + ((long) blockIndex << 1)) & 0xFFFF;
    }

    /** Material → 默认 state；未知材料回 0（air）。O(1)，无分配。 */
    public static int stateOfMaterial(final Material material) {
        final int idx = blockIndexOf(material);
        return (idx >= 0) ? defaultState(idx) : 0;
    }

    public static int airBlockIndex() {
        return AIR_BLOCK_INDEX;
    }

    /** 诊断：Java 侧是否拿到 C++ 表（供自检/日志）。 */
    public static boolean hasTable() {
        return TABLE_BASE != 0L && UnsafeAccess.available();
    }

    /** 诊断：Java 侧是否拿到 C++ default state 表（供自检/日志）。 */
    public static boolean hasDefaultTable() {
        return DEFAULT_BASE != 0L && UnsafeAccess.available();
    }

    /** 诊断：C++ 表基址。 */
    public static long tableBase() {
        return TABLE_BASE;
    }

    /** 诊断：C++ default state 表基址。 */
    public static long defaultTableBase() {
        return DEFAULT_BASE;
    }

    // 自检（默认关闭；设 MCCHAJIAN_REG_SELFTEST=1 时在类初始化打印到 stderr）：
    // 对 Java 直读到的表计算 FNV（应与 C++ --reg-table 的 fnv 相同），并抽验 sample 状态。
    static {
        if (System.getenv("MCCHAJIAN_REG_SELFTEST") != null) {
            selfTest();
        }
    }

    private static void selfTest() {
        if (!hasTable()) {
            System.err.println("[regselftest] table unavailable");
            return;
        }
        long fnv = 0xcbf29ce484222325L;
        for (int s = 0; s < STATE_COUNT; s++) {
            final int b = UnsafeAccess.getShort(TABLE_BASE + ((long) s << 1)) & 0xFFFF;
            fnv ^= b;
            fnv *= 0x100000001b3L;
        }
        System.err.printf("[regselftest] base=0x%X fnv=0x%016X len=%d%n",
                TABLE_BASE, fnv, STATE_COUNT);
        final int g = blockIndexOf(Material.GRASS_BLOCK);
        System.err.printf("[regselftest] default base=0x%X len=%d grass_block=%d%n",
                DEFAULT_BASE, BLOCK_COUNT, (g >= 0 && hasDefaultTable()) ? defaultState(g) : -1);
        final int[] probe = {0, 10, 29670};
        for (final int st : probe) {
            final int bi = blockOfState(st);
            System.err.printf("[regselftest] state=%d blockIndex=%d name=%s%n", st, bi, blockName(bi));
        }
    }
}
