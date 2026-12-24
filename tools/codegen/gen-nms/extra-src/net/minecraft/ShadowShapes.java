package net.minecraft;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.List;

/** 1.21.11 intermediary Shapes/Block.box. Own geometry on the shape, not in a global handle table. */
public final class ShadowShapes {
    private static final double EPS = 1.0E-7;
    private static final Geometry EMPTY = new Geometry(List.of());
    private static final Geometry BLOCK = new Geometry(List.of(new double[] {0, 0, 0, 1, 1, 1}));

    private ShadowShapes() {}

    // BooleanOp's sixteen constants, in declaration order, are exactly these truth tables.
    public record Operation(int mask) implements class_247 {
        @Override public boolean apply(boolean left, boolean right) {
            int bit = (left ? 2 : 0) | (right ? 1 : 0);
            return (mask & (1 << bit)) != 0;
        }
    }

    private static final class Geometry extends class_265 {
        final List<double[]> boxes;
        Geometry(List<double[]> boxes) { this.boxes = boxes; }

        @Override public boolean method_1110() { return boxes.isEmpty(); } // isEmpty

        @Override public void method_1089(class_259.class_260 consumer) { // forAllBoxes
            for (double[] b : boxes) consumer.consume(b[0], b[1], b[2], b[3], b[4], b[5]);
        }

        @Override public class_265 method_1096(double x, double y, double z) { // move
            if (boxes.isEmpty()) return this;
            List<double[]> shifted = new ArrayList<>(boxes.size());
            for (double[] b : boxes) shifted.add(new double[] {
                    b[0] + x, b[1] + y, b[2] + z, b[3] + x, b[4] + y, b[5] + z});
            return new Geometry(shifted);
        }
    }

    public static class_265 empty() { return EMPTY; }
    public static class_265 block() { return BLOCK; }

    // ---- 第 133 轮：BlockState support/collision shape 与 face-full 模型 ----------------
    // 运行时无逐方块 voxel 形状表；以 registry 实心标志（SOLID 且非 TRANSPARENT）产出
    // 满方块/空形状。边界：楼梯/台阶/栅栏/墙等非完整立方与玻璃等透明完整立方的逐面形状
    // 不精确；per-block getBlockSupportShape 覆写（灵魂沙/泥巴/树叶等）也未建模。
    private static volatile java.lang.reflect.Method RT_STATE_SUPPORT_FULL;

    private static boolean stateSupportFull(final Object state) {
        if (state == null) return false;
        try {
            java.lang.reflect.Method m = RT_STATE_SUPPORT_FULL;
            if (m == null) {
                Class<?> rt;
                try {
                    rt = Class.forName("com.mcchajian.rt.mixin.RealShadowRuntime", true,
                            Thread.currentThread().getContextClassLoader());
                } catch (final Throwable t) {
                    rt = Class.forName("com.mcchajian.rt.mixin.RealShadowRuntime");
                }
                m = rt.getMethod("shadowStateSupportFull", Object.class);
                RT_STATE_SUPPORT_FULL = m;
            }
            return Boolean.TRUE.equals(m.invoke(null, state));
        } catch (final Throwable t) {
            return false;
        }
    }

    /** BlockStateBase.getBlockSupportShape(BlockGetter,BlockPos)。 */
    public static class_265 blockSupportShape(final Object state, final class_1922 level,
                                              final class_2338 pos) {
        return stateSupportFull(state) ? block() : empty();
    }

    /** BlockStateBase.getCollisionShape(BlockGetter,BlockPos)。 */
    public static class_265 collisionShape(final Object state, final class_1922 level,
                                           final class_2338 pos) {
        return stateSupportFull(state) ? block() : empty();
    }

    /** Block.isFaceFull(VoxelShape,Direction)：当前只产生满方块/空形状。 */
    public static boolean isFaceFull(final class_265 shape, final class_2350 direction) {
        return shape != null && !shape.method_1110();
    }

    public static class_265 blockBox(double x, double y, double z, double X, double Y, double Z) {
        return box(x / 16, y / 16, z / 16, X / 16, Y / 16, Z / 16);
    }

    public static class_265 box(double x, double y, double z, double X, double Y, double Z) {
        if (x > X || y > Y || z > Z) throw new IllegalArgumentException("Inverted voxel box");
        return create(x, y, z, X, Y, Z);
    }

    public static class_265 create(double x, double y, double z, double X, double Y, double Z) {
        if (X - x < EPS || Y - y < EPS || Z - z < EPS) return EMPTY;
        if (x == 0 && y == 0 && z == 0 && X == 1 && Y == 1 && Z == 1) return BLOCK;
        return new Geometry(List.of(new double[] {x, y, z, X, Y, Z}));
    }

