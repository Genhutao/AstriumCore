// ============================================================================
//  org.bukkit.block.BlockBehaviorData —— **生成物，请勿手改**
//
//  生成器：tools/codegen/lootgen/gen_java.py（确定性：同输入两次运行逐字节一致）
//  掉落表：1.21.11.jar sha256=1473c9489ac50fda3c435049a76a70d61a10b8610db27f5ba9d8756b686cd3bd
//  方块属性：tools/codegen/lootgen/data/block_props.json（NMS 探针，逐 state）
//  方块/state 区间：reference/mcdata/blocks.json
//
//  ── 方块统计（1166 块）────────────────────────────────────────────────────
//    STATIC（确定性配方）      953
//    PROGRAM（含随机/实体条件）182
//    EMPTY（确定无掉落）        21
//    UNSUPPORTED（明确否决）    10
//  掉落表条目分类：{"minecraft:alternatives": 79, "minecraft:dynamic": 1, "minecraft:item": 1220}
//  条件分类：{"minecraft:any_of": 20, "minecraft:block_state_property": 87, "minecraft:entity_properties": 2, "minecraft:inverted": 13, "minecraft:location_check": 4, "minecraft:match_tool": 138, "minecraft:random_chance": 7, "minecraft:survives_explosion": 834, "minecraft:table_bonus": 29}
//  函数分类：{"minecraft:apply_bonus": 30, "minecraft:copy_components": 71, "minecraft:copy_state": 10, "minecraft:explosion_decay": 142, "minecraft:limit_count": 6, "minecraft:set_count": 229}
//  材质去重后 872 个。
//
//  ── UNSUPPORTED 原因明细 ──────────────────────────────────────────────
//    * copy_state（需要逐 state 属性系统）：8 块
//    * minecraft:dynamic 掉落（陶片图案，需要方块实体内容）：1 块
//    * moving_piston 掉落依赖 PistonMovingBlockEntity（本运行时无方块实体模型）：1 块
//  注：match_tool（精准采集/剪刀/正确工具）与附魔等级（时运）**明确否决**：
//      一律按“无工具、无附魔”求值（Paper 的 getDrops(tool) 会因非正确工具返回空，
//      本运行时不做工具门槛——这是 P1-03 的明确边界，写在这里而不是伪造）。
// ============================================================================

package org.bukkit.block;

import org.bukkit.Material;

/**
 * 方块行为引擎的**生成型常量表**（P1-03）。
 *
 * <p><b>本文件由 {@code tools/codegen/lootgen/gen_java.py} 生成，请勿手改。</b>
 * 数据来源与语义见文件头（重建命令见 {@code tools/codegen/lootgen/README.md}）。
 * 表格全部是静态 final 数组：0 JNI、0 反射、0 运行期解析，只读共享。
 *
 * <p>索引约定：
 * <ul>
 *   <li>{@code blockIndex} = 注册表方块下标（{@code blocks.json} 的 name 排序，
 *       与 {@code com.mcchajian.rt.BlockRegistry.MATERIALS} 逐项校验一致）；</li>
 *   <li>{@code state} = 1.21.11 全局 state id（0..29670，与 blocks.json 的
 *       minStateId/maxStateId 区间逐块校验一致）。</li>
 * </ul>
 *
 * <p>位平面打包：2 bit/state（碰撞/描边分类）、1 bit/state（blocksMotion）、
 * 1 bit/state（canBeReplaced，Paper isReplaceable）、8 bit/block（ignited/hasCollision）。
 * 解包逻辑在 {@link BlockBehavior}。
 */
final class BlockBehaviorData {

    static final int BLOCK_COUNT = 1166;
    static final int STATE_COUNT = 29671;

    /** blockIndex → 位标志：bit0 = ignitedByLava（Paper isBurnable），bit1 = hasCollision（1166 字节，十六进制常量 + 类初始化解码）。 */
    static final byte[] BLOCK_FLAGS = hexToBytes(
        "000303030103030301000301030303010103000000020202020202020200000203000303000303030103030303010103" +
        "010303030101030202020203030002020000030303010303030100030103030301010301030202030202020202020201" +
        "030202020202010302020302020202000202020201030203000200000202020202010302020302020200030202020201" +
        "030000020000020102010202020302020003020200000002000303030103030301000301030303010103030203020202" +
        "020202020202020202020200020202020202020202020200020202030202020202020202020202000200000202020202" +
        "020302020200020202000002020200000300020202020000020202020202020201030202030202020202020201030200" +
        "000303030103030301000301030303010103020202030002000000020000010002000000020000000200000202020202" +
        "020202020202020202020202020002020202020202020202020202020202020202000002020202020202020202020202" +
        "020202020202020202020201000002000001030202030002020202020102020202020202020201030202030202020202" +
        "020201030103020203020202020202020103020102020002020200020000020202020202020202020202020202020300" +
        "030303010303030100030103030301010300000202020202050002000300020103020203020202020202020103010302" +
        "020302020202020202010300020100020103020203020202020202020103020301030202030202020202020201030200" +
        "030303010303030100030301030303010103020200020202020202020202020202020202020203020202020202020002" +
        "000002020203000303030103030301000301030303010103020202000103020203020202020202020001030002020202" +
        "020202020202020202020202020103030003030301030303010003010303030101030201020202010302020302020200" +
        "020202020001030202000102020202020202020202020202000002020202020202020202020202020202020000020202" +
        "020202020202020202020202020202020202020202020202020202020202020202020202000202020202020202000103" +
        "020203020202020202020103020202020202020202000202020103020203020202000302020202020202020202020202" +
        "000103020202000000020202020202020201020201020202020200020202020002020001010202020202020003020202" +
        "020202020202020202020202020300020202000002020000030303010303030100030103030301010302020202020200" +
        "000202020303030303030302020303030303030303030303030202020000010202000105000202020202030000000302" +
        "000000020000020202020202020202000002020100000002020200000202020000030002020202000002000202020202" +
        "020202020202020202020202020202020202020202020202020202020202020202020202020202020202020202020202" +
        "020202020202020202020202020202020202020202020200000200010302020302020202020202000103000002020103" +
        "0202030202020202020201030202");

    /** state → 2 bit 碰撞形状分类（0=EMPTY 1=FULL_BLOCK 2=PARTIAL/UOE）（7418 字节，十六进制常量 + 类初始化解码）。 */
    static final byte[] STATE_COLLISION = hexToBytes(
        "545555555555550100000000000000000000000000040000000000000050555555555555555555555555555555555555" +
        "555555555555555555555555555555555555555555555555555555555555555555555555555555555555555555555555" +
        "555555555555555555555555555555555555555555555555555555555555555555555555555555555555555555555555" +
        "555555555555555555555555555555555555555555555555555555555555555555555555555555555555555555555555" +
        "555555555555555555555555555555555555555555555555555555555555555555555555555555555555555555555555" +
        "555555555555555555555555555555555555555555555555555555555555555555555555555555555555555555555555" +
        "555555555555555555555555555555555555555555555555555555555555555555555555555555555555555555555555" +
        "555555555555555555555555555555555555555555555555555555555555555555555555555555555555555555555555" +
        "555555555555555555555555555555555555555555555555555555555555555555555555555555555555555555555555" +
        "95aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa2a000000000000000000000080aa56150000a86a55a9aaaaaaaaaa5655555501" +
        "000000000000545555555555555555555555555555555555555555555555555555555555555555555555555555555555" +
        "555555555555555555555555555555555555555555555595aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa6a010000000000000000000000000000000000000000000000" +
        "000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000" +
        "000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000" +
        "0000000000000000004055555555a5aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa0a00000000000000" +
        "000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000" +
        "000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000" +
        "000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000" +
        "000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000" +
        "000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000" +
        "000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000" +
        "00000000000000000000000000000000000000000000000000000000500500a0aa5a5505000000000000000000000000" +
        "000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000" +
        "00000000000000000000000000000000000000a0aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa0a00000000a0aaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaa0a000000000000000000000000000000000000000000000000000000000000000000" +
        "000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000" +
        "000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000" +
        "000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000" +
        "00000000000000000000000000000000000000000000000000000000000000000000a0aaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaa0a000000000000aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa000000000055000000000000000080" +
        "aa5aaaaaaaaa0400000050aaaaaaaaaaaaaaaa59550100405055a5aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa56555555" +
        "a9aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa5655555555555555555555555555555555555555555555555555555555555555" +
        "55555555555555555555555555555555555555a9aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa6a01000000000000000000000000000000000000000000000000000000000000" +
        "000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000080" +
        "82828282828282aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa96a5aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa5aaa8aa2aaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa5aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaa0aa0aaaaaa2aaaaa59aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa5aa0a000000000000" +
        "000000000000000000000000000000000000000000000000000000000090aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa6a555555aa8aa2" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa8aa2aaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa0200000000000000000000000000000000000000000000000000" +
        "0000000000000000000000000000000000000000000000000000000000000000000000000000a8aaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa0200000000000000a8aaaaaaaaaaaaaaaaaaaaaa96aaaa56a5aaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa0a000000000050555555555555a5aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaa5a0100000000000000a8aaaaaaaaaaaaaaaaaaaaaaaaaaaaaa56aaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaa55aaa55a5aaaaaa5a0100000000000000000000000000000000000000000000000000000000000000000000000000" +
        "00000000000000000000000000000000000000000000000000000000000000000000000000000000000000000054aaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa55aaaa55aaaa55aaaa55aaaa55aaaa55aaaa55aaaa55aaaa55aaaa55a" +
        "aaa55aaaa55aaa55050a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a" +
        "0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa5555a5aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "1a2022220048555555555555555551555555555555555555555555555555555555555555555555555555555555555555" +
        "5555555555555555555555555555555555555500000000000040aaaaaaaaaaaaaaaaaaaaaa6a55550100000000000000" +
        "00000000000000000000000000000000000000000000a8aaa6a8aaaa0aa0aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa5aaaa55aaaa55aaaa55aaaa55aaaa55aaaa55aaa8aa2aaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa8aa2aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaa8aa2aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa8aa2aa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa8aa2aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaa8aa2aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "8aa2aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa8aa2aaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa8aa2aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaa8aa2aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa8aa2aaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa8aa2aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaa8aa2aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa5555" +
        "555555555555a5aaaaaaaaaaaa9aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "2a4055555504555555110000000000000000000000000050aaa55a00aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0aaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa000000000000000000000000" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa00000000000000000000000000000000" +
        "000000005555555555a9aa5a555555555555555555555555555555655555aaa5aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaa28aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa5a55aaa5aaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaa28aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa9aaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa6a01000000000080aaa2a8aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaa6aa5aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa5aaaaaaaaaaaaaa" +
        "aaaaaaaa9a6aa9aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa2a8aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaa65aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa8aa2aaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa55aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa8aa2aaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa15aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaa010000000000000000000000000000000000000000000000000000000000000094aa6a55555555a9aaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa966aa9966a5555a9aaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa966aa9966aa9aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa565555555555555555" +
        "555555a9aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa0600000000000000000000000000a8000000000000000000" +
        "000000a92aa82aa82aa82a0000000000004056a9aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa96aaa2a8aaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa6aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa5" +
        "aa28aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa9aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaa6aa92a8aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa6aaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaa5aaa8aa2aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa5555" +
        "a5555591aaaaaa6a5555555555555555555555555555555555555555555595a6aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaa2a0000000000000000000000000000000000000000000a");

    /** state → 2 bit 描边形状分类（BlockState.getShape → Paper getBoundingBox）（7418 字节，十六进制常量 + 类初始化解码）。 */
    static final byte[] STATE_BOUNDING = hexToBytes(
        "54555555555555a9aaaaaaaaaaaaaaaaaaaaaaaaaa060000000000000050555555555555555555555555555555555555" +
        "555555555555555555555555555555555555555555555555555555555555555555555555555555555555555555555555" +
        "555555555555555555555555555555555555555555555555555555555555555555555555555555555555555555555555" +
        "555555555555555555555555555555555555555555555555555555555555555555555555555555555555555555555555" +
        "555555555555555555555555555555555555555555555555555555555555555555555555555555555555555555555555" +
        "555555555555555555555555555555555555555555555555555555555555555555555555555555555555555555555555" +
        "555555555555555555555555555555555555555555555555555555555555555555555555555555555555555555555555" +
        "555555555555555555555555555555555555555555555555555555555555555555555555555555555555555555555555" +
        "555555555555555555555555555555555555555555555555555555555555555555555555555555555555555555555555" +
        "95aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa5655aaaaaa6a55a9aaaaaaaaaa5655555501" +
        "0000a8aaaaaa565555555555555555555555555555555555555555555555555555555555555555555555555555555555" +
        "555555555555555555555555555555555555555555555595aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa6aa9aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaa6a55555555a5aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa5aa5aaa6aa5a55a5aaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa55aaaaaaaaaaaaaaaaaa" +
        "aa56aaaaaaaaa6aaaaaa5aaaaaaaaaaaaaaaaa5555a9aa6a5a55a5aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa56555555" +
        "a9aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa5655555555555555555555555555555555555555555555555555555555555555" +
        "55555555555555555555555555555555555555a9aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa6aa9aaaaaaaaaaaaaaaaaaaaaaaaaaa9aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaa9aa9aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa9aa9" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa96a5aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa5aaa8aa2aaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa5aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaa59aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa5aaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa9aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa6a555555aa8aa2" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa8aa2aaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa96aaaa56a5aaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa5a555555555555a5aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaa5a0100000000000000a8aaaaaaaaaaaaaaaaaaaaaaaaaaaaaa56aaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaa55aaa55a5aaaaaa5a555555a9aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa56aaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa55aaaa55aaaa55aaaa55aaaa55aaaa55aaaa55aaaa55aaaa55aaaa55a" +
        "aaa55aaaa55aaa55a5aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa5555a5aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "9a22a26aa95a555555555555555559555555555555555555555555555555555555555555555555555555555555555555" +
        "55555555555555555555555555555555555555aaaaaaaaaaaa5aaaaaaaaaaaaaaaaaaaaaaa6a5555a9aaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa6aaaaaa0aa0aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa5aaaa55aaaa55aaaa55aaaa55aaaa55aaaa55aaa8aa2aaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa8aa2aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaa8aa2aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa8aa2aa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa8aa2aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaa8aa2aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "8aa2aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa8aa2aaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa8aa2aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaa8aa2aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa8aa2aaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa8aa2aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaa8aa2aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa5555" +
        "555555555555a5aaaaaaaaaaaa9aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aa5a555555a655555599aaaaaaaaaaaaaaaaaaaaaaaaaa5aaaa55aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaa5555555555a9aa5a555555555555555555555555555555555555aaa5aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaa28aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa5a55aaa5aaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaa28aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa9aaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa6aa9aaaaaaaaaaaaaaa2a8aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaa6aa5aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa5aaaaaaaaaaaaaa" +
        "aaaaaaaa9a6aa9aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa2a8aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaa65aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa8aa2aaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa55aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa8aa2aaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa55aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaa9aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa9a55555555555555a9aaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa966aa9966a5555a9aaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa966aa9966aa9aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa565555555555555555" +
        "555555a9aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa6aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaa9aaaaaaaaaaaaaaaaaaaaaaaaaa6a55a9aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa96aaa2a8aaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa6aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa5" +
        "aa28aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa9aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaa6aa92a8aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa6aaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaa5aaa8aa2aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa5555" +
        "a5555599aaaaaa6a5555555555555555555555555555555555555555555595a6aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" +
        "aaaaaa6aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa1a");

    /** state → 1 bit BlockState.blocksMotion（Paper isSolid）（3709 字节，十六进制常量 + 类初始化解码）。 */
    static final byte[] STATE_MOTION = hexToBytes(
        "feffff1f00000000000020000000c0ffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff" +
        "ffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff" +
        "ffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff" +
        "ffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff" +
        "ffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff" +
        "ffffffffffffffff070000000000f87f00feffffffffffffff0100feffffffffffffffffffffffffffffffffffffffff" +
        "ffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff" +
        "ffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff" +
        "ffffffffffffffffffffffff010000000000000000000000000000000000000000000000000000000000000000000000" +
        "0000000000000000000000000000000000000000000000000000000080ffffffffffffffffffffffffffffff03000000" +
        "000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000" +
        "000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000" +
        "000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000" +
        "00000000000000000000000000003cc0ffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff" +
        "ffffffffffffffffffffffffffffffffff3f000000fcffffffffffffffffffffffffffffffffffffffffffffffffffff" +
        "ffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff" +
        "ffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff" +
        "ffffffffff030000fcffffffffffffffffffff0f00000000c0ffff0200fcffffffff1f80fcff0100000000000000feff" +
        "ffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff" +
        "ffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff" +
        "ffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff" +
        "ffffffffffffffff1f0000000000000000000000000000000000000000000000000000000000000000000000000000e0" +
        "ffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff7fffffffffffffffffffffffbffdff" +
        "ffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff" +
        "ffffff3ffcfff7ff00f0ffffffffffffffffffff3f0000000000000000000000000000000000c0ffffffffffffffffff" +
        "ffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff" +
        "ffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff" +
        "ffffffffffffff0f00000000000000000000000000000000000000000000000000000000000000000000000000000000" +
        "000000000000000000000000000000000000000000000000000000000000feffffffffffffff1f00e0ffffffffffffff" +
        "ffffffffffffffff3f0000c0ffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff" +
        "ffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff" +
        "ffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff" +
        "ffffffffff1f000000e0ffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff" +
        "ffff3f00c001e0ffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff" +
        "ffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff" +
        "ffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff" +
        "ffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff" +
        "ffffffffffffffffffffffffffffffffffffffffffffffffffffffff030000000000000000c0ffffffffffffffffffff" +
        "0700a0fffffffffdffffffffffffffffffffffffffffffffffffffffffffffffff0f000080ffffffffffffffff07e07f" +
        "00feffffffff010000000000eeffc1ffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff" +
        "ffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff" +
        "ffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff" +
        "ffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff" +
        "ffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff" +
        "ffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff" +
        "ffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff" +
        "ffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff" +
        "ffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff" +
        "ffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff" +
        "ffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff" +
        "ffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff" +
        "ffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff" +
        "ffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff" +
        "ffffffffffffffffffffffffffffffffffffff00000000ffffffffffffffffffffffffffffffffffffffffffffffffff" +
        "87ff2fff5f000000000000c0ffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff" +
        "ffffffffffffffffffffffffffffffffffff000000000000ffffffffffffffffffffffffffffffffffffffffffffffff" +
        "fffffffffffffffffffffffffffffff0ffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff" +
        "ffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff" +
        "ffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff7f000080ffffffffffffffffffffff" +
        "ffffffffffffffffffffffffffffffffffffffffffffffffffffffffff3f000000000000000000000000000000000000" +
        "000000000000000000000000000000c0ffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff" +
        "ffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff" +
        "ffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff" +
        "ffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff7fffffffffffffffffffffff" +
        "ffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff" +
        "ffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff" +
        "ffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff" +
        "ffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff" +
        "ffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff" +
        "ffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff" +
        "ffffffffffffffffffffffffffffffffffffffffffffffffff1f00000000000000000000000000000000000000000000" +
        "000000000000000000e0ffffffffffffffffffffffffffffffffffffffffffffffffffff030000000000000000000000" +
        "001000000000000080ffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff" +
        "ffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff" +
        "ffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff" +
        "ffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff" +
        "fffffffffffffffffffffffffffffffffffffffffffffffff3dfffffffffffffffffffffffffff270000000000000000" +
        "00000000000000000000000000");

