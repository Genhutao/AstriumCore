// ============================================================================
//  org.bukkit.util.noise.SimplexNoiseGenerator —— 手写真实实现
//
//  语义与数据来源（非编造）：
//    - 梯度表 grad4 / simplex 表：从 paper-api 同名类反射导出
//      （build/tmp/bukkit-uoe4/refdata.json，DumpBukkitData 生成）；
//    - 方法体：与 paper-api 字节码逐指令一致
//      （build/tmp/bukkit-uoe4/javap/api-SimplexNoiseGenerator.txt）；
//      对照上游 GPL 源码 https://raw.githubusercontent.com/Bukkit/Bukkit/master/src/main/java/org/bukkit/util/noise/SimplexNoiseGenerator.java
//    - 注意：1.21.11 的 offsetW 是**实例字段**（不是上游源码里的 static），
//      按 paper-api 字节码实现（static getNoise 用 offsetW=0 的单例）。
//    - 逐位一致性：NoiseRefCheck 对 paper-api 同名类在 10 万+ 随机输入上 doubleToLongBits 全等。
// ============================================================================
package org.bukkit.util.noise;

import java.util.Random;

import org.bukkit.World;

/**
 * 基于 simplex 的噪声（Gustavson 论文的实现，Bukkit 1.21.11 版本）。
 */
public class SimplexNoiseGenerator extends PerlinNoiseGenerator {

    /** sqrt(3)。 */
    protected static final double SQRT_3 = Math.sqrt(3);
    /** sqrt(5)。 */
    protected static final double SQRT_5 = Math.sqrt(5);
    /** 2D 斜切系数。 */
    protected static final double F2 = 0.5 * (SQRT_3 - 1);
    /** 2D 反斜切系数。 */
    protected static final double G2 = (3 - SQRT_3) / 6;
    /** 2D 第三角偏移。 */
    protected static final double G22 = G2 * 2.0 - 1;
    /** 3D 斜切系数。 */
    protected static final double F3 = 1.0 / 3.0;
    /** 3D 反斜切系数。 */
    protected static final double G3 = 1.0 / 6.0;
    /** 4D 斜切系数。 */
    protected static final double F4 = (SQRT_5 - 1.0) / 4.0;
    /** 4D 反斜切系数。 */
    protected static final double G4 = (5.0 - SQRT_5) / 20.0;
    /** 4D 第二角偏移。 */
    protected static final double G42 = G4 * 2.0;
    /** 4D 第三角偏移。 */
    protected static final double G43 = G4 * 3.0;
    /** 4D 第四角偏移。 */
    protected static final double G44 = G4 * 4.0 - 1.0;
    /** 4D 梯度方向。 */
    protected static final int[][] grad4 = {
        {0, 1, 1, 1},
        {0, 1, 1, -1},
        {0, 1, -1, 1},
        {0, 1, -1, -1},
        {0, -1, 1, 1},
        {0, -1, 1, -1},
        {0, -1, -1, 1},
        {0, -1, -1, -1},
        {1, 0, 1, 1},
        {1, 0, 1, -1},
        {1, 0, -1, 1},
        {1, 0, -1, -1},
        {-1, 0, 1, 1},
        {-1, 0, 1, -1},
        {-1, 0, -1, 1},
        {-1, 0, -1, -1},
        {1, 1, 0, 1},
        {1, 1, 0, -1},
        {1, -1, 0, 1},
        {1, -1, 0, -1},
        {-1, 1, 0, 1},
        {-1, 1, 0, -1},
        {-1, -1, 0, 1},
        {-1, -1, 0, -1},
        {1, 1, 1, 0},
        {1, 1, -1, 0},
        {1, -1, 1, 0},
        {1, -1, -1, 0},
        {-1, 1, 1, 0},
        {-1, 1, -1, 0},
        {-1, -1, 1, 0},
        {-1, -1, -1, 0},
    };
    /** 4D simplex 遍历顺序。 */
    protected static final int[][] simplex = {
        {0, 1, 2, 3},
        {0, 1, 3, 2},
        {0, 0, 0, 0},
        {0, 2, 3, 1},
        {0, 0, 0, 0},
        {0, 0, 0, 0},
        {0, 0, 0, 0},
        {1, 2, 3, 0},
        {0, 2, 1, 3},
        {0, 0, 0, 0},
        {0, 3, 1, 2},
        {0, 3, 2, 1},
        {0, 0, 0, 0},
        {0, 0, 0, 0},
        {0, 0, 0, 0},
        {1, 3, 2, 0},
        {0, 0, 0, 0},
        {0, 0, 0, 0},
        {0, 0, 0, 0},
        {0, 0, 0, 0},
        {0, 0, 0, 0},
        {0, 0, 0, 0},
        {0, 0, 0, 0},
        {0, 0, 0, 0},
        {1, 2, 0, 3},
        {0, 0, 0, 0},
        {1, 3, 0, 2},
        {0, 0, 0, 0},
        {0, 0, 0, 0},
        {0, 0, 0, 0},
        {2, 3, 0, 1},
        {2, 3, 1, 0},
        {1, 0, 2, 3},
        {1, 0, 3, 2},
        {0, 0, 0, 0},
        {0, 0, 0, 0},
        {0, 0, 0, 0},
        {2, 0, 3, 1},
        {0, 0, 0, 0},
        {2, 1, 3, 0},
        {0, 0, 0, 0},
        {0, 0, 0, 0},
        {0, 0, 0, 0},
        {0, 0, 0, 0},
        {0, 0, 0, 0},
        {0, 0, 0, 0},
        {0, 0, 0, 0},
        {0, 0, 0, 0},
        {2, 0, 1, 3},
        {0, 0, 0, 0},
        {0, 0, 0, 0},
        {0, 0, 0, 0},
        {3, 0, 1, 2},
        {3, 0, 2, 1},
        {0, 0, 0, 0},
        {3, 1, 2, 0},
        {2, 1, 0, 3},
        {0, 0, 0, 0},
        {0, 0, 0, 0},
        {0, 0, 0, 0},
        {3, 1, 0, 2},
        {0, 0, 0, 0},
        {3, 2, 0, 1},
        {3, 2, 1, 0},
    };
    /** W 轴偏移（1.21.11 为实例字段）。 */
    protected double offsetW;
    private static final SimplexNoiseGenerator instance = new SimplexNoiseGenerator();

