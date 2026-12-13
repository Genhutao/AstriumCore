package org.bukkit.block;

import org.bukkit.Material;
import org.bukkit.World;

/**
 * 方块视图接口（v1 最小子集）。实现由运行时用动态代理提供。
 */
public interface Block {

    int getX();

    int getY();

    int getZ();

    /** 方块材料类型（生成枚举 {@code org.bukkit.Material}）。 */
    Material getType();

    /** 设置方块类型。 */
    void setType(Material type);

    /**
     * 设置方块类型并指定是否触发物理更新。
     *
     * <p>默认委托给 {@link #setType(Material)}；v1 的代理可覆盖以接 WorldView。
     */
    default void setType(Material type, boolean applyPhysics) {
        setType(type);
    }

    /** 方块所在世界。 */
    World getWorld();







    // ==== 以下为 B1（task-114）补齐的 API 面：由 paper-api javap 对比生成，只增不改 ====
    byte getData();
    org.bukkit.block.data.BlockData getBlockData();
    org.bukkit.block.Block getRelative(int p0, int p1, int p2);
    org.bukkit.block.Block getRelative(org.bukkit.block.BlockFace p0);
    org.bukkit.block.Block getRelative(org.bukkit.block.BlockFace p0, int p1);
    byte getLightLevel();
    byte getLightFromSky();
    byte getLightFromBlocks();
    default long getBlockKey() {
        return getBlockKey(getX(), getY(), getZ());
    }
    static long getBlockKey(int p0, int p1, int p2) {
        return ((long) p0 & 0x7FFFFFFL) | (((long) p2 & 0x7FFFFFFL) << 27) | (((long) p1) << 54);
    }
    static int getBlockKeyX(long p0) {
        return (int) ((p0 << 37) >> 37);
    }
    static int getBlockKeyY(long p0) {
        return (int) (p0 >> 54);
    }
    static int getBlockKeyZ(long p0) {
        return (int) ((p0 << 10) >> 37);
    }
    boolean isValidTool(org.bukkit.inventory.ItemStack p0);
    org.bukkit.Location getLocation();
    org.bukkit.Location getLocation(org.bukkit.Location p0);
    org.bukkit.Chunk getChunk();
    void setBlockData(org.bukkit.block.data.BlockData p0);
    void setBlockData(org.bukkit.block.data.BlockData p0, boolean p1);
    org.bukkit.block.BlockFace getFace(org.bukkit.block.Block p0);
    org.bukkit.block.BlockState getState();
    org.bukkit.block.BlockState getState(boolean p0);
    org.bukkit.block.Biome getBiome();
    org.bukkit.block.Biome getComputedBiome();
    void setBiome(org.bukkit.block.Biome p0);
    boolean isBlockPowered();
    boolean isBlockIndirectlyPowered();
    boolean isBlockFacePowered(org.bukkit.block.BlockFace p0);
    boolean isBlockFaceIndirectlyPowered(org.bukkit.block.BlockFace p0);
    int getBlockPower(org.bukkit.block.BlockFace p0);
    int getBlockPower();
    boolean isEmpty();
    boolean isLiquid();
    boolean isBuildable();
    boolean isBurnable();
    boolean isReplaceable();
    boolean isSolid();
    boolean isCollidable();
    double getTemperature();
    double getHumidity();
    org.bukkit.block.PistonMoveReaction getPistonMoveReaction();
    boolean breakNaturally();
    boolean breakNaturally(org.bukkit.inventory.ItemStack p0);
    default boolean breakNaturally(boolean p0) {
        throw new UnsupportedOperationException(
                "not implemented: Block.breakNaturally（缺方块掉落/破坏系统实现）");
    }
    boolean breakNaturally(boolean p0, boolean p1);
    default boolean breakNaturally(org.bukkit.inventory.ItemStack p0, boolean p1) {
        throw new UnsupportedOperationException(
                "not implemented: Block.breakNaturally（缺 ItemStack 实现）");
    }
    boolean breakNaturally(org.bukkit.inventory.ItemStack p0, boolean p1, boolean p2);
    boolean breakNaturally(org.bukkit.inventory.ItemStack p0, boolean p1, boolean p2, boolean p3);
    void tick();
    void fluidTick();
    void randomTick();
    boolean applyBoneMeal(org.bukkit.block.BlockFace p0);
    java.util.Collection<org.bukkit.inventory.ItemStack> getDrops();
    java.util.Collection<org.bukkit.inventory.ItemStack> getDrops(org.bukkit.inventory.ItemStack p0);
    java.util.Collection<org.bukkit.inventory.ItemStack> getDrops(org.bukkit.inventory.ItemStack p0, org.bukkit.entity.Entity p1);
    boolean isPreferredTool(org.bukkit.inventory.ItemStack p0);
    float getBreakSpeed(org.bukkit.entity.Player p0);
    boolean isPassable();
    org.bukkit.util.RayTraceResult rayTrace(org.bukkit.Location p0, org.bukkit.util.Vector p1, double p2, org.bukkit.FluidCollisionMode p3);
    org.bukkit.util.BoundingBox getBoundingBox();
    org.bukkit.util.VoxelShape getCollisionShape();
    boolean canPlace(org.bukkit.block.data.BlockData p0);
    com.destroystokyo.paper.block.BlockSoundGroup getSoundGroup();
    org.bukkit.SoundGroup getBlockSoundGroup();
    java.lang.String getTranslationKey();
    default float getDestroySpeed(org.bukkit.inventory.ItemStack p0) {
        throw new UnsupportedOperationException(
                "not implemented: Block.getDestroySpeed（缺 ItemStack 实现）");
    }
    default float getDestroySpeed(org.bukkit.inventory.ItemStack p0, boolean p1) {
        throw new UnsupportedOperationException(
                "not implemented: Block.getDestroySpeed（缺 ItemStack 实现）");
    }
    boolean isSuffocating();

}