    /** state → 1 bit BlockState.canBeReplaced()（Paper Block#isReplaceable 的逐字节实现）（3709 字节，十六进制常量 + 类初始化解码）。 */
    static final byte[] STATE_REPLACEABLE = hexToBytes(
        "01000000000000000000c0ffffff3f000000000000000000000000000000000000000000000000000000000000000000" +
        "000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000" +
        "000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000" +
        "000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000" +
        "000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000" +
        "00000000000000000000000000000000ff01000000000000000000000000000000000000000000000000000000000000" +
        "000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000" +
        "000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000" +
        "000000000000000000000000c0ffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff" +
        "ffffffffffffffffffffffffffffffffffffffffffffffffffffffff7f00000000000000000000000000000000000000" +
        "000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000" +
        "000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000" +
        "000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000" +
        "000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000" +
        "000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000" +
        "000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000" +
        "000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000" +
        "0000000000000000000000000000000000000000000000c03f0000000000000000000000000000000000000000000000" +
        "000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000" +
        "000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000" +
        "000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000" +
        "0000000000000000000000e0ffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff1f" +
        "000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000" +
        "000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000" +
        "000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000" +
        "000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000" +
        "000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000" +
        "000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000" +
        "000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000" +
        "000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000" +
        "000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000" +
        "000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000" +
        "0000000000e0ffffff1f0000000000000000000000000000000000000000000000000000000000000000000000000000" +
        "0000000000001e0000000000000000000000000000000000000000000000000000000000000000000000000000000000" +
        "000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000" +
        "000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000" +
        "000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000" +
        "000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000" +
        "000000000000000200000000000000000000000000000000000000000000000000000000000000000000000000000000" +
        "00000000000000000000000000003c000000000000000000000000000000000000000000000000000000000000000000" +
        "000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000" +
        "000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000" +
        "000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000" +
        "000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000" +
        "000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000" +
        "000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000" +
        "000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000" +
        "000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000" +
        "000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000" +
        "000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000" +
        "000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000" +
        "000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000" +
        "000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000" +
        "000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000" +
        "0000c0000000000000000020000000000000000000000000000000000000000000000000000000000000000000000000" +
        "000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000" +
        "000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000" +
        "000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000" +
        "000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000" +
        "000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000" +
        "000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000" +
        "000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000" +
        "000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000" +
        "000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000" +
        "000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000" +
        "000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000" +
        "000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000" +
        "000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000" +
        "000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000" +
        "000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000" +
        "000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000" +
        "0000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000f0" +
        "ff0f00000000000060000000000000000000000000000000000000000000000000000000000000000000000000000000" +
        "000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000" +
        "000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000" +
        "000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000" +
        "000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000" +
        "00000000000000000000000000");

    /** blockIndex → 掉落种类（0=空 1=STATIC 2=PROGRAM 3=UNSUPPORTED）（1166 字节，十六进制常量 + 类初始化解码）。 */
    static final byte[] LOOT_KIND = hexToBytes(
        "010201010102010101010101020101010101010001010101010201010102020102010101010201010101020101010101" +
        "010201010101010001010001010201010101020101010201010101010102010101010101020201010101010101010101" +
        "010102010101010202010101010101010101010101010101010101010102010101010202010101010101020101010101" +
        "010001010101010101010101010102010201010100020200010201010102010101010101020101010101010101010101" +
        "010101010101010102020101010101010201010102010101020001020101010101010203010102010101010101010101" +
        "010102010101020101010101010101010101020101010101010102010102010201020201010101010101010101010101" +
        "010201010102010101010101020101010101010201010101010101010101020101010101010101010101010301020101" +
        "010102010101010202020101010101010102010101010101010101010101010101000000010102010101010101010101" +
        "010203010101010201010102010101010101010101020101010201010102010101020101010201020201010101010101" +
        "010101010102020101010101010101010101010101010101010101010101010101010101010101010102010101000101" +
        "020101010201010101010102010101010101010101010201020001020101000102020101010101010101010101010202" +
        "010101010101010101010101010201010102020101010101010101010101010101020201010101010101010101010101" +
        "020101010201010102010101020101010101010202010101020101020101010301020101010101010102010101020101" +
        "010201010101010201010102010101010101020101010101010101010102020101010101010101010101010101010101" +
        "010102030101010102010101010101020102010101020101010101010201010101010102020101010202010101010102" +
        "010101010101010100020201010101010201010102010101010102010101020101010201010201010201010102010101" +
        "010101010101010101010101010101010101010101010101010101010101010101010101010102010102010101020102" +
        "020101010101010101010101010102010101010201010101010102020101010101010202010101010102010101010101" +
        "010101010102010101010100010201010102010102010102010101010101010102020101020101010101010101010101" +
        "020101020101020101020102010101010101010101010101020101010201010101010102010101010101010201010101" +
        "010201010101010101010101010101010101010101010101010101000001020101020102010101000001020101010101" +
        "010101010101010201010102010101020201010100010102010101010101010101010102010101010101000101010101" +
        "010102030101010102010101010101010203010101010201010101010101010102030101010102010101010101010102" +
        "030101010102010101010101010102030101010102010102020102010202010101010101010101010101020101010102" +
        "0201010101010101010101010101");

    /** blockIndex → LOOT_REASONS 下标（仅 UNSUPPORTED）（1166 项，十六进制常量 + 类初始化解码为 short[]）。 */
    static final short[] LOOT_REASON_INDEX = hexToShorts(
        "000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000" +
        "000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000" +
        "000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000" +
        "000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000" +
        "000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000" +
        "000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000" +
        "000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000" +
        "000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000" +
        "000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000" +
        "000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000" +
        "000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000" +
        "000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000" +
        "000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000" +
        "000000000000000000000000000000000000000000000000000000000000000000000000000000010000000000000000" +
        "000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000" +
        "000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000" +
        "000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000" +
        "000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000" +
        "000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000" +
        "000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000" +
        "000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000" +
        "000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000" +
        "000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000" +
        "000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000" +
        "000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000" +
        "000000000000000000000000000000020000000000000000000000000000000000000000000000000000000000000000" +
        "000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000" +
        "000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000" +
        "000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000" +
        "000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000" +
        "000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000" +
        "000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000" +
        "000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000" +
        "000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000" +
        "000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000" +
        "000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000" +
        "000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000" +
        "000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000" +
        "000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000" +
        "000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000" +
        "000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000" +
        "000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000" +
        "000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000" +
        "000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000" +
        "000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000" +
        "000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000" +
        "000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000" +
        "000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000" +
        "00000000000000000000000000000000000000000000000000000000");

    /** blockIndex → STATIC_* 切片起点（长度 BLOCK_COUNT+1，末位哨兵）（1167 项，十六进制常量 + 类初始化解码为 short[]）。 */
    static final short[] STATIC_START = hexToShorts(
        "000000010001000200030004000400050006000700080009000a000a000b000c000d000e000f00100010001100120013" +
        "0014001500150016001700180018001800190019001a001b001c001d001d001e001f0020002100210022002300240025" +
        "00260027002700280029002a002b002c002c002d002e002e002e002f002f003000310032003300330034003500360036" +
        "003700380039003a003b003c003c003d003e003f00400041004200420042004300440045004600470048004800480049" +
        "004a004b004c004c004d004e004f005000500050005100520053005400550055005600570057005700580059005a005b" +
        "005c005c005d005d005d005e005e005f006000610062006200620063006400650066006700680068006900690069006a" +
        "006b006c006c006c006d006d006d006d006d006e006f006f007000700071007100720072007300740075007500750075" +
        "0075007600760077007800790079007a007b007c007d007e007f007f0080008100820083008400850086008600870088" +
        "0089008a008b008c008d008e008f0090009100910091009200930094009500960097009700980099009a009a009b009c" +
        "009d009d009d009e009e009f00a000a100a200a300a400a400a400a500a600a600a700a800a900aa00ab00ac00ad00ae" +
        "00af00b000b100b100b200b300b400b400b500b600b700b800b900ba00bb00bc00bd00be00bf00bf00c000c100c200c3" +
        "00c400c500c600c600c700c800c800c900c900ca00ca00ca00cb00cc00cd00ce00cf00d000d000d000d100d200d300d4" +
        "00d500d600d600d700d800d900d900da00db00dc00dd00de00df00df00e000e100e200e300e400e500e500e600e700e7" +
        "00e800e800e800e800e900e900e900e900e900ea00ea00ea00ea00eb00eb00eb00eb00ec00ec00ec00ec00ed00ed00ee" +
        "00ef00f000f100f100f200f300f400f500f500f500f500f600f700f800f900fa00fb00fc00fc00fd00fe00ff01000101" +
        "01020103010401050106010701080109010a010b010b010b010b010c010d010d010e010f011001110112011301140115" +
        "011601170117011701180119011a011b011b011c011d011e011e011e011e011f011f011f012001210122012301230123" +
        "0123012401240124012401240124012501260127012701280129012a012a012b012b012b012c012d012e012f01300131" +
        "013101310132013301340135013501350136013701380139013a013b013b013b013c013d013e013f013f014001410142" +
        "0143014401450145014601460146014601460146014601460146014601460147014801490149014a014b014c014c014d" +
        "014e014e014f015001510151015201530154015501560157015701580159015a015b015c015d015e015f016001610161" +
        "016101610161016201620163016401640165016501650166016701680169016a016b016b016b016c016d016e016f016f" +
        "016f017001710172017301740175017501750176017701780179017a017a017b017c017d017d017d017e017f01800181" +
        "018201830183018301840185018601870188018901890189018a018b018c018d018e018f018f018f0190019101920193" +
        "01940194019501960197019701980199019a019a019b019c019d019d019e019f01a001a101a201a201a201a201a301a4" +
        "01a501a501a601a701a701a801a901aa01aa01ab01ab01ac01ad01ae01af01af01b001b101b101b201b301b401b401b4" +
        "01b501b501b501b601b701b801b901ba01ba01bb01bc01bd01bd01be01bf01c001c101c201c301c301c401c501c601c7" +
        "01c801c901ca01cb01cc01cd01cd01cd01ce01cf01d001d101d201d301d301d301d401d501d601d701d801d901da01db" +
        "01dc01dd01de01de01de01df01e001e101e201e201e301e401e401e501e501e601e601e701e701e801e901ea01ea01eb" +
        "01ec01ed01ee01ef01f001f001f101f201f301f401f501f601f601f601f701f801f901f901f901fa01fb01fc01fd01fe" +
        "01fe01ff01ff01ff02000201020202030204020402040204020502060207020802090209020a020b020c020c020d020e" +
        "020f02100211021102120213021402140215021602170217021802190219021a021b021b021c021d021e021e02200222" +
        "022402260228022a022c022e02300232023402360238023a023c023e02400242024402460248024a024c024e02500252" +
        "025402560258025a025c025e0260026202640266026802680269026a026b026b026c026d026d026e026f027002700271" +
        "027102710272027302740275027602770277027702780279027a027b027c027c027d027e027f02800280028102820283" +
        "02840285028602860286028702880289028a028b028c028c028c028d028e028f02900291029102920293029402940294" +
        "02950296029702980299029a029a029b029c029d029d029e029e029f029f02a002a102a202a202a302a402a402a502a6" +
        "02a602a702a802a902a902a902a902a902a902a902a902a902a902a902aa02ab02ac02ad02ae02ae02ae02af02b002b1" +
        "02b202b202b302b402b402b502b602b602b702b802b802b902b902ba02bb02bb02bc02bd02be02bf02c002c002c102c2" +
        "02c302c302c402c502c602c602c702c802c902ca02cb02cc02cc02cd02ce02cf02d002d102d202d302d302d402d502d6" +
        "02d702d802d802d902da02db02dc02dd02de02df02e002e102e202e302e402e502e602e702e802e902ea02eb02ec02ed" +
        "02ee02ef02f002f102f102f102f202f202f202f202f202f202f202f202f302f402f402f402f502f502f602f702f802f9" +
        "02f902fa02fb02fb02fc02fc02fc02fd02fd02fe02ff0300030003010302030203020302030203030303030303040305" +
        "03050306030703080309030a030b030c030d030e030f031003100311031203130314031503160316031703180319031a" +
        "031b031c031d031d031d031e031f0320032103210322032303240325032603270328032803280329032a032b032c032c" +
        "032d032e032f0330033103320333033403350335033503360337033803390339033a033b033c033d033e033f03400341" +
        "03410341034203430344034503450346034703480349034a034b034c034d034d034d034e034f03500351035103520353" +
        "03530353035403540355035503550356035703580359035a035b035b035b035c035d035e035f035f0360036103620363" +
        "0363036303640365036603670368036903690369036a036b036c036d036e");

    /** STATIC 配方 → DROP_MATERIALS 下标（878 项，十六进制常量 + 类初始化解码为 short[]）。 */
    static final short[] STATIC_MAT = hexToShorts(
        "000000020003000400050006000700080009000a000c000d0004000a000e000f00100011001200130014001600170018" +
        "001a001b001c001d001e0020002100220023002500260027001c00280029002b002c00220029002d002e002f00300033" +
        "003400340035003700380039003a003b003c003d003e003f004100420039003f00430048004a004b004c004d004e004f" +
        "0050004800510044004600470052005300550056005700580059005a005b005c0053005d005e006000f3006100640065" +
        "0062006600680069006a006b006c006d006e006f0066007000f400710072007300790074007600770078007a007c007d" +
        "007e007f0080008100820083008400860087007e008400880089008a008b008c008d008e008f00900091009200930094" +
        "009500980099009b009a009c009d009f00a000a100a300a402c600a600a800a900aa00ab00ac00ad00af00b000b100b2" +
        "00b100b300b400b500b600b700b800b900ba00bb00bb00bc00be00bf00c000c100c201c400c300c400c500c600c700c9" +
        "00ca00cb00c100c700cc00cd00cf00d000d200d400d600d700d800d900da00db00dc00d400dd00de00df00e000e200e3" +
        "00e400e500e600e700e800e900ea00ec00ed00e400ea00ee00ef00f100f200f300f400f600f700f8009d00fb00fc00f9" +
        "009a010201100262026400ff010000fd010101030102010401060107010801080109010a010b010b010c010d010e010f" +
        "0111011001120113011401170118011501dd0119011a011b011c011d011e012001210122012301250126010800f60128" +
        "0129012c012b012d0131026201330135013601080138013a013b013c013d013e013f0140013801410142014401450146" +
        "014701480149014a0142014b014c014d014e014f01510150015200f70153015401550264015701580159015a015c015d" +
        "015e015f0160016101620163016401660167015e0164016801690169016a016b016c0078016f01700172017401750176" +
        "017701780179017a0172017b017c017e017f01800181018201830184017c01850186017101880189018a018c018d018e" +
        "018f019001910192018a019301940195019601980199019a019b019c019d019e0196019f01a001a101a301a401a501a6" +
        "01a701a801aa01ab01ac01ae01af01a501ac01b001bb01bc01b301b501b601b901ba01b701bd01c101c201bf01be0108" +
        "01c601c801c901c5025901cb01c301c401cc01cd01cf01d001d101d201d301d401d501d601d701d901da01d101d701db" +
        "01dc01dd01de01df01e001e201e301e401e501e601e701e801e901e001ea01eb01ec01ed01ee01ef01f001f101f301f4" +
        "01f501f601f801f901fa01fb01fd01ff020002010202020302040205020602070209020a02010207020b020c020f020f" +
        "02100212021302140215021602180219021a0210021b021c021f021f0108022002220224022502260229022a0227022b" +
        "022c022e022f0230023202330234023602370239023a023c023d023e012c0008012c0010012c001a012c001b012c001c" +
        "012c003d012c005a012c006d012c0071012c0082012c0099012c00b3012c00c0012c00c5012c00df012c00e8012c00f5" +
        "012c0127012c012b012c0162012c0188012c01a9012c01d5012c01df012c01e9012c01eb012c0205012c021a012c023e" +
        "012c0271012c027d012c02b4012c02e6012c02f8012c02fd012c0358012c035b00780240024102440242024702480249" +
        "024b024d024e024f0250025102520253024b0254025502560258025a025b025c025e025f026102630265026a026c026d" +
        "026e026f02700271027402750272027602770279027a027b027c027d026a027e02670268026902690266027f02800283" +
        "02840281028602870289028a028c028d028e0290029102920292029302940295029602970299029a029c029d029f02a0" +
        "02a202a402a802a602a702a802a902a902aa02ab02ac02ae02af02b002b102b202b302b402b502b602b802b902b002b6" +
        "02ba02bc00a102c002c102be02c202c302c502bd02c702c802c902ca02cb02cc02cd02ce02cf02d002d102d202d302d4" +
        "02d502d602d702d802d902da02db02dc02dd02de02e102e202e302e502e602e702e802c602e900f802ea02ed02ee02eb" +
        "02f002f102f302e502f402f602f702f802f902fa01c402fb02fc02fd02fe02ff03010302030302f902ff030400780305" +
        "0306030703080309030a030c030d030e030f03110312031303140315031603170319031a031b031c031e031f03200321" +
        "0322032303240325032603280329032a032b032d032e032f033003310332033303340336033703380339033b033c033d" +
        "033e033f03400341034203440345034603470349034a034c034f03510352035303540355035603570358034f0359035b" +
        "035c035c035d035f036003610362036303640365035d036603670367");

