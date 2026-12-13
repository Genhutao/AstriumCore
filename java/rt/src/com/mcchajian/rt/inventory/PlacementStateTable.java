// ============================================================================
//  本文件由 tools/codegen/lootgen/export_placement_rules.py 生成（勿手改）。
//  放置规则真源：reference/mcdata/placement_rules.json（NMS 探针导出，
//  paper-1.21.11 真实 Block.getStateForPlacement + StandingAndWallBlockItem
//  的“最近看向方向 + canSurvive”选 state 逻辑）。
//
//  表语义（每个物品 6 面 × 4 个 yaw 分桶）：
//    > 0 = 放置得到的权威 stateId（来自 NMS，不猜）
//    -1  = 该面/该角度 vanilla 放置失败（明确不可放置，不伪造）
//     0  = 该物品**没有**精确规则（未导出/无面变体）-> 调用方回退 defaultState
//
//  yaw 分桶与 Direction.fromYRot 一致：
//    bucket = (floor(yaw / 90 + 0.5)) & 3
// ============================================================================
package com.mcchajian.rt.inventory;

import java.util.Locale;

import org.bukkit.Material;

public final class PlacementStateTable {

    /** 该物品没有精确放置规则（调用方回退 defaultState，并记诊断）。 */
    public static final int NO_RULE = 0;
    /** 该面/该角度 vanilla 放置失败（明确不可放置，不伪造）。 */
    public static final int NOT_PLACEABLE = -1;
    /** 面数（Direction.get3DDataValue 顺序：0=DOWN 1=UP 2=NORTH 3=SOUTH 4=WEST 5=EAST）。 */
    public static final int FACES = 6;
    /** 每个面的 yaw 分桶数。 */
    public static final int YAW_BUCKETS = 4;

    /** 物品表项数（= placement_rules.json 的 items 数）。 */
    public static final int ITEM_COUNT = 24;

    /** 物品名（Material.name() 精确大写），按字典序升序（二分查找）。 */
    private static final String[] NAMES = {
            "BELL", "COPPER_TORCH", "END_ROD", "IRON_CHAIN", "IRON_TRAPDOOR", "LADDER",
            "LANTERN", "LEVER", "OAK_BUTTON", "OAK_FENCE_GATE", "OAK_HANGING_SIGN", "OAK_SIGN",
            "OAK_SLAB", "OAK_STAIRS", "OAK_TRAPDOOR", "REDSTONE_TORCH", "SCAFFOLDING", "SOUL_TORCH",
            "SPRUCE_FENCE_GATE", "STONE_BUTTON", "STONE_SLAB", "STONE_STAIRS", "TORCH", "WHITE_BANNER"
    };

    /** NAMES[i] 的 states 起点（bases[ITEM_COUNT] = STATES.length）。 */
    private static final int[] BASES = {
            0, 24, 48, 72, 96, 120, 144, 168, 192, 216, 240, 264,
            288, 312, 336, 360, 384, 408, 432, 456, 480, 504, 528, 552,
            576
    };