    /** 无参构造（父类固定置换表，offsetW=0）。 */
    protected SimplexNoiseGenerator() {
        super();
    }

    /**
     * 用世界种子构造。
     *
     * @param world 世界
     */
    public SimplexNoiseGenerator(final World world) {
        this(new Random(world.getSeed()));
    }

    /**
     * 用种子构造。
     *
     * @param seed 种子
     */
    public SimplexNoiseGenerator(final long seed) {
        this(new Random(seed));
    }

    /**
     * 用随机源构造。
     *
     * @param rand 随机源
     */
    public SimplexNoiseGenerator(final Random rand) {
        super(rand);
        offsetW = rand.nextDouble() * 256;
    }

    /**
     * 2D 梯度点积。
     *
     * @param g 梯度
     * @param x X
     * @param y Y
     * @return 点积
     */
    protected static double dot(final int[] g, final double x, final double y) {
        return g[0] * x + g[1] * y;
    }

    /**
     * 3D 梯度点积。
     *
     * @param g 梯度
     * @param x X
     * @param y Y
     * @param z Z
     * @return 点积
     */
    protected static double dot(final int[] g, final double x, final double y, final double z) {
        return g[0] * x + g[1] * y + g[2] * z;
    }

    /**
     * 4D 梯度点积。
     *
     * @param g 梯度
     * @param x X
     * @param y Y
     * @param z Z
     * @param w W
     * @return 点积
     */
    protected static double dot(final int[] g, final double x, final double y, final double z,
            final double w) {
        return g[0] * x + g[1] * y + g[2] * z + g[3] * w;
    }

    /**
     * 1D 无种子噪声。
     *
     * @param xin X
     * @return 噪声值
     */
    public static double getNoise(final double xin) {
        return instance.noise(xin);
    }

