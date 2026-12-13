// ============================================================================
//  org.bukkit.util.BlockVector —— 手写真实实现（skip-runtime 白名单）
//
//  公开签名与 paper-api 完全一致（5 个构造器 + equals/hashCode/clone/deserialize）；
//  实现逐方法对照 paper-api 字节码（整数格点向量：equals 按 (int) 截断比较）。
// ============================================================================
package org.bukkit.util;

import java.util.Map;

/**
 * 整数格点向量——<b>真实实现</b>（生成壳 6 个方法全部 UOE，且无可用构造器）。
 *
 * <p>{@link #equals} 按坐标 {@code (int)} 截断后比较（paper-api 原语义：
 * 1.9 与 1.2 在 BlockVector 语义下都是 x=1）。
 */
public class BlockVector extends Vector {

    public BlockVector() {
        this(0, 0, 0);
    }

    public BlockVector(final Vector vec) {
        this(vec.getX(), vec.getY(), vec.getZ());
    }

    public BlockVector(final int x, final int y, final int z) {
        this.x = x;
        this.y = y;
        this.z = z;
    }

    public BlockVector(final double x, final double y, final double z) {
        this.x = x;
        this.y = y;
        this.z = z;
    }

    public BlockVector(final float x, final float y, final float z) {
        this.x = x;
        this.y = y;
        this.z = z;
    }

    @Override
    public boolean equals(final Object obj) {
        if (!(obj instanceof BlockVector)) {
            return false;
        }
        final BlockVector other = (BlockVector) obj;
        return (int) other.getX() == (int) x
                && (int) other.getY() == (int) y
                && (int) other.getZ() == (int) z;
    }

    @Override
    public int hashCode() {
        return (Integer.hashCode((int) x) >> 13)
                ^ (Integer.hashCode((int) y) >> 7)
                ^ Integer.hashCode((int) z);
    }

    @Override
    public BlockVector clone() {
        return (BlockVector) super.clone();
    }

    public static BlockVector deserialize(final Map<String, Object> args) {
        double x = 0;
        double y = 0;
        double z = 0;
        if (args.containsKey("x")) {
            x = (Double) args.get("x");
        }
        if (args.containsKey("y")) {
            y = (Double) args.get("y");
        }
        if (args.containsKey("z")) {
            z = (Double) args.get("z");
        }
        return new BlockVector(x, y, z);
    }
}