    /** STATIC 配方 → 数量（878 项，十六进制常量 + 类初始化解码为 short[]）。 */
    static final short[] STATIC_COUNT = hexToShorts(
        "000100010001000100010001000100010001000100010001000100010001000100010001000200010001000100010001" +
        "000100010001000100010001000100010001000100010001000100010001000100010001000100010001000100010001" +
        "000100010001000100010001000100010001000100010001000100010001000100010001000100010001000100010001" +
        "000100010001000100010001000100010001000100010001000100010001000100010001000100030001000100010001" +
        "000100010001000100010001000100010001000100010001000100010001000100020001000100010001000100010001" +
        "000100010001000100010001000100010001000100010001000100010001000100010001000100010001000100010001" +
        "000100040001000100010001000100010001000100010001000100010001000100010001000100010001000100010001" +
        "000100010001000100010001000100010001000100010001000100010001000100010001000100010001000100010001" +
        "000100010001000100010001000100010001000100010001000100010001000100010001000100010001000100010001" +
        "000100010001000100010001000100010001000100010001000100010001000100010001000100010001000100010001" +
        "000100010001000100010001000100010001000100010001000100010001000100010001000100010001000100010001" +
        "000100010001000100010001000100010008000100010001000100010001000100010001000100010001000100010001" +
        "000100010001000100010001000100010001000100010001000100010001000100010001000100010001000100010001" +
        "000100010001000100010001000100010001000100010001000100010001000100010001000100010001000100010001" +
        "000100010001000100010001000100010001000100010001000100010001000100010001000100010001000100010001" +
        "000100010001000100010001000100010001000100010001000100010001000100010001000100010001000100010001" +
        "000100010001000100010001000100010001000100010001000100010001000100010001000100010001000100010001" +
        "000100010001000100010001000100010001000100010001000100010001000100010001000100010001000100010001" +
        "000100010001000100010001000100010001000100010001000100010001000100010001000100010001000100010001" +
        "000100010001000100010001000100010001000100010001000100010001000100010001000100010001000100010001" +
        "000100010001000100010001000100010001000100010001000100010001000100010001000100010001000100010001" +
        "000100010001000100010001000100010001000100010001000100010001000100010001000100010001000100010001" +
        "000100010001000100010001000100010001000100010001000100010001000100010001000100010001000100010001" +
        "000100010001000100010001000100010001000100010001000100010001000100010001000100010001000100010001" +
        "000100010001000100010001000100010001000100010001000100010001000100010001000100010001000100010001" +
        "000100010001000100010001000100010001000100010001000100010001000100010001000100010001000100010001" +
        "000100010001000100010001000100010001000100010001000100010001000100010001000100010001000100010001" +
        "000100010001000100010001000100010001000100010001000100010001000100010001000100010001000100010001" +
        "000100010001000100010001000100010001000100010001000100010001000100010001000100010001000100010001" +
        "000100040001000100010001000100010001000100010001000100010001000100010001000100010001000100010001" +
        "000100010001000100010001000100010001000100010001000100010001000100010001000100010001000100010001" +
        "000100010001000100010001000100010001000100010001000100010001000100010001000100010001000100010001" +
        "000100010001000100010001000100010001000100010001000100010001000100010001000100010001000100010001" +
        "000100010001000100010001000100010001000100010001000100010001000100010001000100010001000100010001" +
        "000100010001000100010001000100010001000100010001000100010001000100010001000100010001000100010001" +
        "000100010001000100010001000100010001000100010001000100010001000100010001000100010001000100010001" +
        "00010001000100010001000100010001000100010001000100010001");

    /** blockIndex → 掉落程序池切片起点（末位哨兵）（1167 项，十六进制常量 + 类初始化解码为 short[]）。 */
    static final short[] PROG_POOL_START = hexToShorts(
        "000000000001000100010001000300030003000300030003000300040004000400040004000400040004000400040004" +
        "00040004000500050005000500060007000700090009000900090009000a000a000a000a000a000b000b000b000b000b" +
        "000b000b000c000c000c000c000c000c000c000c000c000c000c000c000e000e000e000e000e000f000f000f000f0011" +
        "001100110011001100110011001200120012001200120012001200130014001400140014001400140014001400140014" +
        "001400140014001500150015001500150016001700170017001700170017001700170017001700170017001700170017" +
        "001700170017001700170017001800180018001800180019001a001a001a001a001a001a001a001b001b001b001b001b" +
        "001b001b001b001b001b001b001b001b001b001b001b001b001b001b001b001c001c001e001e001e001e001e001f0020" +
        "002000200021002100210021002300230023002300230023002300240024002400240024002400240024002400240024" +
        "002400240024002400240024002400240024002500260026002600260026002600260027002700270027002800280028" +
        "0028002900290029002b002b002b002b002b002b002b002c002c002c002c002d002d002d002d002d002d002d002d002d" +
        "002d002d002d002e002e002e002e002f002f002f002f002f002f002f002f002f002f002f002f00300030003000300030" +
        "003000300030003100310031003200320033003300340035003500350035003500350035003500350035003500350035" +
        "0035003500360036003600360039003900390039003900390039003a003a003a003a003a003a003a003b003b003b003b" +
        "003b003b003b003b003b003b003b003c003c003c003c003c003c003c003c003c003c003c003c003c003c003c003d003d" +
        "003d003d003d003e003e003e003e003e003f004000410041004100410041004100410041004200420042004200420042" +
        "004200420042004200420042004200420042004200420042004200420042004300430043004300430043004300430043" +
        "004300430044004400440044004400440045004500450045004600460046004600460046004600460046004600480048" +
        "004800480049004900490049004a004a004a004a004b004b004b004b004c004c004d004e004e004e004e004e004e004e" +
        "004e004e004e004e004e004e004f00500050005000500050005000500050005000500050005000500050005000500050" +
        "005000500050005000500050005000500050005000500050005000500050005000500050005100510051005100510051" +
        "005100520052005200520054005400540054005400540054005500550055005500550055005500550055005500550056" +
        "005600580058005800590059005900590059005a005b005b005b005b005b005b005b005b005b005b005b005b005b005c" +
        "005d005d005d005d005d005d005d005d005d005d005d005d005d005d005e005e005e005e005f00600060006000600060" +
        "006000600060006000600060006000600060006000610062006200620062006200620062006200620062006200620062" +
        "006200630063006300630064006400640064006500650065006500660066006600660066006600660067006800680068" +
        "0068006900690069006a006a006a006a006a006a006b006b006b006b006b006b006b006b006c006c006c006c006d006d" +
        "006d006d006e006e006e006e006e006e006f006f006f006f007200720072007200720072007200730073007300730073" +
        "007300730073007300730073007400750075007500750075007500750075007500750075007500750075007500750075" +
        "0075007500750076007600760076007600760077007700770077007700770077007800780079007900790079007b007b" +
        "007b007b007b007b007b007c007c007c007c007c007c007c007d007e007e007e007e007f008000800080008000800080" +
        "008100810081008100810081008100810081008100820083008300830083008300830084008400840084008500850085" +
        "00850085008500860086008600860087008700870087008800880088008900890089008a008a008a008a008d008d008d" +
        "008d008d008d008d008d008d008d008d008d008d008d008d008d008d008d008d008d008d008d008d008d008d008d008d" +
        "008d008d008d008d008d008d008d008d008d008d008d008d008d008d008d008e008e008e008f008f008f008f00900090" +
        "009100920092009200920092009200920092009200920092009200920092009300930093009300930094009400940094" +
        "009400940094009500960096009600960096009600960097009800980098009800980098009900990099009900990099" +
        "009900990099009900990099009a009a009a009a009a009a009a009a009b009b009b009b009c009c009c009d009d009d" +
        "009e009e009e009e009e009e009e009e009e009f00a000a000a000a100a100a100a100a100a100a100a100a100a100a1" +
        "00a100a200a200a200a300a300a300a400a400a400a500a500a600a600a600a600a600a600a600a600a600a600a600a6" +
        "00a600a700a700a700a700a900a900a900a900a900a900a900aa00aa00aa00aa00aa00aa00aa00aa00ab00ab00ab00ab" +
        "00ab00ab00ac00ac00ac00ac00ac00ac00ac00ac00ac00ac00ac00ac00ac00ac00ac00ac00ac00ac00ac00ac00ac00ac" +
        "00ac00ac00ac00ac00ac00ac00ac00ad00ad00ad00af00af00b100b100b100b100b100b100b100b200b200b200b200b2" +
        "00b200b200b200b200b200b200b200b200b300b300b300b300b400b400b400b400b500b600b600b600b600b600b600b6" +
        "00b700b700b700b700b700b700b700b700b700b700b700b700b800b800b800b800b800b800b800b800b800b800b800b8" +
        "00b800b800b800b900b900b900b900b900b900ba00ba00ba00ba00ba00ba00ba00ba00bb00bb00bb00bb00bb00bb00bc" +
        "00bc00bc00bc00bc00bc00bc00bc00bc00bc00bd00bd00bd00bd00bd00bd00be00be00be00be00be00be00be00be00be" +
        "00bf00bf00bf00bf00bf00bf00c000c000c000c000c000c000c000c000c000c100c100c100c100c100c100c200c200c2" +
        "00c300c400c400c600c600c700c800c800c800c800c800c800c800c800c800c800c800c800c800c900c900c900c900c9" +
        "00ca00cb00cb00cb00cb00cb00cb00cb00cb00cb00cb00cb00cb00cb00cb");

    /** pool → group 切片起点（203 项，十六进制常量 + 类初始化解码为 int[]）。 */
    static final int[] POOL_GROUP_START = hexToInts(
        "000000000000000100000002000000030000000400000005000000060000000700000008000000090000000a0000000b" +
        "0000000c0000000d0000000e0000000f0000001000000011000000120000001300000014000000150000001600000017" +
        "00000018000000190000001a0000001b0000001c0000001d0000001e0000001f00000020000000210000002200000023" +
        "0000002400000025000000260000002700000028000000290000002a0000002b0000002c0000002d0000002e0000002f" +
        "000000300000003100000032000000330000003400000035000000360000003700000038000000390000003a0000003b" +
        "0000003c0000003d0000003e0000003f0000004000000041000000420000004300000044000000450000004600000047" +
        "00000048000000490000004a0000004b0000004c0000004d0000004e0000004f00000050000000510000005200000053" +
        "0000005400000055000000560000005700000058000000590000005a0000005b0000005c0000005d0000005e0000005f" +
        "000000600000006100000062000000630000006400000065000000660000006700000068000000690000006a0000006b" +
        "0000006c0000006d0000006e0000006f0000007000000071000000720000007300000074000000750000007600000077" +
        "00000078000000790000007a0000007b0000007c0000007d0000007e0000007f00000080000000810000008200000083" +
        "0000008400000085000000860000008700000088000000890000008a0000008b0000008c0000008d0000008e0000008f" +
        "000000900000009100000092000000930000009400000095000000960000009700000098000000990000009a0000009b" +
        "0000009c0000009d0000009e0000009f000000a0000000a1000000a2000000a3000000a4000000a5000000a6000000a7" +
        "000000a8000000a9000000aa000000ab000000ac000000ad000000ae000000af000000b0000000b1000000b2000000b3" +
        "000000b4000000b5000000b6000000b7000000b8000000b9000000ba000000bb000000bc000000bd000000be000000bf" +
        "000000c0000000c1000000c2000000c3000000c4000000c5000000c6000000c7000000c8000000c9000000ca");

    /** pool → group 切片终点（独占）（203 项，十六进制常量 + 类初始化解码为 int[]）。 */
    static final int[] POOL_GROUP_END = hexToInts(
        "0000000100000002000000030000000400000005000000060000000700000008000000090000000a0000000b0000000c" +
        "0000000d0000000e0000000f000000100000001100000012000000130000001400000015000000160000001700000018" +
        "000000190000001a0000001b0000001c0000001d0000001e0000001f0000002000000021000000220000002300000024" +
        "00000025000000260000002700000028000000290000002a0000002b0000002c0000002d0000002e0000002f00000030" +
        "0000003100000032000000330000003400000035000000360000003700000038000000390000003a0000003b0000003c" +
        "0000003d0000003e0000003f000000400000004100000042000000430000004400000045000000460000004700000048" +
        "000000490000004a0000004b0000004c0000004d0000004e0000004f0000005000000051000000520000005300000054" +
        "00000055000000560000005700000058000000590000005a0000005b0000005c0000005d0000005e0000005f00000060" +
        "0000006100000062000000630000006400000065000000660000006700000068000000690000006a0000006b0000006c" +
        "0000006d0000006e0000006f000000700000007100000072000000730000007400000075000000760000007700000078" +
        "000000790000007a0000007b0000007c0000007d0000007e0000007f0000008000000081000000820000008300000084" +
        "00000085000000860000008700000088000000890000008a0000008b0000008c0000008d0000008e0000008f00000090" +
        "0000009100000092000000930000009400000095000000960000009700000098000000990000009a0000009b0000009c" +
        "0000009d0000009e0000009f000000a0000000a1000000a2000000a3000000a4000000a5000000a6000000a7000000a8" +
        "000000a9000000aa000000ab000000ac000000ad000000ae000000af000000b0000000b1000000b2000000b3000000b4" +
        "000000b5000000b6000000b7000000b8000000b9000000ba000000bb000000bc000000bd000000be000000bf000000c0" +
        "000000c1000000c2000000c3000000c4000000c5000000c6000000c7000000c8000000c9000000ca000000cb");

    /** group → leaf 切片起点（203 项，十六进制常量 + 类初始化解码为 int[]）。 */
    static final int[] GROUP_LEAF_START = hexToInts(
        "000000000000000100000002000000030000000400000005000000060000000700000008000000090000000a0000000b" +
        "0000000c0000000e0000000f000000100000001100000012000000130000001400000015000000160000001700000018" +
        "000000190000001a0000001b0000001c0000001d0000001e0000001f0000002000000021000000220000002300000024" +
        "00000025000000260000002700000028000000290000002a0000002b0000002c0000002d0000002e0000002f00000030" +
        "0000003100000032000000330000003400000035000000360000003700000038000000390000003a0000003b0000003c" +
        "0000003d0000003e0000003f000000400000004100000042000000430000004400000045000000460000004700000048" +
        "000000490000004b0000004c0000004d0000004f00000050000000510000005200000053000000540000005500000056" +
        "0000005700000058000000590000005a0000005b0000005c0000005d0000005e0000005f000000600000006100000062" +
        "000000630000006400000065000000660000006700000068000000690000006a0000006b0000006c0000006d0000006e" +
        "0000006f000000700000007100000072000000730000007400000075000000760000007700000078000000790000007a" +
        "0000007b0000007c0000007d0000007e0000007f0000008000000081000000820000008300000084000000890000008a" +
        "0000008b0000008c0000008d0000008e0000008f00000090000000910000009200000093000000940000009500000096" +
        "0000009700000098000000990000009a0000009b0000009c0000009d0000009e0000009f000000a0000000a1000000a2" +
        "000000a3000000a4000000a5000000a6000000a7000000a8000000a9000000aa000000ab000000ac000000bc000000bd" +
        "000000be000000bf000000c0000000c1000000c2000000c3000000c4000000c5000000c6000000c7000000c8000000c9" +
        "000000ca000000cb000000cc000000cd000000ce000000cf000000d0000000d1000000d2000000d3000000d4000000d5" +
        "000000d6000000d7000000d8000000d9000000da000000dc000000dd000000de000000df000000e0000000e1");