    /**
     * 2D 无种子噪声。
     *
     * @param xin X
     * @param yin Y
     * @return 噪声值
     */
    public static double getNoise(final double xin, final double yin) {
        return instance.noise(xin, yin);
    }

    /**
     * 3D 无种子噪声。
     *
     * @param xin X
     * @param yin Y
     * @param zin Z
     * @return 噪声值
     */
    public static double getNoise(final double xin, final double yin, final double zin) {
        return instance.noise(xin, yin, zin);
    }

    /**
     * 4D 无种子噪声。
     *
     * @param x X
     * @param y Y
     * @param z Z
     * @param w W
     * @return 噪声值
     */
    public static double getNoise(final double x, final double y, final double z, final double w) {
        return instance.noise(x, y, z, w);
    }

    @Override
    public double noise(double xin, double yin, double zin) {
        xin += offsetX;
        yin += offsetY;
        zin += offsetZ;

        final double n0;
        final double n1;
        final double n2;
        final double n3;

        // Skew the input space to determine which simplex cell we're in
        final double s = (xin + yin + zin) * F3;
        final int i = floor(xin + s);
        final int j = floor(yin + s);
        final int k = floor(zin + s);
        final double t = (i + j + k) * G3;
        final double x0f = i - t;
        final double y0f = j - t;
        final double z0f = k - t;
        final double x0 = xin - x0f;
        final double y0 = yin - y0f;
        final double z0 = zin - z0f;

        final int i1;
        final int j1;
        final int k1;
        final int i2;
        final int j2;
        final int k2;
        if (x0 >= y0) {
            if (y0 >= z0) {
                i1 = 1;
                j1 = 0;
                k1 = 0;
                i2 = 1;
                j2 = 1;
                k2 = 0;
            } else if (x0 >= z0) {
                i1 = 1;
                j1 = 0;
                k1 = 0;
                i2 = 1;
                j2 = 0;
                k2 = 1;
            } else {
                i1 = 0;
                j1 = 0;
                k1 = 1;
                i2 = 1;
                j2 = 0;
                k2 = 1;
            }
        } else {
            if (y0 < z0) {
                i1 = 0;
                j1 = 0;
                k1 = 1;
                i2 = 0;
                j2 = 1;
                k2 = 1;
            } else if (x0 < z0) {
                i1 = 0;
                j1 = 1;
                k1 = 0;
                i2 = 0;
                j2 = 1;
                k2 = 1;
            } else {
                i1 = 0;
                j1 = 1;
                k1 = 0;
                i2 = 1;
                j2 = 1;
                k2 = 0;
            }
        }

        final double x1 = x0 - i1 + G3;
        final double y1 = y0 - j1 + G3;
        final double z1 = z0 - k1 + G3;
        final double x2 = x0 - i2 + 2.0 * G3;
        final double y2 = y0 - j2 + 2.0 * G3;
        final double z2 = z0 - k2 + 2.0 * G3;
        final double x3 = x0 - 1.0 + 3.0 * G3;
        final double y3 = y0 - 1.0 + 3.0 * G3;
        final double z3 = z0 - 1.0 + 3.0 * G3;

        final int ii = i & 255;
        final int jj = j & 255;
        final int kk = k & 255;
        final int gi0 = perm[ii + perm[jj + perm[kk]]] % 12;
        final int gi1 = perm[ii + i1 + perm[jj + j1 + perm[kk + k1]]] % 12;
        final int gi2 = perm[ii + i2 + perm[jj + j2 + perm[kk + k2]]] % 12;
        final int gi3 = perm[ii + 1 + perm[jj + 1 + perm[kk + 1]]] % 12;

        double t0 = 0.6 - x0 * x0 - y0 * y0 - z0 * z0;
        if (t0 < 0) {
            n0 = 0.0;
        } else {
            t0 *= t0;
            n0 = t0 * t0 * dot(grad3[gi0], x0, y0, z0);
        }

        double t1 = 0.6 - x1 * x1 - y1 * y1 - z1 * z1;
        if (t1 < 0) {
            n1 = 0.0;
        } else {
            t1 *= t1;
            n1 = t1 * t1 * dot(grad3[gi1], x1, y1, z1);
        }

        double t2 = 0.6 - x2 * x2 - y2 * y2 - z2 * z2;
        if (t2 < 0) {
            n2 = 0.0;
        } else {
            t2 *= t2;
            n2 = t2 * t2 * dot(grad3[gi2], x2, y2, z2);
        }

        double t3 = 0.6 - x3 * x3 - y3 * y3 - z3 * z3;
        if (t3 < 0) {
            n3 = 0.0;
        } else {
            t3 *= t3;
            n3 = t3 * t3 * dot(grad3[gi3], x3, y3, z3);
        }

        return 32.0 * (n0 + n1 + n2 + n3);
    }

