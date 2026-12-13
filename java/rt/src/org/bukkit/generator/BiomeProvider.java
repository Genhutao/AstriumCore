package org.bukkit.generator;

import org.bukkit.block.Biome;

import java.util.List;

/**
 * 区块生成器的生物群系来源（paper-api 1.21.11 的抽象类）。
 *
 * <p><b>为什么手写</b>：本运行时由 codegen 生成的 API 壳把构造器写成
 * {@code public BiomeProvider() throws Throwable { throw new UnsupportedOperationException("stub"); }}
 * —— 生成壳无法被子类化（子类构造器必然执行 super() 而抛异常）。为了给
 * {@code World#getBiomeProvider()} 返回一个<b>真实可查询</b>的 provider（P1-12：
 * 群系数据来自 native 存档，见 {@code com.mcchajian.rt.bukkit.McWorld} 的
 * {@code NativeBiomeProvider}），这里按 paper-api 的同一签名手写最小实现。
 *
 * <p>语义与 paper-api 一致：
 * <ul>
 *   <li>{@link #getBiome(WorldInfo, int, int, int)} 抽象（4 参版本由子类实现）；</li>
 *   <li>5 参重载默认委托给 4 参版本（与原版字节码逐条一致）；</li>
 *   <li>{@link #getBiomes(WorldInfo)} 抽象（返回该世界全部可能的群系）。</li>
 * </ul>
 *
 * <p>本类列入 {@code tools/codegen/skip-runtime.txt}（生成器跳过，避免手写类被
 * 生成壳覆盖）。
 */
public abstract class BiomeProvider {

    public BiomeProvider() {
        // 真实构造器：不加任何"生成壳"的 throw（否则无法子类化）。
    }

    /**
     * 取 (x,y,z) 处的生物群系（区块生成语义）。
     *
     * @return 真实群系；无数据时由实现抛出明确异常（绝不返回编造值）
     */
    public abstract Biome getBiome(WorldInfo worldInfo, int x, int y, int z);

    /**
     * 5 参重载：默认委托给 4 参版本（与原版 paper-api 默认实现一致）。
     */
    public Biome getBiome(final WorldInfo worldInfo, final int x, final int y, final int z,
                          final BiomeParameterPoint biomeParameterPoint) {
        return getBiome(worldInfo, x, y, z);
    }

    /**
     * 该世界可能出现的全部群系（按注册顺序）。
     */
    public abstract List<Biome> getBiomes(WorldInfo worldInfo);
}