    /** group → leaf 切片终点（独占）（203 项，十六进制常量 + 类初始化解码为 int[]）。 */
    static final int[] GROUP_LEAF_END = hexToInts(
        "0000000100000002000000030000000400000005000000060000000700000008000000090000000a0000000b0000000c" +
        "0000000e0000000f00000010000000110000001200000013000000140000001500000016000000170000001800000019" +
        "0000001a0000001b0000001c0000001d0000001e0000001f000000200000002100000022000000230000002400000025" +
        "000000260000002700000028000000290000002a0000002b0000002c0000002d0000002e0000002f0000003000000031" +
        "00000032000000330000003400000035000000360000003700000038000000390000003a0000003b0000003c0000003d" +
        "0000003e0000003f00000040000000410000004200000043000000440000004500000046000000470000004800000049" +
        "0000004b0000004c0000004d0000004f0000005000000051000000520000005300000054000000550000005600000057" +
        "00000058000000590000005a0000005b0000005c0000005d0000005e0000005f00000060000000610000006200000063" +
        "0000006400000065000000660000006700000068000000690000006a0000006b0000006c0000006d0000006e0000006f" +
        "000000700000007100000072000000730000007400000075000000760000007700000078000000790000007a0000007b" +
        "0000007c0000007d0000007e0000007f0000008000000081000000820000008300000084000000890000008a0000008b" +
        "0000008c0000008d0000008e0000008f0000009000000091000000920000009300000094000000950000009600000097" +
        "00000098000000990000009a0000009b0000009c0000009d0000009e0000009f000000a0000000a1000000a2000000a3" +
        "000000a4000000a5000000a6000000a7000000a8000000a9000000aa000000ab000000ac000000bc000000bd000000be" +
        "000000bf000000c0000000c1000000c2000000c3000000c4000000c5000000c6000000c7000000c8000000c9000000ca" +
        "000000cb000000cc000000cd000000ce000000cf000000d0000000d1000000d2000000d3000000d4000000d5000000d6" +
        "000000d7000000d8000000d9000000da000000dc000000dd000000de000000df000000e0000000e1000000e2");

    /** leaf → DROP_MATERIALS 下标（226 项，十六进制常量 + 类初始化解码为 short[]）。 */
    static final short[] LEAF_MAT = hexToShorts(
        "0001000802bb000b001501b1024a001a02bb001f0024002a0031003200320036003d02bb00400049004a004500540055" +
        "006300670068006d00740075007501300130007b008202bb008500960097009e00a200a500a7005f00ae0260028500bd" +
        "00c800ce00d100d300d500d600e100e802bb001900eb00f002bb00fa0260016d026600fe01050116011f0124034e012b" +
        "02bb0132012e012f0134012a01370139013a014301440156015b016202bb0165016d034e034e016e01730174017d017e" +
        "0187018b018c0197019801a202bb01a901ad01b201b101b401b801c001c7013201ca01ce01d502bb001901d801e101e2" +
        "01f201f701fc01fe020502bb0208020d020e021102120217021e021e021e021e021d021d02230228022d023102350238" +
        "023b023f023f022102430246024a024c024d0257025d026b026c0271027302780266028202850288028b0245028f034e" +
        "0298029b029e02a102a402a402a402a402a402a402a402a402a302a302a302a302a302a302a302a502ad02b402bb02b7" +
        "02bf02c402df02e002e0034e034e02e402ec02ef02f202f202f50300030b03100318031d0327032c0335033a03430348" +
        "034b034b034d034e034e03500351035a035e035f");

    /** leaf → 函数程序切片起点（226 项，十六进制常量 + 类初始化解码为 int[]）。 */
    static final int[] LEAF_FN_START = hexToInts(
        "000000000000000000000000000000010000000200000003000000040000000500000005000000060000000600000007" +
        "000000080000000800000008000000080000000800000008000000090000000a0000000a0000000d0000000e0000000e" +
        "00000011000000120000001200000015000000170000001a0000001a0000001a0000001a0000001a0000001a0000001a" +
        "0000001b0000001c0000001c0000001d0000001e0000001f000000200000002000000020000000200000002100000023" +
        "0000002300000024000000250000002600000027000000270000002a0000002a0000002a0000002b0000002b0000002c" +
        "0000002d0000002e0000002f000000300000003100000032000000330000003400000035000000350000003600000036" +
        "000000360000003700000038000000380000003a0000003b0000003b0000003b0000003b0000003e0000003e00000041" +
        "000000410000004100000041000000420000004300000044000000440000004400000048000000480000004b0000004b" +
        "0000004e0000004e0000004e000000510000005100000054000000540000005500000055000000560000005800000060" +
        "000000610000006200000063000000640000006500000066000000660000006600000067000000670000006800000068" +
        "0000006b0000006b0000006c0000006c0000006c0000006c0000006d0000006e0000006e0000006f0000006f00000072" +
        "000000760000007700000078000000790000007a0000007b0000007b0000007c0000007d0000007e0000007f00000080" +
        "000000810000008200000082000000820000008200000083000000840000008c0000008c0000008f0000009000000091" +
        "0000009100000094000000960000009700000098000000990000009a000000a1000000a1000000a2000000a4000000a7" +
        "000000a7000000a8000000a9000000aa000000ab000000ac000000ad000000ae000000af000000b0000000b1000000b2" +
        "000000b3000000b4000000b5000000b6000000b7000000b8000000b9000000ba000000ba000000ba000000ba000000bb" +
        "000000bc000000bd000000be000000be000000be000000be000000be000000be000000be000000bf000000c0000000c0" +
        "000000c0000000c0000000c1000000c1000000c2000000c2000000c3000000c3000000c4000000c4000000c5000000c5" +
        "000000c6000000c6000000c6000000c6000000c6000000c6000000c6000000c9000000cd000000cd");

    /** leaf → 函数程序切片终点（独占）（226 项，十六进制常量 + 类初始化解码为 int[]）。 */
    static final int[] LEAF_FN_END = hexToInts(
        "000000000000000000000001000000020000000300000004000000050000000500000006000000060000000700000008" +
        "0000000800000008000000080000000800000008000000090000000a0000000a0000000d0000000e0000000e00000011" +
        "000000120000001200000015000000170000001a0000001a0000001a0000001a0000001a0000001a0000001a0000001b" +
        "0000001c0000001c0000001d0000001e0000001f00000020000000200000002000000020000000210000002300000023" +
        "00000024000000250000002600000027000000270000002a0000002a0000002a0000002b0000002b0000002c0000002d" +
        "0000002e0000002f00000030000000310000003200000033000000340000003500000035000000360000003600000036" +
        "0000003700000038000000380000003a0000003b0000003b0000003b0000003b0000003e0000003e0000004100000041" +
        "0000004100000041000000420000004300000044000000440000004400000048000000480000004b0000004b0000004e" +
        "0000004e0000004e00000051000000510000005400000054000000550000005500000056000000580000006000000061" +
        "00000062000000630000006400000065000000660000006600000066000000670000006700000068000000680000006b" +
        "0000006b0000006c0000006c0000006c0000006c0000006d0000006e0000006e0000006f0000006f0000007200000076" +
        "0000007700000078000000790000007a0000007b0000007b0000007c0000007d0000007e0000007f0000008000000081" +
        "0000008200000082000000820000008200000083000000840000008c0000008c0000008f000000900000009100000091" +
        "00000094000000960000009700000098000000990000009a000000a1000000a1000000a2000000a4000000a7000000a7" +
        "000000a8000000a9000000aa000000ab000000ac000000ad000000ae000000af000000b0000000b1000000b2000000b3" +
        "000000b4000000b5000000b6000000b7000000b8000000b9000000ba000000ba000000ba000000ba000000bb000000bc" +
        "000000bd000000be000000be000000be000000be000000be000000be000000be000000bf000000c0000000c0000000c0" +
        "000000c0000000c1000000c1000000c2000000c2000000c3000000c3000000c4000000c4000000c5000000c5000000c6" +
        "000000c6000000c6000000c6000000c6000000c6000000c6000000c9000000cd000000cd000000d0");

    /** 函数 opcode（0=set替换 1=set累加 2=limit仅min 3=limit仅max 4=limit两端）（208 字节，十六进制常量 + 类初始化解码）。 */
    static final byte[] FN_OP = hexToBytes(
        "000000050500000000000000000000000000000000000200000000000000000000000300000000000000000000000000" +
        "000000000000000000040000000000000000000000000000000000000000000000000000000000030505050505050505" +
        "000000000000000000000000000000000000000000000000000000000000000000000000050505050505050500000000" +
        "000000000002000000000101010101010100000400000000000000000000000000000000000000000000000000000000" +
        "00000000000000000000000000000000");

    /** 函数参数 A（set 下界 / limit min）（208 项，十六进制常量 + 类初始化解码为 short[]）。 */
    static final short[] FN_A = hexToShorts(
        "000100020002000300030001000200020001000200020003000400020002000300040002000200030004fffa00000002" +
        "000300040001000200000002000200030002000100000002000200020002000200030004000100020002000000020002" +
        "000400040002000200020002000100020002000100020002000300040002000300040001000200040001000200030004" +
        "000200030004000200030004000200030004000200030004000100020003000000030003000300030003000300030003" +
        "000200020002000200020002000100020002000300040002000100020002000200030004000100020003000400010001" +
        "000100010001000200020002000200020002000200020002000300030003000300030003000300030002000300040002" +
        "0002000200030004fffa00000002000200040002000100010001000100010001ffff0002000200010002000300040002" +
        "000200020002000100020003000400050006000700080001000200030004000500060007000100020002000200020002" +
        "0002000200020002000200020002000300040001000200030004000200030004");

    /** 函数参数 B（set 上界 / limit max）（208 项，十六进制常量 + 类初始化解码为 short[]）。 */
    static final short[] FN_B = hexToShorts(
        "000200000000000000000002000000000002000000000000000000000000000000000000000000000000000200000000" +
        "000000000002000000010000000000000005000300090000000000000000000000000000000200000000000200000005" +
        "000900050000000000000000000200050004000400000000000000000000000000000002000000090000000000000000" +
        "000000000000000000000000000000000000000000000000000200000007000900000000000000000000000000000000" +
        "000000000000000000060004000200000000000000000000000200000000000000000000000000000000000000000000" +
        "000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000" +
        "000000000000000000020000000000000005000000000000000000000000000000000000000300050000000000000000" +
        "000000000000000000000000000000000000000000000000000000000000000000000000000200000000000000000000" +
        "0000000000000000000000000000000000000000000000000000000000000000");

    /** 函数参数：1 = uniform（闭区间 [A,B]），0 = 常量/二项（208 项，十六进制常量 + 类初始化解码为 short[]）。 */
    static final short[] FN_UNIFORM = hexToShorts(
        "000100000000000000000001000000000001000000000000000000000000000000000000000000000000000100000000" +
        "000000000001000000010000000000000001000100000000000000000000000000000000000100000000000100000001" +
        "000100010000000000000000000100010001000000000000000000000000000000000001000000010000000000000000" +
        "000000000000000000000000000000000000000000000000000100000001000000000000000000000000000000000000" +
        "000000000000000000010001000100000000000000000000000100000000000000000000000000000000000000000000" +
        "000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000" +
        "000000000000000000010000000000000001000000000000000000000000000000000000000100000000000000000000" +
        "000000000000000000000000000000000000000000000000000000000000000000000000000100000000000000000000" +
        "0000000000000000000000000000000000000000000000000000000000000000");

    /** 函数参数：二项分佈成功概率 p（vanilla BinomialDistributionGenerator 的 getFloat）（208 项）。 */
    static final float[] FN_P = {
        Float.intBitsToFloat(0x00000000), Float.intBitsToFloat(0x00000000), Float.intBitsToFloat(0x00000000), Float.intBitsToFloat(0x3F088889), Float.intBitsToFloat(0x3F088889), Float.intBitsToFloat(0x00000000),
        Float.intBitsToFloat(0x00000000), Float.intBitsToFloat(0x00000000), Float.intBitsToFloat(0x00000000), Float.intBitsToFloat(0x00000000), Float.intBitsToFloat(0x00000000), Float.intBitsToFloat(0x00000000),
        Float.intBitsToFloat(0x00000000), Float.intBitsToFloat(0x00000000), Float.intBitsToFloat(0x00000000), Float.intBitsToFloat(0x00000000), Float.intBitsToFloat(0x00000000), Float.intBitsToFloat(0x00000000),
        Float.intBitsToFloat(0x00000000), Float.intBitsToFloat(0x00000000), Float.intBitsToFloat(0x00000000), Float.intBitsToFloat(0x00000000), Float.intBitsToFloat(0x00000000), Float.intBitsToFloat(0x00000000),
        Float.intBitsToFloat(0x00000000), Float.intBitsToFloat(0x00000000), Float.intBitsToFloat(0x00000000), Float.intBitsToFloat(0x00000000), Float.intBitsToFloat(0x00000000), Float.intBitsToFloat(0x00000000),
        Float.intBitsToFloat(0x00000000), Float.intBitsToFloat(0x00000000), Float.intBitsToFloat(0x00000000), Float.intBitsToFloat(0x00000000), Float.intBitsToFloat(0x00000000), Float.intBitsToFloat(0x00000000),
        Float.intBitsToFloat(0x00000000), Float.intBitsToFloat(0x00000000), Float.intBitsToFloat(0x00000000), Float.intBitsToFloat(0x00000000), Float.intBitsToFloat(0x00000000), Float.intBitsToFloat(0x00000000),
        Float.intBitsToFloat(0x00000000), Float.intBitsToFloat(0x00000000), Float.intBitsToFloat(0x00000000), Float.intBitsToFloat(0x00000000), Float.intBitsToFloat(0x00000000), Float.intBitsToFloat(0x00000000),
        Float.intBitsToFloat(0x00000000), Float.intBitsToFloat(0x00000000), Float.intBitsToFloat(0x00000000), Float.intBitsToFloat(0x00000000), Float.intBitsToFloat(0x00000000), Float.intBitsToFloat(0x00000000),
        Float.intBitsToFloat(0x00000000), Float.intBitsToFloat(0x00000000), Float.intBitsToFloat(0x00000000), Float.intBitsToFloat(0x00000000), Float.intBitsToFloat(0x00000000), Float.intBitsToFloat(0x00000000),
        Float.intBitsToFloat(0x00000000), Float.intBitsToFloat(0x00000000), Float.intBitsToFloat(0x00000000), Float.intBitsToFloat(0x00000000), Float.intBitsToFloat(0x00000000), Float.intBitsToFloat(0x00000000),
        Float.intBitsToFloat(0x00000000), Float.intBitsToFloat(0x00000000), Float.intBitsToFloat(0x00000000), Float.intBitsToFloat(0x00000000), Float.intBitsToFloat(0x00000000), Float.intBitsToFloat(0x00000000),
        Float.intBitsToFloat(0x00000000), Float.intBitsToFloat(0x00000000), Float.intBitsToFloat(0x00000000), Float.intBitsToFloat(0x00000000), Float.intBitsToFloat(0x00000000), Float.intBitsToFloat(0x00000000),
        Float.intBitsToFloat(0x00000000), Float.intBitsToFloat(0x00000000), Float.intBitsToFloat(0x00000000), Float.intBitsToFloat(0x00000000), Float.intBitsToFloat(0x00000000), Float.intBitsToFloat(0x00000000),
        Float.intBitsToFloat(0x00000000), Float.intBitsToFloat(0x00000000), Float.intBitsToFloat(0x00000000), Float.intBitsToFloat(0x00000000), Float.intBitsToFloat(0x3D888889), Float.intBitsToFloat(0x3E088889),
        Float.intBitsToFloat(0x3E4CCCCD), Float.intBitsToFloat(0x3E888889), Float.intBitsToFloat(0x3EAAAAAB), Float.intBitsToFloat(0x3ECCCCCD), Float.intBitsToFloat(0x3EEEEEEF), Float.intBitsToFloat(0x3F088889),
        Float.intBitsToFloat(0x00000000), Float.intBitsToFloat(0x00000000), Float.intBitsToFloat(0x00000000), Float.intBitsToFloat(0x00000000), Float.intBitsToFloat(0x00000000), Float.intBitsToFloat(0x00000000),
        Float.intBitsToFloat(0x00000000), Float.intBitsToFloat(0x00000000), Float.intBitsToFloat(0x00000000), Float.intBitsToFloat(0x00000000), Float.intBitsToFloat(0x00000000), Float.intBitsToFloat(0x00000000),
        Float.intBitsToFloat(0x00000000), Float.intBitsToFloat(0x00000000), Float.intBitsToFloat(0x00000000), Float.intBitsToFloat(0x00000000), Float.intBitsToFloat(0x00000000), Float.intBitsToFloat(0x00000000),
        Float.intBitsToFloat(0x00000000), Float.intBitsToFloat(0x00000000), Float.intBitsToFloat(0x00000000), Float.intBitsToFloat(0x00000000), Float.intBitsToFloat(0x00000000), Float.intBitsToFloat(0x00000000),
        Float.intBitsToFloat(0x00000000), Float.intBitsToFloat(0x00000000), Float.intBitsToFloat(0x00000000), Float.intBitsToFloat(0x00000000), Float.intBitsToFloat(0x00000000), Float.intBitsToFloat(0x00000000),
        Float.intBitsToFloat(0x00000000), Float.intBitsToFloat(0x00000000), Float.intBitsToFloat(0x00000000), Float.intBitsToFloat(0x00000000), Float.intBitsToFloat(0x00000000), Float.intBitsToFloat(0x00000000),
        Float.intBitsToFloat(0x3D888889), Float.intBitsToFloat(0x3E088889), Float.intBitsToFloat(0x3E4CCCCD), Float.intBitsToFloat(0x3E888889), Float.intBitsToFloat(0x3EAAAAAB), Float.intBitsToFloat(0x3ECCCCCD),
        Float.intBitsToFloat(0x3EEEEEEF), Float.intBitsToFloat(0x3F088889), Float.intBitsToFloat(0x00000000), Float.intBitsToFloat(0x00000000), Float.intBitsToFloat(0x00000000), Float.intBitsToFloat(0x00000000),
        Float.intBitsToFloat(0x00000000), Float.intBitsToFloat(0x00000000), Float.intBitsToFloat(0x00000000), Float.intBitsToFloat(0x00000000), Float.intBitsToFloat(0x00000000), Float.intBitsToFloat(0x00000000),
        Float.intBitsToFloat(0x00000000), Float.intBitsToFloat(0x00000000), Float.intBitsToFloat(0x00000000), Float.intBitsToFloat(0x00000000), Float.intBitsToFloat(0x00000000), Float.intBitsToFloat(0x00000000),
        Float.intBitsToFloat(0x00000000), Float.intBitsToFloat(0x00000000), Float.intBitsToFloat(0x00000000), Float.intBitsToFloat(0x00000000), Float.intBitsToFloat(0x00000000), Float.intBitsToFloat(0x00000000),
        Float.intBitsToFloat(0x00000000), Float.intBitsToFloat(0x00000000), Float.intBitsToFloat(0x00000000), Float.intBitsToFloat(0x00000000), Float.intBitsToFloat(0x00000000), Float.intBitsToFloat(0x00000000),
        Float.intBitsToFloat(0x00000000), Float.intBitsToFloat(0x00000000), Float.intBitsToFloat(0x00000000), Float.intBitsToFloat(0x00000000), Float.intBitsToFloat(0x00000000), Float.intBitsToFloat(0x00000000),
        Float.intBitsToFloat(0x00000000), Float.intBitsToFloat(0x00000000), Float.intBitsToFloat(0x00000000), Float.intBitsToFloat(0x00000000), Float.intBitsToFloat(0x00000000), Float.intBitsToFloat(0x00000000),
        Float.intBitsToFloat(0x00000000), Float.intBitsToFloat(0x00000000), Float.intBitsToFloat(0x00000000), Float.intBitsToFloat(0x00000000), Float.intBitsToFloat(0x00000000), Float.intBitsToFloat(0x00000000),
        Float.intBitsToFloat(0x00000000), Float.intBitsToFloat(0x00000000), Float.intBitsToFloat(0x00000000), Float.intBitsToFloat(0x00000000), Float.intBitsToFloat(0x00000000), Float.intBitsToFloat(0x00000000),
        Float.intBitsToFloat(0x00000000), Float.intBitsToFloat(0x00000000), Float.intBitsToFloat(0x00000000), Float.intBitsToFloat(0x00000000), Float.intBitsToFloat(0x00000000), Float.intBitsToFloat(0x00000000),
        Float.intBitsToFloat(0x00000000), Float.intBitsToFloat(0x00000000), Float.intBitsToFloat(0x00000000), Float.intBitsToFloat(0x00000000), Float.intBitsToFloat(0x00000000), Float.intBitsToFloat(0x00000000),
        Float.intBitsToFloat(0x00000000), Float.intBitsToFloat(0x00000000), Float.intBitsToFloat(0x00000000), Float.intBitsToFloat(0x00000000),
    };

