package com.mcchajian.rt.inventory;

import org.bukkit.Material;

import com.mcchajian.rt.BlockRegistry;

/**
 * 方块/物品的**燃烧真值**（B5 修复；Paper 1.21.11 语义）。
 *
 * <p><b>数据来源</b>：{@link FirePropsData}（生成物）←
 * {@code reference/mcdata/fire_props.json} ←
 * {@code tools/codegen/lootgen/probe/FirePropsProbe.java}（真实 Paper 服务端 NMS：
 * {@code BlockState.ignitedByLava()} 与 {@code FireBlock.igniteOdds}）。索引 =
 * {@code blocks.json} 行号 = 方块注册序；{@code Material → blockIndex} 走
 * {@link BlockRegistry#blockIndexOf(Material)}（纯 Java 生成表，0 JNI）。
 *
 * <p><b>Paper 语义（{@code javap -c CraftBlockType} 逐指令核对）</b>：
 * <ul>
 *   <li>{@code BlockType#isFlammable()} = {@code defaultBlockState().ignitedByLava()}
 *       —— 即本表 bit0；</li>
 *   <li>{@code BlockType#isBurnable()} = {@code Blocks.FIRE.igniteOdds.getOrDefault(block,0)>0}
 *       —— 即本表 bit1。<b>两者在 1.21.11 不是同一张表</b>（139 个方块只在 ignited、
 *       33 个只在 igniteOdds），因此必须分别导出，不能拿 {@code BlockBehavior.isBurnable}
 *       一个布尔代替（那个是 ignited 表）。</li>
 * </ul>
 *
 * <p>非方块 Material（纯物品，如 APPLE）两个查询都返回 {@code false}
 * （Paper：{@code asBlockType()==null} → false）。
 */
public final class FireProps {

    private static final byte[] FLAGS = FirePropsData.flags();

    private FireProps() {
    }

    /** {@code Material#isFlammable}：该材料默认可被岩浆点燃（= Paper ignitedByLava 表）。 */
    public static boolean isFlammable(final Material material) {
        final int block = BlockRegistry.blockIndexOf(material);
        return block >= 0 && (FLAGS[block] & 1) != 0;
    }

    /** {@code Material#isBurnable}：该材料可作燃料/可被火点燃（= Paper igniteOdds 表）。 */
    public static boolean isBurnable(final Material material) {
        final int block = BlockRegistry.blockIndexOf(material);
        return block >= 0 && (FLAGS[block] & 2) != 0;
    }

    /** 方块数（诊断）。 */
    public static int blockCount() {
        return FirePropsData.BLOCK_COUNT;
    }

    /** blockIndex 的 igniteOdds 是否 > 0（Paper isBurnable 真值；诊断/自检用）。 */
    public static boolean hasIgniteOdds(final int blockIndex) {
        return blockIndex >= 0 && blockIndex < FLAGS.length && (FLAGS[blockIndex] & 2) != 0;
    }

    /** blockIndex 的 ignitedByLava（Paper isFlammable 真值；诊断/自检用）。 */
    public static boolean isIgnitedByLava(final int blockIndex) {
        return blockIndex >= 0 && blockIndex < FLAGS.length && (FLAGS[blockIndex] & 1) != 0;
    }
}