    /** 扁平 state 表：每物品 FACES*YAW_BUCKETS 个格。 */
    private static final int[] STATES = {
            20614, 20616, 20612, 20618, 20606, 20608, 20604, 20610, 20622, 20622, 20622, 20622,
            20620, 20620, 20620, 20620, 20626, 20626, 20626, 20626, 20624, 20624, 20624, 20624,
            -1, -1, -1, -1, 6810, 6810, 6810, 6810, 6811, 6811, 6811, 6811,
            6812, 6812, 6812, 6812, 6813, 6813, 6813, 6813, 6814, 6814, 6814, 6814,
            14439, 14439, 14439, 14439, 14438, 14438, 14438, 14438, 14434, 14434, 14434, 14434,
            14436, 14436, 14436, 14436, 14437, 14437, 14437, 14437, 14435, 14435, 14435, 14435,
            8048, 8048, 8048, 8048, 8048, 8048, 8048, 8048, 8050, 8050, 8050, 8050,
            8050, 8050, 8050, 8050, 8046, 8046, 8046, 8046, 8046, 8046, 8046, 8046,
            12372, 12420, 12388, 12404, 12380, 12428, 12396, 12412, 12380, 12380, 12380, 12380,
            12396, 12396, 12396, 12396, 12412, 12412, 12412, 12412, 12428, 12428, 12428, 12428,
            -1, -1, -1, -1, -1, -1, -1, -1, 5519, 5519, 5519, 5519,
            5521, 5521, 5521, 5521, 5523, 5523, 5523, 5523, 5525, 5525, 5525, 5525,
            20636, 20636, 20636, 20636, 20638, 20638, 20638, 20638, -1, -1, -1, -1,
            -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1,
            6589, 6591, 6587, 6593, 6573, 6575, 6571, 6577, 6579, 6579, 6579, 6579,
            6581, 6581, 6581, 6581, 6583, 6583, 6583, 6583, 6585, 6585, 6585, 6585,
            10492, 10494, 10490, 10496, 10476, 10478, 10474, 10480, 10482, 10482, 10482, 10482,
            10484, 10484, 10484, 10484, 10486, 10486, 10486, 10486, 10488, 10488, 10488, 10488,
            8460, 8468, 8452, 8476, 8460, 8468, 8452, 8476, 8460, 8468, 8452, 8476,
            8460, 8468, 8452, 8476, 8460, 8468, 8452, 8476, 8460, 8468, 8452, 8476,
            0, 0, 0, 0, -1, -1, -1, -1, 6481, 6481, 6479, 6479,
            6481, 6481, 6479, 6479, 6475, 6477, 6477, 6475, 6475, 6477, 6477, 6475,
            -1, -1, -1, -1, 5151, 5159, 5135, 5143, 5627, 5627, 5627, 5627,
            5629, 5629, 5629, 5629, 5631, 5631, 5631, 5631, 5633, 5633, 5633, 5633,
            13129, 13129, 13129, 13129, 13131, 13131, 13131, 13131, 13131, 13131, 13131, 13131,
            13131, 13131, 13131, 13131, 13131, 13131, 13131, 13131, 13131, 13131, 13131, 13131,
            3727, 3747, 3707, 3767, 3737, 3757, 3717, 3777, 3737, 3757, 3717, 3777,
            3737, 3757, 3717, 3777, 3737, 3757, 3717, 3777, 3737, 3757, 3717, 3777,
            6920, 6968, 6936, 6952, 6928, 6976, 6944, 6960, 6928, 6928, 6928, 6928,
            6944, 6944, 6944, 6944, 6960, 6960, 6960, 6960, 6976, 6976, 6976, 6976,
            -1, -1, -1, -1, 6684, 6684, 6684, 6684, 6686, 6686, 6686, 6686,
            6688, 6688, 6688, 6688, 6690, 6690, 6690, 6690, 6692, 6692, 6692, 6692,
            -1, -1, -1, -1, 20521, 20521, 20521, 20521, -1, -1, -1, -1,
            -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1,
            -1, -1, -1, -1, 6805, 6805, 6805, 6805, 6806, 6806, 6806, 6806,
            6807, 6807, 6807, 6807, 6808, 6808, 6808, 6808, 6809, 6809, 6809, 6809,
            13297, 13305, 13289, 13313, 13297, 13305, 13289, 13313, 13297, 13305, 13289, 13313,
            13297, 13305, 13289, 13313, 13297, 13305, 13289, 13313, 13297, 13305, 13289, 13313,
            6713, 6715, 6711, 6717, 6697, 6699, 6695, 6701, 6703, 6703, 6703, 6703,
            6705, 6705, 6705, 6705, 6707, 6707, 6707, 6707, 6709, 6709, 6709, 6709,
            13195, 13195, 13195, 13195, 13197, 13197, 13197, 13197, 13197, 13197, 13197, 13197,
            13197, 13197, 13197, 13197, 13197, 13197, 13197, 13197, 13197, 13197, 13197, 13197,
            15595, 15615, 15575, 15635, 15605, 15625, 15585, 15645, 15605, 15625, 15585, 15645,
            15605, 15625, 15585, 15645, 15605, 15625, 15585, 15645, 15605, 15625, 15585, 15645,
            -1, -1, -1, -1, 3169, 3169, 3169, 3169, 3170, 3170, 3170, 3170,
            3171, 3171, 3171, 3171, 3172, 3172, 3172, 3172, 3173, 3173, 3173, 3173,
            -1, -1, -1, -1, 12733, 12737, 12725, 12729, 12981, 12981, 12981, 12981,
            12982, 12982, 12982, 12982, 12983, 12983, 12983, 12983, 12984, 12984, 12984, 12984
    };