    /** block_state_property 请求 → 目标方块 blockIndex（237 项，十六进制常量 + 类初始化解码为 short[]）。 */
    static final short[] REQ_BLOCK = hexToShorts(
        "0001000c00190025002a0031003d0042004d005400550055005500620067006800680068007d0082008300830083009e" +
        "009e009e00a000a500a600a900b400d000d400d800db00e200f60102010a010d010f01110112011201120121012c0133" +
        "014b014d01590161017601810187019c019c019c019c019c019c01a101a701a801a801a801b501b601b601b601d901e0" +
        "01eb01f801f801fb01fb01fb01fb0200020102010201020e020f020f020f021d02210222022202220231023202320232" +
        "02400248024c025402540254025402540254025402540258025b02610269027102770282028d028e028e028e02a202a8" +
        "02af02b102bc02c302c402c802c902c902c902cf02cf02cf02cf02d902d902d902d902d902d902da02e002e402ea02ee" +
        "02f202f502f802fc03260329032d032d032d032d032d032d032d032d032f033003300330033e0343034a034b034b034b" +
        "03530359036d03710371037103710371037103740377037f037f037f037f037f037f0381038103810390039303960399" +
        "039b039b039b039b039b039b039b039b03a803b303bb03c103de03e103e103e303e303ea03f703fb0407041304220428" +
        "0430043604400446044f0455045e0464046a046c046d046d046d047a047a047a047a047f048004800480");

    /** block_state_property 请求 → 目标方块 stateMin（真值位序列起点）（237 项，十六进制常量 + 类初始化解码为 int[]）。 */
    static final int[] REQ_STATE_MIN = hexToInts(
        "000036e20000336000003f8c00003822000033840000337e000039110000366200003354000007b300005a6e00005a6e" +
        "00005a6e000056120000077300005a2e00005a2e00005a2e000033ae0000078300005a3e00005a3e00005a3e0000596e" +
        "0000596e0000596e000028d900006ba200006bd6000037220000336600006c9d000033a80000244000005425000064dd" +
        "000053400000516000006377000033d20000339c0000075300005a0e00005a0e00005a0e000037620000336c0000318c" +
        "000072cf0000716e00006fd300003f9e00003f740000651d0000637100001ffd00001ffd00001ffd00001ffd00001ffd" +
        "00001ffd00003f8600000733000059ee000059ee000059ee0000079300005a4e00005a4e00005a4e000019c4000036a2" +
        "0000335a000031b3000031b300006bfc00006bfc00006bfc00006bfc000006f3000059ae000059ae000059ae00000743" +
        "000059fe000059fe000059fe000031ab00000713000059ce000059ce000059ce000006e30000599e0000599e0000599e" +
        "000037e20000002d0000337800001fd500001fd500001fd500001fd500001fd500001fd500001fd500001fd500003f6e" +
        "00003f62000033ba000033c00000241e0000154e00003348000006d30000598e0000598e0000598e0000655d00006365" +
        "0000733e000037a200003372000031af000033a200000723000059de000059de000059de00006bdc00006bdc00006bdc" +
        "00006bdc0000390500003905000039050000390500003905000039050000390f00003f980000561c0000580700006e38" +
        "00003f6800003f5600005c6e000028e1000031860000318000001fcd00001fcd00001fcd00001fcd00001fcd00001fcd" +
        "00001fcd00001fcd0000076300005a1e00005a1e00005a1e000033d8000033c6000007a300005a5e00005a5e00005a5e" +
        "00003f92000033cc000022620000207d0000207d0000207d0000207d0000207d0000207d000031ad0000339600006189" +
        "000061890000618900006189000061890000618900003ad900003ad900003ad900003f8000003f5c00003f7a00003390" +
        "00001a3e00001a3e00001a3e00001a3e00001a3e00001a3e00001a3e00001a3e000036220000334e000033b40000338a" +
        "000031a90000510300005103000031b1000031b10000085c00005e0a00005ad30000538000005166000065dd000064d7" +
        "0000661d000064d10000665d000064c50000669d000064cb0000659d0000636b000013f6000006c30000597e0000597e" +
        "0000597e00006bec00006bec00006bec00006bec00000703000059be000059be000059be");

    /** block_state_property 请求 → 目标方块 state 数（237 项，十六进制常量 + 类初始化解码为 int[]）。 */
    static final int[] REQ_STATE_COUNT = hexToInts(
        "000000400000000600000006000000400000000600000006000000040000004000000006000000100000001000000010" +
        "000000100000000600000010000000100000001000000010000000060000001000000010000000100000001000000010" +
        "0000001000000010000000080000003400000002000000400000000600000006000000060000000c0000000900000040" +
        "000000400000000600000006000000060000000600000010000000100000001000000010000000400000000600000006" +
        "000000100000000600000006000000060000000600000040000000060000008000000080000000800000008000000080" +
        "000000800000000600000010000000100000001000000010000000100000001000000010000000100000004000000040" +
        "000000060000000200000002000000100000001000000010000000100000001000000010000000100000001000000010" +
        "000000100000001000000010000000020000001000000010000000100000001000000010000000100000001000000010" +
        "000000400000002800000006000000080000000800000008000000080000000800000008000000080000000800000006" +
        "000000060000000600000006000000040000004000000006000000100000001000000010000000100000004000000006" +
        "000000a20000004000000006000000020000000600000010000000100000001000000010000000100000001000000010" +
        "000000100000000a0000000a0000000a0000000a0000000a0000000a0000000200000006000000060000000600000006" +
        "000000060000000600000006000000080000000600000006000000080000000800000008000000080000000800000008" +
        "000000080000000800000010000000100000001000000010000000060000000600000010000000100000001000000010" +
        "000000060000000600000006000000800000008000000080000000800000008000000080000000020000000600000080" +
        "000000800000008000000080000000800000008000000008000000080000000800000006000000060000000600000006" +
        "000000080000000800000008000000080000000800000008000000080000000800000040000000060000000600000006" +
        "000000020000000400000004000000020000000200000002000000060000000600000040000000060000004000000006" +
        "000000400000000600000040000000060000004000000006000000400000000600000008000000100000001000000010" +
        "000000100000001000000010000000100000001000000010000000100000001000000010");

    /** block_state_property 请求 → REQ_BITS 字节起点（237 项，十六进制常量 + 类初始化解码为 int[]）。 */
    static final int[] REQ_BITS_START = hexToInts(
        "0000000000000008000000090000000a000000120000001300000014000000150000001d0000001e0000002000000022" +
        "000000240000002600000027000000290000002b0000002d0000002f0000003000000032000000340000003600000038" +
        "0000003a0000003c0000003e0000003f00000046000000470000004f0000005000000051000000520000005400000056" +
        "0000005e000000660000006700000068000000690000006a0000006c0000006e00000070000000720000007a0000007b" +
        "0000007c0000007e0000007f0000008000000081000000820000008a0000008b0000009b000000ab000000bb000000cb" +
        "000000db000000eb000000ec000000ee000000f0000000f2000000f4000000f6000000f8000000fa000000fc00000104" +
        "0000010c0000010d0000010e0000010f00000111000001130000011500000117000001190000011b0000011d0000011f" +
        "00000121000001230000012500000127000001280000012a0000012c0000012e00000130000001320000013400000136" +
        "000001380000014000000145000001460000014700000148000001490000014a0000014b0000014c0000014d0000014e" +
        "0000014f000001500000015100000152000001530000015b0000015c0000015e0000016000000162000001640000016c" +
        "0000016d000001820000018a0000018b0000018c0000018d0000018f0000019100000193000001950000019700000199" +
        "0000019b0000019d0000019f000001a1000001a3000001a5000001a7000001a9000001aa000001ab000001ac000001ad" +
        "000001ae000001af000001b0000001b1000001b2000001b3000001b4000001b5000001b6000001b7000001b8000001b9" +
        "000001ba000001bb000001bc000001be000001c0000001c2000001c4000001c5000001c6000001c8000001ca000001cc" +
        "000001ce000001cf000001d0000001d1000001e1000001f1000002010000021100000221000002310000023200000233" +
        "000002430000025300000263000002730000028300000293000002940000029500000296000002970000029800000299" +
        "0000029a0000029b0000029c0000029d0000029e0000029f000002a0000002a1000002a2000002aa000002ab000002ac" +
        "000002ad000002ae000002af000002b0000002b1000002b2000002b3000002b4000002b5000002bd000002be000002c6" +
        "000002c7000002cf000002d0000002d8000002d9000002e1000002e2000002ea000002eb000002ec000002ee000002f0" +
        "000002f2000002f4000002f6000002f8000002fa000002fc000002fe0000030000000302");

    /** block_state_property 请求 → REQ_BITS 字节数（237 项，十六进制常量 + 类初始化解码为 int[]）。 */
    static final int[] REQ_BITS_BYTES = hexToInts(
        "000000080000000100000001000000080000000100000001000000010000000800000001000000020000000200000002" +
        "000000020000000100000002000000020000000200000002000000010000000200000002000000020000000200000002" +
        "000000020000000200000001000000070000000100000008000000010000000100000001000000020000000200000008" +
        "000000080000000100000001000000010000000100000002000000020000000200000002000000080000000100000001" +
        "000000020000000100000001000000010000000100000008000000010000001000000010000000100000001000000010" +
        "000000100000000100000002000000020000000200000002000000020000000200000002000000020000000800000008" +
        "000000010000000100000001000000020000000200000002000000020000000200000002000000020000000200000002" +
        "000000020000000200000002000000010000000200000002000000020000000200000002000000020000000200000002" +
        "000000080000000500000001000000010000000100000001000000010000000100000001000000010000000100000001" +
        "000000010000000100000001000000010000000800000001000000020000000200000002000000020000000800000001" +
        "000000150000000800000001000000010000000100000002000000020000000200000002000000020000000200000002" +
        "000000020000000200000002000000020000000200000002000000020000000100000001000000010000000100000001" +
        "000000010000000100000001000000010000000100000001000000010000000100000001000000010000000100000001" +
        "000000010000000100000002000000020000000200000002000000010000000100000002000000020000000200000002" +
        "000000010000000100000001000000100000001000000010000000100000001000000010000000010000000100000010" +
        "000000100000001000000010000000100000001000000001000000010000000100000001000000010000000100000001" +
        "000000010000000100000001000000010000000100000001000000010000000100000008000000010000000100000001" +
        "000000010000000100000001000000010000000100000001000000010000000100000008000000010000000800000001" +
        "000000080000000100000008000000010000000800000001000000080000000100000001000000020000000200000002" +
        "000000020000000200000002000000020000000200000002000000020000000200000002");

    /** block_state_property 逐 state 真值位平面（每个请求字节对齐）（772 字节，十六进制常量 + 类初始化解码）。 */
    static final byte[] REQ_BITS = hexToBytes(
        "00ff00ff00ff00ff303000ff00ff00ff00ff30300800ff00ff00ff00ff305555f000000f00f0305555f000000f00f030" +
        "5555f000000f00f0f000000f00f080555555555555050100ff00ff00ff00ff303030000f000100ff00ff00ff00ff00ff" +
        "00ff00ff00ff303030305555f000000f00f000ff00ff00ff00ff3030ff003030303000ff00ff00ff00ff30ffffffffff" +
        "ffffff0000000000000000ffffffff00000000ffffffff00000000ffff0000ffff0000ffff0000ffff0000ff00ff00ff" +
        "00ff00ff00ff00ff00ff000f0f0f0f0f0f0f0f0f0f0f0f0f0f0f0f55555555555555555555555555555555305555f000" +
        "000f00f05555f000000f00f000ff00ff00ff00ff00ff00ff00ff00ff30020111112222444488885555f000000f00f055" +
        "55f000000f00f0025555f000000f00f05555f000000f00f000ff00ff00ff00ff00000000ff3001020408102040803030" +
        "30300800ff00ff00ff00ff305555f000000f00f000ff00ff00ff00ff30ffffffffffffffffffff010000000000000000" +
        "000000ff00ff00ff00ff3002305555f000000f00f0111122224444888803000c003000c0000003aa0202303030303030" +
        "3080303001020408102040805555f000000f00f030305555f000000f00f0303030ffffffffffffffff00000000000000" +
        "00ffffffff00000000ffffffff00000000ffff0000ffff0000ffff0000ffff0000ff00ff00ff00ff00ff00ff00ff00ff" +
        "000f0f0f0f0f0f0f0f0f0f0f0f0f0f0f0f555555555555555555555555555555550230ffffffffffffffff0000000000" +
        "000000ffffffff00000000ffffffff00000000ffff0000ffff0000ffff0000ffff0000ff00ff00ff00ff00ff00ff00ff" +
        "00ff000f0f0f0f0f0f0f0f0f0f0f0f0f0f0f0f555555555555555555555555555555550c30c030303030010204081020" +
        "408000ff00ff00ff00ff303030020408020102303000ff00ff00ff00ff3000ff00ff00ff00ff3000ff00ff00ff00ff30" +
        "00ff00ff00ff00ff3000ff00ff00ff00ff3000ff00ff00ff00ff30805555f000000f00f011112222444488885555f000" +
        "000f00f0");

    /** location_check 条件 → 邻居 offsetX（byte，-128..127）（4 字节，位平面打包）。 */
    static final byte[] LOC_DX = {
        (byte)0x00, (byte)0x00, (byte)0x00, (byte)0x00,
    };

    /** location_check 条件 → 邻居 offsetY（4 字节，位平面打包）。 */
    static final byte[] LOC_DY = {
        (byte)0x01, (byte)0xFF, (byte)0x01, (byte)0xFF,
    };

    /** location_check 条件 → 邻居 offsetZ（4 字节，位平面打包）。 */
    static final byte[] LOC_DZ = {
        (byte)0x00, (byte)0x00, (byte)0x00, (byte)0x00,
    };

    /** location_check 条件 → LOC_REQS 切片起点（4 项）。 */
    static final short[] LOC_REQ_START = {
        0, 1, 2, 3,
    };

    /** location_check 条件 → 目标 (block,state) 真值表个数（OR 关系）（4 项）。 */
    static final short[] LOC_REQ_COUNT = {
        1, 1, 1, 1,
    };

    /** location_check 条件 → 目标 (block,state) 真值表下标（REQ_* 的索引）（4 项）。 */
    static final short[] LOC_REQS = {
        74, 73, 208, 207,
    };

