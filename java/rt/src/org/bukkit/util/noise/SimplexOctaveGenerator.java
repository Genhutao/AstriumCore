// ============================================================================
//  org.bukkit.util.noise.SimplexOctaveGenerator —— 手写真实实现
//
//  语义：与 paper-api 同名类字节码逐指令一致
//  （build/tmp/bukkit-uoe4/javap/api-SimplexOctaveGenerator.txt）；
//  对照上游 GPL 源码 https://raw.githubusercontent.com/Bukkit/Bukkit/master/src/main/java/org/bukkit/util/noise/SimplexOctaveGenerator.java
// ============================================================================
package org.bukkit.util.noise;

import java.util.Random;

import org.bukkit.World;

/** Simplex 多倍频生成器（真实实现）。 */
public class SimplexOctaveGenerator extends OctaveGenerator {

    private double wScale = 1;

    /**
     * 用世界种子构造。
     *
     * @param world 世界
     * @param octaves 倍频数
     */
    public SimplexOctaveGenerator(final World world, final int octaves) {
        this(new Random(world.getSeed()), octaves);
    }

    /**
     * 用种子构造。
     *
     * @param seed 种子
     * @param octaves 倍频数
     */
    public SimplexOctaveGenerator(final long seed, final int octaves) {
        this(new Random(seed), octaves);
    }

    /**
     * 用随机源构造。
     *
     * @param rand 随机源
     * @param octaves 倍频数
     */
    public SimplexOctaveGenerator(final Random rand, final int octaves) {
        super(createOctaves(rand, octaves));
    }

    @Override
    public void setScale(final double scale) {
        super.setScale(scale);
        setWScale(scale);
    }

    /**
     * W 缩放。
     *
     * @return W 缩放
     */
    public double getWScale() {
        return wScale;
    }

    /**
     * 设置 W 缩放。
     *
     * @param scale 缩放
     */
    public void setWScale(final double scale) {
        wScale = scale;
    }

    /**
     * 4D 多倍频噪声。
     *
     * @param x X
     * @param y Y
     * @param z Z
     * @param w W
     * @param frequency 频率系数
     * @param amplitude 振幅系数
     * @return 噪声值
     */
    public double noise(final double x, final double y, final double z, final double w,
            final double frequency, final double amplitude) {
        return noise(x, y, z, w, frequency, amplitude, false);
    }

    /**
     * 4D 多倍频噪声（可归一化）。
     *
     * @param x X
     * @param y Y
     * @param z Z
     * @param w W
     * @param frequency 频率系数
     * @param amplitude 振幅系数
     * @param normalized 是否归一化
     * @return 噪声值
     */
    public double noise(double x, double y, double z, double w, final double frequency,
            final double amplitude, final boolean normalized) {
        double result = 0;
        double amp = 1;
        double freq = 1;
        double max = 0;

        x *= xScale;
        y *= yScale;
        z *= zScale;
        w *= wScale;

        for (final NoiseGenerator octave : octaves) {
            result += ((SimplexNoiseGenerator) octave).noise(x * freq, y * freq, z * freq, w * freq)
                    * amp;
            max += amp;
            freq *= frequency;
            amp *= amplitude;
        }

        if (normalized) {
            result /= max;
        }

        return result;
    }

    private static NoiseGenerator[] createOctaves(final Random rand, final int octaves) {
        final NoiseGenerator[] result = new NoiseGenerator[octaves];

        for (int i = 0; i < octaves; i++) {
            result[i] = new SimplexNoiseGenerator(rand);
        }

        return result;
    }
}
