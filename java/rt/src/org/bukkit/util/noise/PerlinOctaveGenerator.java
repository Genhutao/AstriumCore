// ============================================================================
//  org.bukkit.util.noise.PerlinOctaveGenerator —— 手写真实实现
//
//  语义：与 paper-api 同名类字节码逐指令一致
//  （build/tmp/bukkit-uoe4/javap/api-PerlinOctaveGenerator.txt）；
//  对照上游 GPL 源码 https://raw.githubusercontent.com/Bukkit/Bukkit/master/src/main/java/org/bukkit/util/noise/PerlinOctaveGenerator.java
// ============================================================================
package org.bukkit.util.noise;

import java.util.Random;

import org.bukkit.World;

/** Perlin 多倍频生成器（真实实现）。 */
public class PerlinOctaveGenerator extends OctaveGenerator {

    /**
     * 用世界种子的构造器。
     *
     * @param world 世界
     * @param octaves 倍频数
     */
    public PerlinOctaveGenerator(final World world, final int octaves) {
        this(new Random(world.getSeed()), octaves);
    }

    /**
     * 用种子构造。
     *
     * @param seed 种子
     * @param octaves 倍频数
     */
    public PerlinOctaveGenerator(final long seed, final int octaves) {
        this(new Random(seed), octaves);
    }

    /**
     * 用随机源构造。
     *
     * @param rand 随机源
     * @param octaves 倍频数
     */
    public PerlinOctaveGenerator(final Random rand, final int octaves) {
        super(createOctaves(rand, octaves));
    }

    private static NoiseGenerator[] createOctaves(final Random rand, final int octaves) {
        final NoiseGenerator[] result = new NoiseGenerator[octaves];

        for (int i = 0; i < octaves; i++) {
            result[i] = new PerlinNoiseGenerator(rand);
        }

        return result;
    }
}