    /** pool → 条件表达式起点（203 项，十六进制常量 + 类初始化解码为 short[]）。 */
    static final short[] POOL_COND_START = hexToShorts(
        "000000010002000300040005000500050006000700080009000a000b000c000d000e000f001000110014001500160019" +
        "001a001b001e001e00210021002200230024002500260027002800290029002a002b002c002c002d002e002e002e002f" +
        "00300031003200330034003700380039003a003b003c003d003d003e003e003e003e003f004000410042004300440045" +
        "00460047004700480049004a004d004e0051005200530054005500560056005a005e0062006300660067006a006b006c" +
        "006f0070007300740075007600770077007f00800081008200830083008400850086008700880089008a008d008e008f" +
        "00900091009200930094009500960097009a009e00ad00ae00af00b000b100b200b300b400b500b500b600b800b900ba" +
        "00c200c300c600c700c800c900cc00cc00cd00ce00ce00cf00d500d600d700d700da00db00dc00dd00de00df00ef00f0" +
        "00f100f200f300f400f500f600f700f800fc0100010101020103010401050106010701080109010a010b010c010d010e" +
        "010f01100111011201130114011501160119011d011e");

    /** pool → 条件表达式长度（203 项，十六进制常量 + 类初始化解码为 short[]）。 */
    static final short[] POOL_COND_LEN = hexToShorts(
        "000000000000000000000000000000000000000000000000000000010000000000000000000000000000000000000000" +
        "000000000000000000000001000100010000000000000000000000000000000000000000000100000000000000000000" +
        "000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000" +
        "000000000000000000000000000000000000000000000000000000000003000300000000000000000000000000000000" +
        "000000000000000000010000000000000000000000000000000000000000000000000000000000000000000000000000" +
        "000000000000000000000000000000000000000000000000000000000000000000000000000000010001000000000000" +
        "000000000000000000000000000000000000000000000000000000000000000000000000000000000000000100000000" +
        "000000000000000000000001000100030003000000000000000000000000000000000000000000000000000000000000" +
        "00000000000000000000000100000000000000000000");

    /** leaf → 条件表达式起点（226 项，十六进制常量 + 类初始化解码为 short[]）。 */
    static final short[] LEAF_COND_START = hexToShorts(
        "000000010002000300040005000500050006000700080009000a000b000c000c000d000e000f00100011001400150016" +
        "0019001a001b001e001e00210022002300240024002500260027002800290029002a002b002c002d002d002e002e002e" +
        "002f00300031003200330034003700380039003a003b003c003d003d003e003e003e003e003f00400041004200430044" +
        "00450046004700470047004800490049004a004d004e0051005200530054005500560059005d005e0062006300660067" +
        "006a006b006c006f0070007300740076007600770077007f00800081008200830083008400850086008700880089008a" +
        "008d008e008f00900091009200930094009500960097009a009e00a100a400a700aa00ad00ae00af00b000b100b200b3" +
        "00b400b500b600b700b800b900ba00c200c300c600c700c800c900cc00cc00cd00ce00ce00cf00d500d600d700d700da" +
        "00db00dc00dd00de00e000e100e200e300e400e500e600e700e800e900ea00eb00ec00ed00ee00ef00ef00f000f100f2" +
        "00f300f400f500f700f800fb00ff0100010101020103010401050106010701080109010a010b010c010d010e010f0110" +
        "01110112011301140115011501160119011d011e");

    /** leaf → 条件表达式长度（226 项，十六进制常量 + 类初始化解码为 short[]）。 */
    static final short[] LEAF_COND_LEN = hexToShorts(
        "000100010001000000000000000000010001000100000000000100000000000100010001000000010000000000010000" +
        "000000010000000000000000000000000000000100010001000000010000000000000000000000000001000000000001" +
        "000000000000000000010000000100010001000100000000000000000000000000000000000000000001000000010001" +
        "000100010000000000000001000000010000000100000001000100010001000000000001000100000001000000010000" +
        "000100010000000100000001000100000000000000000000000000000000000000000001000100010001000000010000" +
        "000100000001000100010001000000010000000100000000000300030003000300030001000000000000000000000000" +
        "000000000000000100000000000000010000000000000001000000000000000000000000000000010000000000000001" +
        "000000000000000000010001000100010001000100010001000100010001000100010001000100000001000100010000" +
        "000000000001000000000001000100010000000000010001000100000001000000010000000100000001000000010000" +
        "0001000100010000000000010000000000010000");

    /** function → 条件表达式起点（恒真函数条件不产生指令）（208 项，十六进制常量 + 类初始化解码为 short[]）。 */
    static final short[] FN_COND_START = hexToShorts(
        "00030003000400050005000700080009000f000f00110012001300140016001700180019001b001c001d001e001e001e" +
        "001f00200027002700290029002a002b002e002e002e002f003000310032003400350036003a003b003c003d003d003e" +
        "003e003e003e003f0040004200460047004700470047004a004b004c004e004f0050005500550056005e005f00600061" +
        "006300640065006700680069006c006d006e0070007100720075007600770077007700780079007a007b007c007d007e" +
        "007f0080008100820083008300870088008a008b008c008e009300930095009700980099009a009b009c009d00a100a4" +
        "00a700aa00ad00ae00af00b000b100b200b300b400b800b900ba00bb00bc00bd00be00bf00c000c100c300c400c500c6" +
        "00c700c900ca00cb00cc00cc00cc00cd00ce00ce00cf00d000d100d200d300d400d500d600d700d700d700d800d900db" +
        "00dc00dd00de00e100e200e300e400e500e600e700e800e900ea00eb00ec00ed00ee00ef00f200f200f300f401010102" +
        "01060108010a010c010e01100116011701180119011a011b011c011e011f0120");

    /** function → 条件表达式长度（208 项，十六进制常量 + 类初始化解码为 short[]）。 */
    static final short[] FN_COND_LEN = hexToShorts(
        "000000010001000000000000000100010000000100010001000100010001000100010001000100010001000000000001" +
        "000100010000000100000001000100010000000000000001000100010001000100010001000000010001000000010000" +
        "000000000001000100010001000000000000000000010001000100010001000100010000000100000001000100010001" +
        "000100010001000100010001000100010001000100010001000000010000000000010001000100010001000100010001" +
        "000100010001000100000001000000010001000100010001000000010001000100010001000100010001000100000000" +
        "000000000000000100010001000100010001000100010001000100010001000100010001000100010001000100010001" +
        "000100010001000100000000000100010000000100010001000100010001000100000001000000000001000100010001" +
        "000100010001000000000000000000000000000000000000000000000000000000000000000000010001000100010001" +
        "0001000100010001000100010001000100010001000100010001000100010001");

    /** 条件后缀表达式 opcode（0=RANDOM 1=ENTITY 2=NOT 3=AND(n) 4=OR(n)）（289 字节，十六进制常量 + 类初始化解码）。 */
    static final byte[] COND_CODE = hexToBytes(
        "050000050500000505050505050000050505050505050505050505050505050505050505050000050105050505050505" +
        "050505050505050500000005050505050505050000000005000505050505050505050500000505060300050603000505" +
        "050505050505050505050505050505050505050500050505050505050505050505050505050000000505050505050505" +
        "050000050505050505050505050505050305050305050305050305050305050505050505050505000505050505050505" +
        "050505050505050505050505050505050505050505050505050500050505050105050505050505050505050505050505" +
        "000005050505050505060300050603000505050000050505050505050505050505000005050505050505050505050505" +
        "05");

    /** 条件后缀表达式操作数（RANDOM→机会下标；AND/OR→项数）（289 项，十六进制常量 + 类初始化解码为 int[]）。 */
    static final int[] COND_ARG = hexToInts(
        "000000000000000000000001000000010000000200000000000000010000000300000004000000050000000600000006" +
        "00000007000000000000000100000008000000090000000a0000000b0000000c0000000d0000000e0000000f00000010" +
        "0000001100000012000000130000001400000015000000160000001700000018000000190000001a0000001b0000001c" +
        "0000001d00000000000000010000001e000000000000001f000000200000002100000022000000230000002400000025" +
        "000000260000002700000028000000290000002a0000002b0000002c0000002d0000000000000001000000020000002e" +
        "0000002f000000310000003200000033000000340000003500000036000000030000000000000001000000040000003d" +
        "000000040000003e0000003f000000400000004100000042000000430000004400000045000000460000004700000005" +
        "0000000100000048000000490000000000000002000000030000004a0000000100000002000000030000004b0000004c" +
        "0000004d0000004e0000004f000000500000005100000052000000530000005400000055000000560000005700000058" +
        "000000590000005a0000005b0000005c0000005d0000005e0000005f0000006000000001000000610000006200000063" +
        "0000006400000065000000660000006700000068000000690000006a0000006b0000006c0000006d0000006e0000006f" +
        "000000700000000000000001000000020000007100000072000000730000007400000075000000760000007700000078" +
        "0000007900000000000000010000007a0000007b0000007c0000007d0000007e0000007f000000800000008100000082" +
        "0000008300000084000000850000008a00000002000000860000008a00000002000000870000008a0000000200000088" +
        "0000008a00000002000000890000008a000000020000008b0000008c0000008d0000008e0000008f0000009000000091" +
        "000000920000009300000093000000010000009400000095000000960000009700000098000000990000009a0000009b" +
        "0000009c0000009d0000009e0000009f000000a0000000a1000000a2000000a3000000a4000000a5000000a6000000a7" +
        "000000a8000000a9000000aa000000ab000000af000000ad000000ae000000b0000000ac000000b1000000b2000000b9" +
        "000000ba000000bb00000003000000bc000000bd000000be000000bf00000000000000c0000000c1000000c2000000c3" +
        "000000c4000000c5000000c6000000c7000000c0000000c1000000c2000000c3000000c4000000c5000000c6000000c8" +
        "0000000000000001000000c9000000ca000000cb000000cc000000ce000000cd000000cf000000020000000200000003" +
        "000000d0000000030000000200000003000000d1000000d2000000d30000000600000006000000d4000000d5000000d6" +
        "000000d7000000d8000000d9000000da000000db000000dc000000dd000000de000000df0000000600000006000000e0" +
        "000000e0000000e1000000e2000000e3000000e4000000e5000000e6000000e7000000e8000000e9000000ea000000eb" +
        "000000ec");

    /** 随机条件概率（nextFloat() < CHANCES[i]）（7 项）。 */
    static final float[] CHANCES = {
        Float.intBitsToFloat(0x3D4CCCCD), Float.intBitsToFloat(0x3CA3D70A), Float.intBitsToFloat(0x3BA3D70A), Float.intBitsToFloat(0x3E000000), Float.intBitsToFloat(0x3DCCCCCD), Float.intBitsToFloat(0x3CCCCCCD),
        Float.intBitsToFloat(0x3EA8F5C3),
    };