    public static class_265 or(class_265 first, class_265... others) {
        for (class_265 other : others) first = join(first, other, class_247.field_1366);
        return first;
    }

    public static class_265 join(class_265 left, class_265 right, class_247 operation) {
        if (operation.apply(false, false)) throw new IllegalArgumentException("Unbounded shape operation");
        if (left == right) return operation.apply(true, true) ? left : EMPTY;
        if (left.method_1110()) return operation.apply(false, true) ? right : EMPTY;
        if (right.method_1110()) return operation.apply(true, false) ? left : EMPTY;
        List<double[]> a = boxes(left), b = boxes(right);
        // Partition at actual coordinates (including negative and out-of-block bounds), not a
        // rounded 16^3 raster. The volumes of overlapping inputs must not be counted twice.
        double[] x = cuts(a, b, 0), y = cuts(a, b, 1), z = cuts(a, b, 2);
        BitSet bits = raster(a, x, y, z), rhs = raster(b, x, y, z);
        BitSet both = (BitSet) bits.clone();
        both.and(rhs);
        if (!operation.apply(true, false)) bits.clear();
        if (operation.apply(false, true)) bits.or(rhs);
        if (operation.apply(true, true)) bits.or(both); else bits.andNot(both);
        return merge(bits, x, y, z);
    }

    private static List<double[]> boxes(class_265 shape) {
        if (shape instanceof Geometry g) return g.boxes;
        List<double[]> result = new ArrayList<>();
        shape.method_1089(new class_259.class_260() {
            @Override public void consume(double x, double y, double z, double X, double Y, double Z) {
                result.add(new double[] {x, y, z, X, Y, Z});
            }
        });
        return result;
    }

    private static double[] cuts(List<double[]> a, List<double[]> b, int axis) {
        double[] cuts = new double[(a.size() + b.size()) * 2];
        int n = 0;
        for (List<double[]> group : List.of(a, b)) {
            for (double[] box : group) {
                cuts[n++] = box[axis];
                cuts[n++] = box[axis + 3];
            }
        }
        Arrays.sort(cuts);
        n = 0;
        for (double value : cuts) if (n == 0 || value > cuts[n - 1] + EPS) cuts[n++] = value;
        return Arrays.copyOf(cuts, n);
    }

    private static int index(double[] cuts, double value) {
        int i = Arrays.binarySearch(cuts, value);
        return i >= 0 ? i : -i - 2; // folded into the previous cut within EPS
    }

    private static BitSet raster(List<double[]> boxes, double[] x, double[] y, double[] z) {
        int nx = x.length - 1, ny = y.length - 1, nz = z.length - 1;
        BitSet bits = new BitSet(Math.multiplyExact(Math.multiplyExact(nx, ny), nz));
        for (double[] b : boxes) {
            int x0 = index(x, b[0]), y0 = index(y, b[1]), z0 = index(z, b[2]);
            int x1 = index(x, b[3]), y1 = index(y, b[4]), z1 = index(z, b[5]);
            for (int j = y0; j < y1; j++) for (int i = x0; i < x1; i++) {
                int base = (j * nx + i) * nz;
                bits.set(base + z0, base + z1);
            }
        }
        return bits;
    }

    // BitSetDiscreteVoxelShape.forAllBoxes: scan Y/X/Z, grow a full Z run across X, then Y.
    private static class_265 merge(BitSet bits, double[] x, double[] y, double[] z) {
        if (bits.isEmpty()) return EMPTY;
        int nx = x.length - 1, ny = y.length - 1, nz = z.length - 1;
        List<double[]> boxes = new ArrayList<>();
        for (int start = bits.nextSetBit(0); start >= 0; start = bits.nextSetBit(start)) {
            int j = start / nz / nx, i = start / nz % nx, k = start % nz;
            int dz = Math.min(nz - k, bits.nextClearBit(start) - start);
            int i1 = i + 1, j1 = j + 1;
            while (i1 < nx) {
                int p = (j * nx + i1) * nz + k;
                if (bits.nextClearBit(p) < p + dz) break;
                i1++;
            }
            expand: while (j1 < ny) {
                for (int t = i; t < i1; t++) {
                    int p = (j1 * nx + t) * nz + k;
                    if (bits.nextClearBit(p) < p + dz) break expand;
                }
                j1++;
            }
            for (int s = j; s < j1; s++) for (int t = i; t < i1; t++) {
                int p = (s * nx + t) * nz + k;
                bits.clear(p, p + dz);
            }
            boxes.add(new double[] {x[i], y[j], z[k], x[i1], y[j1], z[k + dz]});
        }
        return new Geometry(boxes);
    }
}