    /** 未精确规则回退次数（诊断；默认输出不变，不刷日志）。 */
    private static volatile long fallbackCount;
    /** vanilla 明确不可放置的拒绝次数（诊断）。 */
    private static volatile long notPlaceableCount;

    private PlacementStateTable() {
    }

    /**
     * 查放置规则。
     *
     * @param material   主手物品材料
     * @param clickedFace 点击面（Direction.get3DDataValue：0..5）
     * @param yawBucket   玩家 yaw 分桶（0..3，见类头）
     * @return &gt;0 权威 stateId；{@link #NOT_PLACEABLE} 不可放置；
     *         {@link #NO_RULE} 无精确规则（调用方回退 defaultState）
     */
    public static int stateFor(final Material material, final int clickedFace,
                               final int yawBucket) {
        if (material == null || clickedFace < 0 || clickedFace >= FACES
                || yawBucket < 0 || yawBucket >= YAW_BUCKETS) {
            return NO_RULE;
        }
        final int idx = indexOf(material.name());
        if (idx < 0) {
            return NO_RULE;
        }
        return STATES[BASES[idx] + clickedFace * YAW_BUCKETS + yawBucket];
    }

    /** 该材料是否在精确规则表里。 */
    public static boolean hasRules(final Material material) {
        return material != null && indexOf(material.name()) >= 0;
    }

    /** Material.name() → 表项下标（不存在 -1）；二分，0 分配。 */
    private static int indexOf(final String key) {
        int lo = 0;
        int hi = NAMES.length - 1;
        while (lo <= hi) {
            final int mid = (lo + hi) >>> 1;
            final int cmp = NAMES[mid].compareTo(key);
            if (cmp < 0) {
                lo = mid + 1;
            } else if (cmp > 0) {
                hi = mid - 1;
            } else {
                return mid;
            }
        }
        return -1;
    }

    /** 记一次“没有精确规则 -> defaultState”回退（诊断用）。 */
    public static void noteFallback() {
        ++fallbackCount;
    }

    /** 记一次“vanilla 明确不可放置”的拒绝（诊断用）。 */
    public static void noteNotPlaceable() {
        ++notPlaceableCount;
    }

    /** 未精确规则回退累计次数（诊断/自检；不影响默认输出）。 */
    public static long fallbackCount() {
        return fallbackCount;
    }

    /** vanilla 明确不可放置的拒绝累计次数（诊断/自检）。 */
    public static long notPlaceableCount() {
        return notPlaceableCount;
    }

    /** yaw → 分桶（与 Direction.fromYRot 一致：floor(yaw/90+0.5) & 3）。 */
    public static int yawBucket(final float yaw) {
        return ((int) Math.floor(yaw / 90.0F + 0.5F)) & 3;
    }

    /** 表项名（诊断；越界 ""）。 */
    public static String nameOf(final int index) {
        return (index >= 0 && index < NAMES.length)
                ? NAMES[index].toLowerCase(Locale.ROOT) : "";
    }
}