    /** 方块掉落物材质（去重后按 Material 名升序，供 STATIC/LEAF 下标引用）。 */
    static final Material[] DROP_MATERIALS = {
        Material.ACACIA_BUTTON,
        Material.ACACIA_DOOR,
        Material.ACACIA_FENCE,
        Material.ACACIA_FENCE_GATE,
        Material.ACACIA_HANGING_SIGN,
        Material.ACACIA_LOG,
        Material.ACACIA_PLANKS,
        Material.ACACIA_PRESSURE_PLATE,
        Material.ACACIA_SAPLING,
        Material.ACACIA_SHELF,
        Material.ACACIA_SIGN,
        Material.ACACIA_SLAB,
        Material.ACACIA_STAIRS,
        Material.ACACIA_TRAPDOOR,
        Material.ACACIA_WOOD,
        Material.ACTIVATOR_RAIL,
        Material.ALLIUM,
        Material.AMETHYST_BLOCK,
        Material.AMETHYST_SHARD,
        Material.ANCIENT_DEBRIS,
        Material.ANDESITE,
        Material.ANDESITE_SLAB,
        Material.ANDESITE_STAIRS,
        Material.ANDESITE_WALL,
        Material.ANVIL,
        Material.APPLE,
        Material.AZALEA,
        Material.AZURE_BLUET,
        Material.BAMBOO,
        Material.BAMBOO_BLOCK,
        Material.BAMBOO_BUTTON,
        Material.BAMBOO_DOOR,
        Material.BAMBOO_FENCE,
        Material.BAMBOO_FENCE_GATE,
        Material.BAMBOO_HANGING_SIGN,
        Material.BAMBOO_MOSAIC,
        Material.BAMBOO_MOSAIC_SLAB,
        Material.BAMBOO_MOSAIC_STAIRS,
        Material.BAMBOO_PLANKS,
        Material.BAMBOO_PRESSURE_PLATE,
        Material.BAMBOO_SHELF,
        Material.BAMBOO_SIGN,
        Material.BAMBOO_SLAB,
        Material.BAMBOO_STAIRS,
        Material.BAMBOO_TRAPDOOR,
        Material.BARREL,
        Material.BASALT,
        Material.BEACON,
        Material.BEEHIVE,
        Material.BEETROOT,
        Material.BEETROOT_SEEDS,
        Material.BELL,
        Material.BIG_DRIPLEAF,
        Material.BIRCH_BUTTON,
        Material.BIRCH_DOOR,
        Material.BIRCH_FENCE,
        Material.BIRCH_FENCE_GATE,
        Material.BIRCH_HANGING_SIGN,
        Material.BIRCH_LOG,
        Material.BIRCH_PLANKS,
        Material.BIRCH_PRESSURE_PLATE,
        Material.BIRCH_SAPLING,
        Material.BIRCH_SHELF,
        Material.BIRCH_SIGN,
        Material.BIRCH_SLAB,
        Material.BIRCH_STAIRS,
        Material.BIRCH_TRAPDOOR,
        Material.BIRCH_WOOD,
        Material.BLACKSTONE,
        Material.BLACKSTONE_SLAB,
        Material.BLACKSTONE_STAIRS,
        Material.BLACKSTONE_WALL,
        Material.BLACK_BANNER,
        Material.BLACK_BED,
        Material.BLACK_CANDLE,
        Material.BLACK_CARPET,
        Material.BLACK_CONCRETE,
        Material.BLACK_CONCRETE_POWDER,
        Material.BLACK_GLAZED_TERRACOTTA,
        Material.BLACK_SHULKER_BOX,
        Material.BLACK_TERRACOTTA,
        Material.BLACK_WOOL,
        Material.BLAST_FURNACE,
        Material.BLUE_BANNER,
        Material.BLUE_BED,
        Material.BLUE_CANDLE,
        Material.BLUE_CARPET,
        Material.BLUE_CONCRETE,
        Material.BLUE_CONCRETE_POWDER,
        Material.BLUE_GLAZED_TERRACOTTA,
        Material.BLUE_ORCHID,
        Material.BLUE_SHULKER_BOX,
        Material.BLUE_TERRACOTTA,
        Material.BLUE_WOOL,
        Material.BONE_BLOCK,
        Material.BONE_MEAL,
        Material.BOOK,
        Material.BREWING_STAND,
        Material.BRICKS,
        Material.BRICK_SLAB,
        Material.BRICK_STAIRS,
        Material.BRICK_WALL,
        Material.BROWN_BANNER,
        Material.BROWN_BED,
        Material.BROWN_CANDLE,
        Material.BROWN_CARPET,
        Material.BROWN_CONCRETE,
        Material.BROWN_CONCRETE_POWDER,
        Material.BROWN_GLAZED_TERRACOTTA,
        Material.BROWN_MUSHROOM,
        Material.BROWN_SHULKER_BOX,
        Material.BROWN_TERRACOTTA,
        Material.BROWN_WOOL,
        Material.CACTUS,
        Material.CACTUS_FLOWER,
        Material.CALCITE,
        Material.CANDLE,
        Material.CARROT,
        Material.CARTOGRAPHY_TABLE,
        Material.CARVED_PUMPKIN,
        Material.CAULDRON,
        Material.CHARCOAL,
        Material.CHERRY_BUTTON,
        Material.CHERRY_DOOR,
        Material.CHERRY_FENCE,
        Material.CHERRY_FENCE_GATE,
        Material.CHERRY_HANGING_SIGN,
        Material.CHERRY_LOG,
        Material.CHERRY_PLANKS,
        Material.CHERRY_PRESSURE_PLATE,
        Material.CHERRY_SAPLING,
        Material.CHERRY_SHELF,
        Material.CHERRY_SIGN,
        Material.CHERRY_SLAB,
        Material.CHERRY_STAIRS,
        Material.CHERRY_TRAPDOOR,
        Material.CHERRY_WOOD,
        Material.CHEST,
        Material.CHIPPED_ANVIL,
        Material.CHISELED_COPPER,
        Material.CHISELED_DEEPSLATE,
        Material.CHISELED_NETHER_BRICKS,
        Material.CHISELED_POLISHED_BLACKSTONE,
        Material.CHISELED_QUARTZ_BLOCK,
        Material.CHISELED_RED_SANDSTONE,
        Material.CHISELED_RESIN_BRICKS,
        Material.CHISELED_SANDSTONE,
        Material.CHISELED_STONE_BRICKS,
        Material.CHISELED_TUFF,
        Material.CHISELED_TUFF_BRICKS,
        Material.CHORUS_FLOWER,
        Material.CHORUS_FRUIT,
        Material.CLAY_BALL,
        Material.CLOSED_EYEBLOSSOM,
        Material.COAL,
        Material.COAL_BLOCK,
        Material.COARSE_DIRT,
        Material.COBBLED_DEEPSLATE,
        Material.COBBLED_DEEPSLATE_SLAB,
        Material.COBBLED_DEEPSLATE_STAIRS,
        Material.COBBLED_DEEPSLATE_WALL,
        Material.COBBLESTONE,
        Material.COBBLESTONE_SLAB,
        Material.COBBLESTONE_STAIRS,
        Material.COBBLESTONE_WALL,
        Material.COCOA_BEANS,
        Material.COMPARATOR,
        Material.COMPOSTER,
        Material.CONDUIT,
        Material.COPPER_BARS,
        Material.COPPER_BLOCK,
        Material.COPPER_BULB,
        Material.COPPER_CHAIN,
        Material.COPPER_CHEST,
        Material.COPPER_DOOR,
        Material.COPPER_GRATE,
        Material.COPPER_LANTERN,
        Material.COPPER_TORCH,
        Material.COPPER_TRAPDOOR,
        Material.CORNFLOWER,
        Material.CRACKED_DEEPSLATE_BRICKS,
        Material.CRACKED_DEEPSLATE_TILES,
        Material.CRACKED_NETHER_BRICKS,
        Material.CRACKED_POLISHED_BLACKSTONE_BRICKS,
        Material.CRACKED_STONE_BRICKS,
        Material.CRAFTER,
        Material.CRAFTING_TABLE,
        Material.CREEPER_HEAD,
        Material.CRIMSON_BUTTON,
        Material.CRIMSON_DOOR,
        Material.CRIMSON_FENCE,
        Material.CRIMSON_FENCE_GATE,
        Material.CRIMSON_FUNGUS,
        Material.CRIMSON_HANGING_SIGN,
        Material.CRIMSON_HYPHAE,
        Material.CRIMSON_PLANKS,
        Material.CRIMSON_PRESSURE_PLATE,
        Material.CRIMSON_ROOTS,
        Material.CRIMSON_SHELF,
        Material.CRIMSON_SIGN,
        Material.CRIMSON_SLAB,
        Material.CRIMSON_STAIRS,
        Material.CRIMSON_STEM,
        Material.CRIMSON_TRAPDOOR,
        Material.CRYING_OBSIDIAN,
        Material.CUT_COPPER,
        Material.CUT_COPPER_SLAB,
        Material.CUT_COPPER_STAIRS,
        Material.CUT_RED_SANDSTONE,
        Material.CUT_RED_SANDSTONE_SLAB,
        Material.CUT_SANDSTONE,
        Material.CUT_SANDSTONE_SLAB,
        Material.CYAN_BANNER,
        Material.CYAN_BED,
        Material.CYAN_CANDLE,
        Material.CYAN_CARPET,
        Material.CYAN_CONCRETE,
        Material.CYAN_CONCRETE_POWDER,
        Material.CYAN_GLAZED_TERRACOTTA,
        Material.CYAN_SHULKER_BOX,
        Material.CYAN_TERRACOTTA,
        Material.CYAN_WOOL,
        Material.DAMAGED_ANVIL,
        Material.DANDELION,
        Material.DARK_OAK_BUTTON,
        Material.DARK_OAK_DOOR,
        Material.DARK_OAK_FENCE,
        Material.DARK_OAK_FENCE_GATE,
        Material.DARK_OAK_HANGING_SIGN,
        Material.DARK_OAK_LOG,
        Material.DARK_OAK_PLANKS,
        Material.DARK_OAK_PRESSURE_PLATE,
        Material.DARK_OAK_SAPLING,
        Material.DARK_OAK_SHELF,
        Material.DARK_OAK_SIGN,
        Material.DARK_OAK_SLAB,
        Material.DARK_OAK_STAIRS,
        Material.DARK_OAK_TRAPDOOR,
        Material.DARK_OAK_WOOD,
        Material.DARK_PRISMARINE,
        Material.DARK_PRISMARINE_SLAB,
        Material.DARK_PRISMARINE_STAIRS,
        Material.DAYLIGHT_DETECTOR,
        Material.DEAD_BRAIN_CORAL_BLOCK,
        Material.DEAD_BUBBLE_CORAL_BLOCK,
        Material.DEAD_BUSH,
        Material.DEAD_FIRE_CORAL_BLOCK,
        Material.DEAD_HORN_CORAL_BLOCK,
        Material.DEAD_TUBE_CORAL_BLOCK,
        Material.DEEPSLATE_BRICKS,
        Material.DEEPSLATE_BRICK_SLAB,
        Material.DEEPSLATE_BRICK_STAIRS,
        Material.DEEPSLATE_BRICK_WALL,
        Material.DEEPSLATE_TILES,
        Material.DEEPSLATE_TILE_SLAB,
        Material.DEEPSLATE_TILE_STAIRS,
        Material.DEEPSLATE_TILE_WALL,
        Material.DETECTOR_RAIL,
        Material.DIAMOND,
        Material.DIAMOND_BLOCK,
        Material.DIORITE,
        Material.DIORITE_SLAB,
        Material.DIORITE_STAIRS,
        Material.DIORITE_WALL,
        Material.DIRT,
        Material.DISPENSER,
        Material.DRAGON_EGG,
        Material.DRAGON_HEAD,
        Material.DRIED_GHAST,
        Material.DRIED_KELP_BLOCK,
        Material.DRIPSTONE_BLOCK,
        Material.DROPPER,
        Material.EMERALD,
        Material.EMERALD_BLOCK,
        Material.ENCHANTING_TABLE,
        Material.END_ROD,
        Material.END_STONE,
        Material.END_STONE_BRICKS,
        Material.END_STONE_BRICK_SLAB,
        Material.END_STONE_BRICK_STAIRS,
        Material.END_STONE_BRICK_WALL,
        Material.EXPOSED_CHISELED_COPPER,
        Material.EXPOSED_COPPER,
        Material.EXPOSED_COPPER_BARS,
        Material.EXPOSED_COPPER_BULB,
        Material.EXPOSED_COPPER_CHAIN,
        Material.EXPOSED_COPPER_CHEST,
        Material.EXPOSED_COPPER_DOOR,
        Material.EXPOSED_COPPER_GRATE,
        Material.EXPOSED_COPPER_LANTERN,
        Material.EXPOSED_COPPER_TRAPDOOR,
        Material.EXPOSED_CUT_COPPER,
        Material.EXPOSED_CUT_COPPER_SLAB,
        Material.EXPOSED_CUT_COPPER_STAIRS,
        Material.EXPOSED_LIGHTNING_ROD,
        Material.FERN,
        Material.FIREFLY_BUSH,
        Material.FLETCHING_TABLE,
        Material.FLINT,
        Material.FLOWERING_AZALEA,
        Material.FLOWER_POT,
        Material.FURNACE,
        Material.GILDED_BLACKSTONE,
        Material.GLOWSTONE_DUST,
        Material.GLOW_BERRIES,
        Material.GOLD_BLOCK,
        Material.GOLD_NUGGET,
        Material.GRANITE,
        Material.GRANITE_SLAB,
        Material.GRANITE_STAIRS,
        Material.GRANITE_WALL,
        Material.GRAVEL,
        Material.GRAY_BANNER,
        Material.GRAY_BED,
        Material.GRAY_CANDLE,
        Material.GRAY_CARPET,
        Material.GRAY_CONCRETE,
        Material.GRAY_CONCRETE_POWDER,
        Material.GRAY_GLAZED_TERRACOTTA,
        Material.GRAY_SHULKER_BOX,
        Material.GRAY_TERRACOTTA,
        Material.GRAY_WOOL,
        Material.GREEN_BANNER,
        Material.GREEN_BED,
        Material.GREEN_CANDLE,
        Material.GREEN_CARPET,
        Material.GREEN_CONCRETE,
        Material.GREEN_CONCRETE_POWDER,
        Material.GREEN_GLAZED_TERRACOTTA,
        Material.GREEN_SHULKER_BOX,
        Material.GREEN_TERRACOTTA,
        Material.GREEN_WOOL,
        Material.GRINDSTONE,
        Material.HAY_BLOCK,
        Material.HEAVY_CORE,
        Material.HEAVY_WEIGHTED_PRESSURE_PLATE,
        Material.HONEYCOMB_BLOCK,
        Material.HONEY_BLOCK,
        Material.HOPPER,
        Material.IRON_BARS,
        Material.IRON_BLOCK,
        Material.IRON_CHAIN,
        Material.IRON_DOOR,
        Material.IRON_TRAPDOOR,
        Material.JACK_O_LANTERN,
        Material.JUKEBOX,
        Material.JUNGLE_BUTTON,
        Material.JUNGLE_DOOR,
        Material.JUNGLE_FENCE,
        Material.JUNGLE_FENCE_GATE,
        Material.JUNGLE_HANGING_SIGN,
        Material.JUNGLE_LOG,
        Material.JUNGLE_PLANKS,
        Material.JUNGLE_PRESSURE_PLATE,
        Material.JUNGLE_SAPLING,
        Material.JUNGLE_SHELF,
        Material.JUNGLE_SIGN,
        Material.JUNGLE_SLAB,
        Material.JUNGLE_STAIRS,
        Material.JUNGLE_TRAPDOOR,
        Material.JUNGLE_WOOD,
        Material.KELP,
        Material.LADDER,
        Material.LANTERN,
        Material.LAPIS_BLOCK,
        Material.LAPIS_LAZULI,
        Material.LEAF_LITTER,
        Material.LECTERN,
        Material.LEVER,
        Material.LIGHTNING_ROD,
        Material.LIGHT_BLUE_BANNER,
        Material.LIGHT_BLUE_BED,
        Material.LIGHT_BLUE_CANDLE,
        Material.LIGHT_BLUE_CARPET,
        Material.LIGHT_BLUE_CONCRETE,
        Material.LIGHT_BLUE_CONCRETE_POWDER,
        Material.LIGHT_BLUE_GLAZED_TERRACOTTA,
        Material.LIGHT_BLUE_SHULKER_BOX,
        Material.LIGHT_BLUE_TERRACOTTA,
        Material.LIGHT_BLUE_WOOL,
        Material.LIGHT_GRAY_BANNER,
        Material.LIGHT_GRAY_BED,
        Material.LIGHT_GRAY_CANDLE,
        Material.LIGHT_GRAY_CARPET,
        Material.LIGHT_GRAY_CONCRETE,
        Material.LIGHT_GRAY_CONCRETE_POWDER,
        Material.LIGHT_GRAY_GLAZED_TERRACOTTA,
        Material.LIGHT_GRAY_SHULKER_BOX,
        Material.LIGHT_GRAY_TERRACOTTA,
        Material.LIGHT_GRAY_WOOL,
        Material.LIGHT_WEIGHTED_PRESSURE_PLATE,
        Material.LILAC,
        Material.LILY_OF_THE_VALLEY,
        Material.LILY_PAD,
        Material.LIME_BANNER,
        Material.LIME_BED,
        Material.LIME_CANDLE,
        Material.LIME_CARPET,
        Material.LIME_CONCRETE,
        Material.LIME_CONCRETE_POWDER,
        Material.LIME_GLAZED_TERRACOTTA,
        Material.LIME_SHULKER_BOX,
        Material.LIME_TERRACOTTA,
        Material.LIME_WOOL,
        Material.LODESTONE,
        Material.LOOM,
        Material.MAGENTA_BANNER,
        Material.MAGENTA_BED,
        Material.MAGENTA_CANDLE,
        Material.MAGENTA_CARPET,
        Material.MAGENTA_CONCRETE,
        Material.MAGENTA_CONCRETE_POWDER,
        Material.MAGENTA_GLAZED_TERRACOTTA,
        Material.MAGENTA_SHULKER_BOX,
        Material.MAGENTA_TERRACOTTA,
        Material.MAGENTA_WOOL,
        Material.MAGMA_BLOCK,
        Material.MANGROVE_BUTTON,
        Material.MANGROVE_DOOR,
        Material.MANGROVE_FENCE,
        Material.MANGROVE_FENCE_GATE,
        Material.MANGROVE_HANGING_SIGN,
        Material.MANGROVE_LOG,
        Material.MANGROVE_PLANKS,
        Material.MANGROVE_PRESSURE_PLATE,
        Material.MANGROVE_PROPAGULE,
        Material.MANGROVE_ROOTS,
        Material.MANGROVE_SHELF,
        Material.MANGROVE_SIGN,
        Material.MANGROVE_SLAB,
        Material.MANGROVE_STAIRS,
        Material.MANGROVE_TRAPDOOR,
        Material.MANGROVE_WOOD,
        Material.MELON_SEEDS,
        Material.MELON_SLICE,
        Material.MOSSY_COBBLESTONE,
        Material.MOSSY_COBBLESTONE_SLAB,
        Material.MOSSY_COBBLESTONE_STAIRS,
        Material.MOSSY_COBBLESTONE_WALL,
        Material.MOSSY_STONE_BRICKS,
        Material.MOSSY_STONE_BRICK_SLAB,
        Material.MOSSY_STONE_BRICK_STAIRS,
        Material.MOSSY_STONE_BRICK_WALL,
        Material.MOSS_BLOCK,
        Material.MOSS_CARPET,
        Material.MUD,
        Material.MUDDY_MANGROVE_ROOTS,
        Material.MUD_BRICKS,
        Material.MUD_BRICK_SLAB,
        Material.MUD_BRICK_STAIRS,
        Material.MUD_BRICK_WALL,
        Material.NETHERITE_BLOCK,
        Material.NETHERRACK,
        Material.NETHER_BRICKS,
        Material.NETHER_BRICK_FENCE,
        Material.NETHER_BRICK_SLAB,
        Material.NETHER_BRICK_STAIRS,
        Material.NETHER_BRICK_WALL,
        Material.NETHER_WART,
        Material.NETHER_WART_BLOCK,
        Material.NOTE_BLOCK,
        Material.OAK_BUTTON,
        Material.OAK_DOOR,
        Material.OAK_FENCE,
        Material.OAK_FENCE_GATE,
        Material.OAK_HANGING_SIGN,
        Material.OAK_LOG,
        Material.OAK_PLANKS,
        Material.OAK_PRESSURE_PLATE,
        Material.OAK_SAPLING,
        Material.OAK_SHELF,
        Material.OAK_SIGN,
        Material.OAK_SLAB,
        Material.OAK_STAIRS,
        Material.OAK_TRAPDOOR,
        Material.OAK_WOOD,
        Material.OBSERVER,
        Material.OBSIDIAN,
        Material.OCHRE_FROGLIGHT,
        Material.OPEN_EYEBLOSSOM,
        Material.ORANGE_BANNER,
        Material.ORANGE_BED,
        Material.ORANGE_CANDLE,
        Material.ORANGE_CARPET,
        Material.ORANGE_CONCRETE,
        Material.ORANGE_CONCRETE_POWDER,
        Material.ORANGE_GLAZED_TERRACOTTA,
        Material.ORANGE_SHULKER_BOX,
        Material.ORANGE_TERRACOTTA,
        Material.ORANGE_TULIP,
        Material.ORANGE_WOOL,
        Material.OXEYE_DAISY,
        Material.OXIDIZED_CHISELED_COPPER,
        Material.OXIDIZED_COPPER,
        Material.OXIDIZED_COPPER_BARS,
        Material.OXIDIZED_COPPER_BULB,
        Material.OXIDIZED_COPPER_CHAIN,
        Material.OXIDIZED_COPPER_CHEST,
        Material.OXIDIZED_COPPER_DOOR,
        Material.OXIDIZED_COPPER_GRATE,
        Material.OXIDIZED_COPPER_LANTERN,
        Material.OXIDIZED_COPPER_TRAPDOOR,
        Material.OXIDIZED_CUT_COPPER,
        Material.OXIDIZED_CUT_COPPER_SLAB,
        Material.OXIDIZED_CUT_COPPER_STAIRS,
        Material.OXIDIZED_LIGHTNING_ROD,
        Material.PACKED_MUD,
        Material.PALE_MOSS_BLOCK,
        Material.PALE_MOSS_CARPET,
        Material.PALE_OAK_BUTTON,
        Material.PALE_OAK_DOOR,
        Material.PALE_OAK_FENCE,
        Material.PALE_OAK_FENCE_GATE,
        Material.PALE_OAK_HANGING_SIGN,
        Material.PALE_OAK_LOG,
        Material.PALE_OAK_PLANKS,
        Material.PALE_OAK_PRESSURE_PLATE,
        Material.PALE_OAK_SAPLING,
        Material.PALE_OAK_SHELF,
        Material.PALE_OAK_SIGN,
        Material.PALE_OAK_SLAB,
        Material.PALE_OAK_STAIRS,
        Material.PALE_OAK_TRAPDOOR,
        Material.PALE_OAK_WOOD,
        Material.PEARLESCENT_FROGLIGHT,
        Material.PEONY,
        Material.PETRIFIED_OAK_SLAB,
        Material.PIGLIN_HEAD,
        Material.PINK_BANNER,
        Material.PINK_BED,
        Material.PINK_CANDLE,
        Material.PINK_CARPET,
        Material.PINK_CONCRETE,
        Material.PINK_CONCRETE_POWDER,
        Material.PINK_GLAZED_TERRACOTTA,
        Material.PINK_PETALS,
        Material.PINK_SHULKER_BOX,
        Material.PINK_TERRACOTTA,
        Material.PINK_TULIP,
        Material.PINK_WOOL,
        Material.PISTON,
        Material.PITCHER_PLANT,
        Material.PITCHER_POD,
        Material.PLAYER_HEAD,
        Material.POINTED_DRIPSTONE,
        Material.POISONOUS_POTATO,
        Material.POLISHED_ANDESITE,
        Material.POLISHED_ANDESITE_SLAB,
        Material.POLISHED_ANDESITE_STAIRS,
        Material.POLISHED_BASALT,
        Material.POLISHED_BLACKSTONE,
        Material.POLISHED_BLACKSTONE_BRICKS,
        Material.POLISHED_BLACKSTONE_BRICK_SLAB,
        Material.POLISHED_BLACKSTONE_BRICK_STAIRS,
        Material.POLISHED_BLACKSTONE_BRICK_WALL,
        Material.POLISHED_BLACKSTONE_BUTTON,
        Material.POLISHED_BLACKSTONE_PRESSURE_PLATE,
        Material.POLISHED_BLACKSTONE_SLAB,
        Material.POLISHED_BLACKSTONE_STAIRS,
        Material.POLISHED_BLACKSTONE_WALL,
        Material.POLISHED_DEEPSLATE,
        Material.POLISHED_DEEPSLATE_SLAB,
        Material.POLISHED_DEEPSLATE_STAIRS,
        Material.POLISHED_DEEPSLATE_WALL,
        Material.POLISHED_DIORITE,
        Material.POLISHED_DIORITE_SLAB,
        Material.POLISHED_DIORITE_STAIRS,
        Material.POLISHED_GRANITE,
        Material.POLISHED_GRANITE_SLAB,
        Material.POLISHED_GRANITE_STAIRS,
        Material.POLISHED_TUFF,
        Material.POLISHED_TUFF_SLAB,
        Material.POLISHED_TUFF_STAIRS,
        Material.POLISHED_TUFF_WALL,
        Material.POPPY,
        Material.POTATO,
        Material.POWERED_RAIL,
        Material.PRISMARINE,
        Material.PRISMARINE_BRICKS,
        Material.PRISMARINE_BRICK_SLAB,
        Material.PRISMARINE_BRICK_STAIRS,
        Material.PRISMARINE_CRYSTALS,
        Material.PRISMARINE_SLAB,
        Material.PRISMARINE_STAIRS,
        Material.PRISMARINE_WALL,
        Material.PUMPKIN,
        Material.PUMPKIN_SEEDS,
        Material.PURPLE_BANNER,
        Material.PURPLE_BED,
        Material.PURPLE_CANDLE,
        Material.PURPLE_CARPET,
        Material.PURPLE_CONCRETE,
        Material.PURPLE_CONCRETE_POWDER,
        Material.PURPLE_GLAZED_TERRACOTTA,
        Material.PURPLE_SHULKER_BOX,
        Material.PURPLE_TERRACOTTA,
        Material.PURPLE_WOOL,
        Material.PURPUR_BLOCK,
        Material.PURPUR_PILLAR,
        Material.PURPUR_SLAB,
        Material.PURPUR_STAIRS,
        Material.QUARTZ,
        Material.QUARTZ_BLOCK,
        Material.QUARTZ_BRICKS,
        Material.QUARTZ_PILLAR,
        Material.QUARTZ_SLAB,
        Material.QUARTZ_STAIRS,
        Material.RAIL,
        Material.RAW_COPPER,
        Material.RAW_COPPER_BLOCK,
        Material.RAW_GOLD,
        Material.RAW_GOLD_BLOCK,
        Material.RAW_IRON,
        Material.RAW_IRON_BLOCK,
        Material.REDSTONE,
        Material.REDSTONE_BLOCK,
        Material.REDSTONE_LAMP,
        Material.REDSTONE_TORCH,
        Material.RED_BANNER,
        Material.RED_BED,
        Material.RED_CANDLE,
        Material.RED_CARPET,
        Material.RED_CONCRETE,
        Material.RED_CONCRETE_POWDER,
        Material.RED_GLAZED_TERRACOTTA,
        Material.RED_MUSHROOM,
        Material.RED_NETHER_BRICKS,
        Material.RED_NETHER_BRICK_SLAB,
        Material.RED_NETHER_BRICK_STAIRS,
        Material.RED_NETHER_BRICK_WALL,
        Material.RED_SAND,
        Material.RED_SANDSTONE,
        Material.RED_SANDSTONE_SLAB,
        Material.RED_SANDSTONE_STAIRS,
        Material.RED_SANDSTONE_WALL,
        Material.RED_SHULKER_BOX,
        Material.RED_TERRACOTTA,
        Material.RED_TULIP,
        Material.RED_WOOL,
        Material.REPEATER,
        Material.RESIN_BLOCK,
        Material.RESIN_BRICKS,
        Material.RESIN_BRICK_SLAB,
        Material.RESIN_BRICK_STAIRS,
        Material.RESIN_BRICK_WALL,
        Material.RESIN_CLUMP,
        Material.RESPAWN_ANCHOR,
        Material.ROOTED_DIRT,
        Material.ROSE_BUSH,
        Material.SAND,
        Material.SANDSTONE,
        Material.SANDSTONE_SLAB,
        Material.SANDSTONE_STAIRS,
        Material.SANDSTONE_WALL,
        Material.SCAFFOLDING,
        Material.SEA_PICKLE,
        Material.SHROOMLIGHT,
        Material.SHULKER_BOX,
        Material.SKELETON_SKULL,
        Material.SLIME_BLOCK,
        Material.SMITHING_TABLE,
        Material.SMOKER,
        Material.SMOOTH_BASALT,
        Material.SMOOTH_QUARTZ,
        Material.SMOOTH_QUARTZ_SLAB,
        Material.SMOOTH_QUARTZ_STAIRS,
        Material.SMOOTH_RED_SANDSTONE,
        Material.SMOOTH_RED_SANDSTONE_SLAB,
        Material.SMOOTH_RED_SANDSTONE_STAIRS,
        Material.SMOOTH_SANDSTONE,
        Material.SMOOTH_SANDSTONE_SLAB,
        Material.SMOOTH_SANDSTONE_STAIRS,
        Material.SMOOTH_STONE,
        Material.SMOOTH_STONE_SLAB,
        Material.SNIFFER_EGG,
        Material.SNOW,
        Material.SNOWBALL,
        Material.SNOW_BLOCK,
        Material.SOUL_LANTERN,
        Material.SOUL_SAND,
        Material.SOUL_SOIL,
        Material.SOUL_TORCH,
        Material.SPONGE,
        Material.SPORE_BLOSSOM,
        Material.SPRUCE_BUTTON,
        Material.SPRUCE_DOOR,
        Material.SPRUCE_FENCE,
        Material.SPRUCE_FENCE_GATE,
        Material.SPRUCE_HANGING_SIGN,
        Material.SPRUCE_LOG,
        Material.SPRUCE_PLANKS,
        Material.SPRUCE_PRESSURE_PLATE,
        Material.SPRUCE_SAPLING,
        Material.SPRUCE_SHELF,
        Material.SPRUCE_SIGN,
        Material.SPRUCE_SLAB,
        Material.SPRUCE_STAIRS,
        Material.SPRUCE_TRAPDOOR,
        Material.SPRUCE_WOOD,
        Material.STICK,
        Material.STICKY_PISTON,
        Material.STONECUTTER,
        Material.STONE_BRICKS,
        Material.STONE_BRICK_SLAB,
        Material.STONE_BRICK_STAIRS,
        Material.STONE_BRICK_WALL,
        Material.STONE_BUTTON,
        Material.STONE_PRESSURE_PLATE,
        Material.STONE_SLAB,
        Material.STONE_STAIRS,
        Material.STRING,
        Material.STRIPPED_ACACIA_LOG,
        Material.STRIPPED_ACACIA_WOOD,
        Material.STRIPPED_BAMBOO_BLOCK,
        Material.STRIPPED_BIRCH_LOG,
        Material.STRIPPED_BIRCH_WOOD,
        Material.STRIPPED_CHERRY_LOG,
        Material.STRIPPED_CHERRY_WOOD,
        Material.STRIPPED_CRIMSON_HYPHAE,
        Material.STRIPPED_CRIMSON_STEM,
        Material.STRIPPED_DARK_OAK_LOG,
        Material.STRIPPED_DARK_OAK_WOOD,
        Material.STRIPPED_JUNGLE_LOG,
        Material.STRIPPED_JUNGLE_WOOD,
        Material.STRIPPED_MANGROVE_LOG,
        Material.STRIPPED_MANGROVE_WOOD,
        Material.STRIPPED_OAK_LOG,
        Material.STRIPPED_OAK_WOOD,
        Material.STRIPPED_PALE_OAK_LOG,
        Material.STRIPPED_PALE_OAK_WOOD,
        Material.STRIPPED_SPRUCE_LOG,
        Material.STRIPPED_SPRUCE_WOOD,
        Material.STRIPPED_WARPED_HYPHAE,
        Material.STRIPPED_WARPED_STEM,
        Material.SUGAR_CANE,
        Material.SUNFLOWER,
        Material.SWEET_BERRIES,
        Material.TARGET,
        Material.TERRACOTTA,
        Material.TINTED_GLASS,
        Material.TNT,
        Material.TORCH,
        Material.TORCHFLOWER,
        Material.TORCHFLOWER_SEEDS,
        Material.TRAPPED_CHEST,
        Material.TRIPWIRE_HOOK,
        Material.TUFF,
        Material.TUFF_BRICKS,
        Material.TUFF_BRICK_SLAB,
        Material.TUFF_BRICK_STAIRS,
        Material.TUFF_BRICK_WALL,
        Material.TUFF_SLAB,
        Material.TUFF_STAIRS,
        Material.TUFF_WALL,
        Material.TWISTING_VINES,
        Material.VERDANT_FROGLIGHT,
        Material.WARPED_BUTTON,
        Material.WARPED_DOOR,
        Material.WARPED_FENCE,
        Material.WARPED_FENCE_GATE,
        Material.WARPED_FUNGUS,
        Material.WARPED_HANGING_SIGN,
        Material.WARPED_HYPHAE,
        Material.WARPED_PLANKS,
        Material.WARPED_PRESSURE_PLATE,
        Material.WARPED_ROOTS,
        Material.WARPED_SHELF,
        Material.WARPED_SIGN,
        Material.WARPED_SLAB,
        Material.WARPED_STAIRS,
        Material.WARPED_STEM,
        Material.WARPED_TRAPDOOR,
        Material.WARPED_WART_BLOCK,
        Material.WAXED_CHISELED_COPPER,
        Material.WAXED_COPPER_BARS,
        Material.WAXED_COPPER_BLOCK,
        Material.WAXED_COPPER_BULB,
        Material.WAXED_COPPER_CHAIN,
        Material.WAXED_COPPER_CHEST,
        Material.WAXED_COPPER_DOOR,
        Material.WAXED_COPPER_GRATE,
        Material.WAXED_COPPER_LANTERN,
        Material.WAXED_COPPER_TRAPDOOR,
        Material.WAXED_CUT_COPPER,
        Material.WAXED_CUT_COPPER_SLAB,
        Material.WAXED_CUT_COPPER_STAIRS,
        Material.WAXED_EXPOSED_CHISELED_COPPER,
        Material.WAXED_EXPOSED_COPPER,
        Material.WAXED_EXPOSED_COPPER_BARS,
        Material.WAXED_EXPOSED_COPPER_BULB,
        Material.WAXED_EXPOSED_COPPER_CHAIN,
        Material.WAXED_EXPOSED_COPPER_CHEST,
        Material.WAXED_EXPOSED_COPPER_DOOR,
        Material.WAXED_EXPOSED_COPPER_GRATE,
        Material.WAXED_EXPOSED_COPPER_LANTERN,
        Material.WAXED_EXPOSED_COPPER_TRAPDOOR,
        Material.WAXED_EXPOSED_CUT_COPPER,
        Material.WAXED_EXPOSED_CUT_COPPER_SLAB,
        Material.WAXED_EXPOSED_CUT_COPPER_STAIRS,
        Material.WAXED_EXPOSED_LIGHTNING_ROD,
        Material.WAXED_LIGHTNING_ROD,
        Material.WAXED_OXIDIZED_CHISELED_COPPER,
        Material.WAXED_OXIDIZED_COPPER,
        Material.WAXED_OXIDIZED_COPPER_BARS,
        Material.WAXED_OXIDIZED_COPPER_BULB,
        Material.WAXED_OXIDIZED_COPPER_CHAIN,
        Material.WAXED_OXIDIZED_COPPER_CHEST,
        Material.WAXED_OXIDIZED_COPPER_DOOR,
        Material.WAXED_OXIDIZED_COPPER_GRATE,
        Material.WAXED_OXIDIZED_COPPER_LANTERN,
        Material.WAXED_OXIDIZED_COPPER_TRAPDOOR,
        Material.WAXED_OXIDIZED_CUT_COPPER,
        Material.WAXED_OXIDIZED_CUT_COPPER_SLAB,
        Material.WAXED_OXIDIZED_CUT_COPPER_STAIRS,
        Material.WAXED_OXIDIZED_LIGHTNING_ROD,
        Material.WAXED_WEATHERED_CHISELED_COPPER,
        Material.WAXED_WEATHERED_COPPER,
        Material.WAXED_WEATHERED_COPPER_BARS,
        Material.WAXED_WEATHERED_COPPER_BULB,
        Material.WAXED_WEATHERED_COPPER_CHAIN,
        Material.WAXED_WEATHERED_COPPER_CHEST,
        Material.WAXED_WEATHERED_COPPER_DOOR,
        Material.WAXED_WEATHERED_COPPER_GRATE,
        Material.WAXED_WEATHERED_COPPER_LANTERN,
        Material.WAXED_WEATHERED_COPPER_TRAPDOOR,
        Material.WAXED_WEATHERED_CUT_COPPER,
        Material.WAXED_WEATHERED_CUT_COPPER_SLAB,
        Material.WAXED_WEATHERED_CUT_COPPER_STAIRS,
        Material.WAXED_WEATHERED_LIGHTNING_ROD,
        Material.WEATHERED_CHISELED_COPPER,
        Material.WEATHERED_COPPER,
        Material.WEATHERED_COPPER_BARS,
        Material.WEATHERED_COPPER_BULB,
        Material.WEATHERED_COPPER_CHAIN,
        Material.WEATHERED_COPPER_CHEST,
        Material.WEATHERED_COPPER_DOOR,
        Material.WEATHERED_COPPER_GRATE,
        Material.WEATHERED_COPPER_LANTERN,
        Material.WEATHERED_COPPER_TRAPDOOR,
        Material.WEATHERED_CUT_COPPER,
        Material.WEATHERED_CUT_COPPER_SLAB,
        Material.WEATHERED_CUT_COPPER_STAIRS,
        Material.WEATHERED_LIGHTNING_ROD,
        Material.WEEPING_VINES,
        Material.WET_SPONGE,
        Material.WHEAT,
        Material.WHEAT_SEEDS,
        Material.WHITE_BANNER,
        Material.WHITE_BED,
        Material.WHITE_CANDLE,
        Material.WHITE_CARPET,
        Material.WHITE_CONCRETE,
        Material.WHITE_CONCRETE_POWDER,
        Material.WHITE_GLAZED_TERRACOTTA,
        Material.WHITE_SHULKER_BOX,
        Material.WHITE_TERRACOTTA,
        Material.WHITE_TULIP,
        Material.WHITE_WOOL,
        Material.WILDFLOWERS,
        Material.WITHER_ROSE,
        Material.WITHER_SKELETON_SKULL,
        Material.YELLOW_BANNER,
        Material.YELLOW_BED,
        Material.YELLOW_CANDLE,
        Material.YELLOW_CARPET,
        Material.YELLOW_CONCRETE,
        Material.YELLOW_CONCRETE_POWDER,
        Material.YELLOW_GLAZED_TERRACOTTA,
        Material.YELLOW_SHULKER_BOX,
        Material.YELLOW_TERRACOTTA,
        Material.YELLOW_WOOL,
        Material.ZOMBIE_HEAD,
    };

