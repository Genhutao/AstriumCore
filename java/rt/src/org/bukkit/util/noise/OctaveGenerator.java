// ============================================================================
//  org.bukkit.util.noise.OctaveGenerator —— 手写真实实现
//
//  语义：与 reference/api/paper-api-1.21.11-…jar 内同名类字节码逐指令一致
//  （build/tmp/bukkit-uoe4/javap/api-OctaveGenerator.txt）；
//  对照上游 GPL 源码 https://raw.githubusercontent.com/Bukkit/Bukkit/master/src/main/java/org/bukkit/util/noise/OctaveGenerator.java
// ============================================================================
package org.bukkit.util.noise;

/** 多倍频噪声基类（真实实现）。 */
public abstract class OctaveGenerator {

    /** 各倍频的生成器（子类注入）。 */
    protected final NoiseGenerator[] octaves;
    /** X 缩放。 */
    protected double xScale = 1;
    /** Y 缩放。 */
    protected double yScale = 1;
    /** Z 缩放。 */
    protected double zScale = 1;

    /**
     * 真实构造器（paper-api 语义：protected，调用方为各 OctaveGenerator 子类）。
     *
     * @param octaves 各倍频生成器
     */
    protected OctaveGenerator(final NoiseGenerator[] octaves) {
        this.octaves = octaves;
    }

    /**
     * 同时设置三个轴的缩放。
     *
     * @param scale 缩放
     */
    public void setScale(final double scale) {
        setXScale(scale);
        setYScale(scale);
        setZScale(scale);
    }

    /**
     * X 缩放。
     *
     * @return X 缩放
     */
    public double getXScale() {
        return xScale;
    }

    /**
     * 设置 X 缩放。
     *
     * @param scale 缩放
     */
    public void setXScale(final double scale) {
        xScale = scale;
    }

    /**
     * Y 缩放。
     *
     * @return Y 缩放
     */
    public double getYScale() {
        return yScale;
    }

    /**
     * 设置 Y 缩放。
     *
     * @param scale 缩放
     */
    public void setYScale(final double scale) {
        yScale = scale;
    }

    /**
     * Z 缩放。
     *
     * @return Z 缩放
     */
    public double getZScale() {
        return zScale;
    }

    /**
     * 设置 Z 缩放。
     *
     * @param scale 缩放
     */
    public void setZScale(final double scale) {
        zScale = scale;
    }

    /**
     * 各倍频生成器的副本。
     *
     * @return 副本
     */
    public NoiseGenerator[] getOctaves() {
        return octaves.clone();
    }

    /**
     * 1D 多倍频噪声。
     *
     * @param x X
     * @param frequency 频率系数
     * @param amplitude 振幅系数
     * @return 噪声值
     */
    public double noise(final double x, final double frequency, final double amplitude) {
        return noise(x, 0, 0, frequency, amplitude);
    }

    /**
     * 1D 多倍频噪声（可归一化）。
     *
     * @param x X
     * @param frequency 频率系数
     * @param amplitude 振幅系数
     * @param normalized 是否归一化
     * @return 噪声值
     */
    public double noise(final double x, final double frequency, final double amplitude,
            final boolean normalized) {
        return noise(x, 0, 0, frequency, amplitude, normalized);
    }

    /**
     * 2D 多倍频噪声。
     *
     * @param x X
     * @param y Y
     * @param frequency 频率系数
     * @param amplitude 振幅系数
     * @return 噪声值
     */
    public double noise(final double x, final double y, final double frequency,
            final double amplitude) {
        return noise(x, y, 0, frequency, amplitude);
    }

    /**
     * 2D 多倍频噪声（可归一化）。
     *
     * @param x X
     * @param y Y
     * @param frequency 频率系数
     * @param amplitude 振幅系数
     * @param normalized 是否归一化
     * @return 噪声值
     */
    public double noise(final double x, final double y, final double frequency,
            final double amplitude, final boolean normalized) {
        return noise(x, y, 0, frequency, amplitude, normalized);
    }

    /**
     * 3D 多倍频噪声。
     *
     * @param x X
     * @param y Y
     * @param z Z
     * @param frequency 频率系数
     * @param amplitude 振幅系数
     * @return 噪声值
     */
    public double noise(final double x, final double y, final double z, final double frequency,
            final double amplitude) {
        return noise(x, y, z, frequency, amplitude, false);
    }

    /**
     * 3D 多倍频噪声（可归一化）。
     *
     * @param x X
     * @param y Y
     * @param z Z
     * @param frequency 频率系数
     * @param amplitude 振幅系数
     * @param normalized 是否归一化
     * @return 噪声值
     */
    public double noise(double x, double y, double z, final double frequency,
            final double amplitude, final boolean normalized) {
        double result = 0;
        double amp = 1;
        double freq = 1;
        double max = 0;

        x *= xScale;
        y *= yScale;
        z *= zScale;

        for (final NoiseGenerator octave : octaves) {
            result += octave.noise(x * freq, y * freq, z * freq) * amp;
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