    @Override
    public double noise(double xin, double yin) {
        xin += offsetX;
        yin += offsetY;

        final double n0;
        final double n1;
        final double n2;

        final double s = (xin + yin) * F2;
        final int i = floor(xin + s);
        final int j = floor(yin + s);
        final double t = (i + j) * G2;
        final double x0f = i - t;
        final double y0f = j - t;
        final double x0 = xin - x0f;
        final double y0 = yin - y0f;

        final int i1;
        final int j1;
        if (x0 > y0) {
            i1 = 1;
            j1 = 0;
        } else {
            i1 = 0;
            j1 = 1;
        }

        final double x1 = x0 - i1 + G2;
        final double y1 = y0 - j1 + G2;
        final double x2 = x0 + G22;
        final double y2 = y0 + G22;

        final int ii = i & 255;
        final int jj = j & 255;
        final int gi0 = perm[ii + perm[jj]] % 12;
        final int gi1 = perm[ii + i1 + perm[jj + j1]] % 12;
        final int gi2 = perm[ii + 1 + perm[jj + 1]] % 12;

        double t0 = 0.5 - x0 * x0 - y0 * y0;
        if (t0 < 0) {
            n0 = 0.0;
        } else {
            t0 *= t0;
            n0 = t0 * t0 * dot(grad3[gi0], x0, y0);
        }

        double t1 = 0.5 - x1 * x1 - y1 * y1;
        if (t1 < 0) {
            n1 = 0.0;
        } else {
            t1 *= t1;
            n1 = t1 * t1 * dot(grad3[gi1], x1, y1);
        }

        double t2 = 0.5 - x2 * x2 - y2 * y2;
        if (t2 < 0) {
            n2 = 0.0;
        } else {
            t2 *= t2;
            n2 = t2 * t2 * dot(grad3[gi2], x2, y2);
        }

        return 70.0 * (n0 + n1 + n2);
    }