    /** 不支持掉落的方块 → 明确否决原因（中文，点名缺什么）。 */
    static final String[] LOOT_REASONS = {
        "copy_state（需要逐 state 属性系统）",
        "minecraft:dynamic 掉落（陶片图案，需要方块实体内容）",
        "moving_piston 掉落依赖 PistonMovingBlockEntity（本运行时无方块实体模型）",
    };

    // ---- 十六进制常量解码器（大数组专用；类初始化一次，见各数组注释）----

    private static int hexDigit(final char c) {
        if (c >= '0' && c <= '9') {
            return c - '0';
        }
        if (c >= 'a' && c <= 'f') {
            return c - 'a' + 10;
        }
        throw new IllegalStateException("非法十六进制字符：" + c);
    }

    private static byte[] hexToBytes(final String text) {
        final int n = text.length() >> 1;
        final byte[] out = new byte[n];
        for (int i = 0; i < n; i++) {
            out[i] = (byte) ((hexDigit(text.charAt(i << 1)) << 4)
                    | hexDigit(text.charAt((i << 1) + 1)));
        }
        return out;
    }

    private static short[] hexToShorts(final String text) {
        final int n = text.length() >> 2;
        final short[] out = new short[n];
        for (int i = 0; i < n; i++) {
            final int p = i << 2;
            out[i] = (short) ((hexDigit(text.charAt(p)) << 12)
                    | (hexDigit(text.charAt(p + 1)) << 8)
                    | (hexDigit(text.charAt(p + 2)) << 4)
                    | hexDigit(text.charAt(p + 3)));
        }
        return out;
    }

    private static int[] hexToInts(final String text) {
        final int n = text.length() >> 3;
        final int[] out = new int[n];
        for (int i = 0; i < n; i++) {
            final int p = i << 3;
            int v = 0;
            for (int k = 0; k < 8; k++) {
                v = (v << 4) | hexDigit(text.charAt(p + k));
            }
            out[i] = v;
        }
        return out;
    }

    private BlockBehaviorData() {
    }
}
