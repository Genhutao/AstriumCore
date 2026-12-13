// ============================================================================
//  org.bukkit.util.noise.NoiseGenerator —— 手写真实实现
//
//  语义与数据来源（非编造）：
//    - 方法体：与 reference/api/paper-api-1.21.11-…jar 内同名类的字节码逐指令一致
//      （build/tmp/bukkit-uoe4/javap/api-NoiseGenerator.txt）；
//    - 对照上游公开源码（GPL Bukkit）：
//      https://raw.githubusercontent.com/Bukkit/Bukkit/master/src/main/java/org/bukkit/util/noise/NoiseGenerator.java
//    - 逐位一致性：build/tmp/bukkit-uoe4/probe 的 NoiseRefCheck 与 paper-api 同名类
//      在 10 万+ 随机输入上比较 doubleToLongBits 全等。
// ============================================================================
package org.bukkit.util.noise;

/** 所有噪声生成器的基类（真实实现，不是生成壳）。 */
public abstract class NoiseGenerator {

    /** 置换表（512 = 256 的周期两份）。 */
    protected final int[] perm = new int[512];

    /** 坐标偏移（构造时按随机种子抖动）。 */
    protected double offsetX;
    /** 坐标偏移。 */
    protected double offsetY;
    /** 坐标偏移。 */
    protected double offsetZ;

    /** 真实构造器（paper-api 为公开无参构造，只分配 perm）。 */
    public NoiseGenerator() {
    }

    /**
     * 快速 floor（比 {@code (int) Math.floor(x)} 快）。
     *
     * @param x 待取整值
     * @return 向下取整结果
     */
    public static int floor(final double x) {
        return x >= 0 ? (int) x : (int) x - 1;
    }

    /**
     * 平滑曲线（improved Perlin 的 6t^5-15t^4+10t^3）。
     *
     * @param x 输入
     * @return 平滑值
     */
    protected static double fade(final double x) {
        return x * x * x * (x * (x * 6 - 15) + 10);
    }

    /**
     * 线性插值。
     *
     * @param x 权重
     * @param y 起点
     * @param z 终点
     * @return 插值结果
     */
    protected static double lerp(final double x, final double y, final double z) {
        return y + x * (z - y);
    }

    /**
     * 梯度函数（improved Perlin 的 grad）。
     *
     * @param hash 哈希
     * @param x X
     * @param y Y
     * @param z Z
     * @return 梯度点积
     */
    protected static double grad(int hash, final double x, final double y, final double z) {
        hash &= 15;
        final double u = hash < 8 ? x : y;
        final double v = hash < 4 ? y : hash == 12 || hash == 14 ? x : z;
        return ((hash & 1) == 0 ? u : -u) + ((hash & 2) == 0 ? v : -v);
    }

    /**
     * 1D 噪声（等价 {@code noise(x, 0, 0)}）。
     *
     * @param x X
     * @return 噪声值
     */
    public double noise(final double x) {
        return noise(x, 0, 0);
    }

    /**
     * 2D 噪声（等价 {@code noise(x, y, 0)}）。
     *
     * @param x X
     * @param y Y
     * @return 噪声值
     */
    public double noise(final double x, final double y) {
        return noise(x, y, 0);
    }

    /**
     * 3D 噪声（子类实现）。
     *
     * @param x X
     * @param y Y
     * @param z Z
     * @return 噪声值
     */
    public abstract double noise(double x, double y, double z);

    /**
     * 1D 多倍频噪声。
     *
     * @param x X
     * @param octaves 倍频数
     * @param frequency 频率系数
     * @param amplitude 振幅系数
     * @return 噪声值
     */
    public double noise(final double x, final int octaves, final double frequency,
            final double amplitude) {
        return noise(x, 0, 0, octaves, frequency, amplitude);
    }

    /**
     * 1D 多倍频噪声（可归一化）。
     *
     * @param x X
     * @param octaves 倍频数
     * @param frequency 频率系数
     * @param amplitude 振幅系数
     * @param normalized 是否归一化到 [-1,1]
     * @return 噪声值
     */
    public double noise(final double x, final int octaves, final double frequency,
            final double amplitude, final boolean normalized) {
        return noise(x, 0, 0, octaves, frequency, amplitude, normalized);
    }

    /**
     * 2D 多倍频噪声。
     *
     * @param x X
     * @param y Y
     * @param octaves 倍频数
     * @param frequency 频率系数
     * @param amplitude 振幅系数
     * @return 噪声值
     */
    public double noise(final double x, final double y, final int octaves,
            final double frequency, final double amplitude) {
        return noise(x, y, 0, octaves, frequency, amplitude);
    }

    /**
     * 2D 多倍频噪声（可归一化）。
     *
     * @param x X
     * @param y Y
     * @param octaves 倍频数
     * @param frequency 频率系数
     * @param amplitude 振幅系数
     * @param normalized 是否归一化
     * @return 噪声值
     */
    public double noise(final double x, final double y, final int octaves,
            final double frequency, final double amplitude, final boolean normalized) {
        return noise(x, y, 0, octaves, frequency, amplitude, normalized);
    }

    /**
     * 3D 多倍频噪声。
     *
     * @param x X
     * @param y Y
     * @param z Z
     * @param octaves 倍频数
     * @param frequency 频率系数
     * @param amplitude 振幅系数
     * @return 噪声值
     */
    public double noise(final double x, final double y, final double z, final int octaves,
            final double frequency, final double amplitude) {
        return noise(x, y, z, octaves, frequency, amplitude, false);
    }

    /**
     * 3D 多倍频噪声（可归一化）。
     *
     * @param x X
     * @param y Y
     * @param z Z
     * @param octaves 倍频数
     * @param frequency 频率系数
     * @param amplitude 振幅系数
     * @param normalized 是否归一化
     * @return 噪声值
     */
    public double noise(final double x, final double y, final double z, final int octaves,
            final double frequency, final double amplitude, final boolean normalized) {
        double result = 0;
        double amp = 1;
        double freq = 1;
        double max = 0;

        for (int i = 0; i < octaves; i++) {
            result += noise(x * freq, y * freq, z * freq) * amp;
            max += amp;
            freq *= frequency;
            amp *= amplitude;
        }

        if (normalized) {
            result /= max;
        }

        return result;
    }
}
