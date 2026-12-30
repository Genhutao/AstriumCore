// ============================================================================
//  org.bukkit.block.BlockFace —— 手写真实实现（skip-runtime 白名单：生成器不再产出）
//  公开签名 / 枚举常量顺序与 paper-api 一致；纯固定数据/纯数学，无新子系统。
// ============================================================================
package org.bukkit.block;

/**
 * 方块六/八/次方位——<b>真实实现</b>（生成壳 6 个方法全部 UOE）。
 *
 * <p>偏移 (modX,modY,modZ) 是 Bukkit 冻结的常量表（对角/次方位 = 两基向量相加），
 * 由 paper-api {@code BlockFace} 反汇编逐项核对；{@link #getDirection()} 返回单位方向，SELF 为零向量。
 */
public enum BlockFace {

    NORTH(0, 0, -1),
    EAST(1, 0, 0),
    SOUTH(0, 0, 1),
    WEST(-1, 0, 0),
    UP(0, 1, 0),
    DOWN(0, -1, 0),
    NORTH_EAST(1, 0, -1),
    NORTH_WEST(-1, 0, -1),
    SOUTH_EAST(1, 0, 1),
    SOUTH_WEST(-1, 0, 1),
    WEST_NORTH_WEST(-2, 0, -1),
    NORTH_NORTH_WEST(-1, 0, -2),
    NORTH_NORTH_EAST(1, 0, -2),
    EAST_NORTH_EAST(2, 0, -1),
    EAST_SOUTH_EAST(2, 0, 1),
    SOUTH_SOUTH_EAST(1, 0, 2),
    SOUTH_SOUTH_WEST(-1, 0, 2),
    WEST_SOUTH_WEST(-2, 0, 1),
    SELF(0, 0, 0);

    private final int modX;
    private final int modY;
    private final int modZ;

    BlockFace(final int modX, final int modY, final int modZ) {
        this.modX = modX;
        this.modY = modY;
        this.modZ = modZ;
    }

    public int getModX() {
        return modX;
    }

    public int getModY() {
        return modY;
    }

    public int getModZ() {
        return modZ;
    }

    public org.bukkit.util.Vector getDirection() {
        org.bukkit.util.Vector direction = new org.bukkit.util.Vector(modX, modY, modZ);
        return this == SELF ? direction : direction.normalize();
    }

    /** 是否为正交基方向（NORTH/EAST/SOUTH/WEST/UP/DOWN）。 */
    public boolean isCartesian() {
        return (modX == 0 ? 0 : 1) + (modY == 0 ? 0 : 1) + (modZ == 0 ? 0 : 1) == 1;
    }

    public org.bukkit.block.BlockFace getOppositeFace() {
        switch (this) {
            case NORTH: return SOUTH;
            case SOUTH: return NORTH;
            case EAST: return WEST;
            case WEST: return EAST;
            case UP: return DOWN;
            case DOWN: return UP;
            case NORTH_EAST: return SOUTH_WEST;
            case NORTH_WEST: return SOUTH_EAST;
            case SOUTH_EAST: return NORTH_WEST;
            case SOUTH_WEST: return NORTH_EAST;
            case WEST_NORTH_WEST: return EAST_SOUTH_EAST;
            case EAST_NORTH_EAST: return WEST_SOUTH_WEST;
            case NORTH_NORTH_WEST: return SOUTH_SOUTH_EAST;
            case SOUTH_SOUTH_EAST: return NORTH_NORTH_WEST;
            case NORTH_NORTH_EAST: return SOUTH_SOUTH_WEST;
            case SOUTH_SOUTH_WEST: return NORTH_NORTH_EAST;
            case EAST_SOUTH_EAST: return WEST_NORTH_WEST;
            case WEST_SOUTH_WEST: return EAST_NORTH_EAST;
            case SELF:
            default: return SELF;
        }
    }
}