    /**
     * 4D simplex 噪声。
     *
     * @param x X
     * @param y Y
     * @param z Z
     * @param w W
     * @return 噪声值
     */
    public double noise(double x, double y, double z, double w) {
        x += offsetX;
        y += offsetY;
        z += offsetZ;
        w += offsetW;

        final double n0;
        final double n1;
        final double n2;
        final double n3;
        final double n4;

        final double s = (x + y + z + w) * F4;
        final int i = floor(x + s);
        final int j = floor(y + s);
        final int k = floor(z + s);
        final int l = floor(w + s);

        final double t = (i + j + k + l) * G4;
        final double x0f = i - t;
        final double y0f = j - t;
        final double z0f = k - t;
        final double w0f = l - t;
        final double x0 = x - x0f;
        final double y0 = y - y0f;
        final double z0 = z - z0f;
        final double w0 = w - w0f;

        final int c1 = x0 > y0 ? 32 : 0;
        final int c2 = x0 > z0 ? 16 : 0;
        final int c3 = y0 > z0 ? 8 : 0;
        final int c4 = x0 > w0 ? 4 : 0;
        final int c5 = y0 > w0 ? 2 : 0;
        final int c6 = z0 > w0 ? 1 : 0;
        final int c = c1 + c2 + c3 + c4 + c5 + c6;

        final int i1 = simplex[c][0] >= 3 ? 1 : 0;
        final int j1 = simplex[c][1] >= 3 ? 1 : 0;
        final int k1 = simplex[c][2] >= 3 ? 1 : 0;
        final int l1 = simplex[c][3] >= 3 ? 1 : 0;

        final int i2 = simplex[c][0] >= 2 ? 1 : 0;
        final int j2 = simplex[c][1] >= 2 ? 1 : 0;
        final int k2 = simplex[c][2] >= 2 ? 1 : 0;
        final int l2 = simplex[c][3] >= 2 ? 1 : 0;

        final int i3 = simplex[c][0] >= 1 ? 1 : 0;
        final int j3 = simplex[c][1] >= 1 ? 1 : 0;
        final int k3 = simplex[c][2] >= 1 ? 1 : 0;
        final int l3 = simplex[c][3] >= 1 ? 1 : 0;

        final double x1 = x0 - i1 + G4;
        final double y1 = y0 - j1 + G4;
        final double z1 = z0 - k1 + G4;
        final double w1 = w0 - l1 + G4;

        final double x2 = x0 - i2 + G42;
        final double y2 = y0 - j2 + G42;
        final double z2 = z0 - k2 + G42;
        final double w2 = w0 - l2 + G42;

        final double x3 = x0 - i3 + G43;
        final double y3 = y0 - j3 + G43;
        final double z3 = z0 - k3 + G43;
        final double w3 = w0 - l3 + G43;

        final double x4 = x0 + G44;
        final double y4 = y0 + G44;
        final double z4 = z0 + G44;
        final double w4 = w0 + G44;

        final int ii = i & 255;
        final int jj = j & 255;
        final int kk = k & 255;
        final int ll = l & 255;

        final int gi0 = perm[ii + perm[jj + perm[kk + perm[ll]]]] % 32;
        final int gi1 = perm[ii + i1 + perm[jj + j1 + perm[kk + k1 + perm[ll + l1]]]] % 32;
        final int gi2 = perm[ii + i2 + perm[jj + j2 + perm[kk + k2 + perm[ll + l2]]]] % 32;
        final int gi3 = perm[ii + i3 + perm[jj + j3 + perm[kk + k3 + perm[ll + l3]]]] % 32;
        final int gi4 = perm[ii + 1 + perm[jj + 1 + perm[kk + 1 + perm[ll + 1]]]] % 32;

        double t0 = 0.6 - x0 * x0 - y0 * y0 - z0 * z0 - w0 * w0;
        if (t0 < 0) {
            n0 = 0.0;
        } else {
            t0 *= t0;
            n0 = t0 * t0 * dot(grad4[gi0], x0, y0, z0, w0);
        }

        double t1 = 0.6 - x1 * x1 - y1 * y1 - z1 * z1 - w1 * w1;
        if (t1 < 0) {
            n1 = 0.0;
        } else {
            t1 *= t1;
            n1 = t1 * t1 * dot(grad4[gi1], x1, y1, z1, w1);
        }

        double t2 = 0.6 - x2 * x2 - y2 * y2 - z2 * z2 - w2 * w2;
        if (t2 < 0) {
            n2 = 0.0;
        } else {
            t2 *= t2;
            n2 = t2 * t2 * dot(grad4[gi2], x2, y2, z2, w2);
        }

        double t3 = 0.6 - x3 * x3 - y3 * y3 - z3 * z3 - w3 * w3;
        if (t3 < 0) {
            n3 = 0.0;
        } else {
            t3 *= t3;
            n3 = t3 * t3 * dot(grad4[gi3], x3, y3, z3, w3);
        }

        double t4 = 0.6 - x4 * x4 - y4 * y4 - z4 * z4 - w4 * w4;
        if (t4 < 0) {
            n4 = 0.0;
        } else {
            t4 *= t4;
            n4 = t4 * t4 * dot(grad4[gi4], x4, y4, z4, w4);
        }

        return 27.0 * (n0 + n1 + n2 + n3 + n4);
    }

    /**
     * 单例（无种子）。
     *
     * @return 单例
     */
    public static SimplexNoiseGenerator getInstance() {
        return instance;
    }
}
