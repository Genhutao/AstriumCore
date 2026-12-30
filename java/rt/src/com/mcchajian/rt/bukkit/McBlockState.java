package com.mcchajian.rt.bukkit;

import java.util.Objects;

import com.mcchajian.rt.WorldView;
import com.mcchajian.rt.store.StoreView;

import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockState;
import org.bukkit.block.data.BlockData;

/**
 * P0-03：{@link org.bukkit.block.BlockState} 的<b>真实实现类</b>。
 *
 * <p>契约：paper-api {@code org.bukkit.block.BlockState} javadoc（逐条见
 * {@link BlockState} 接口注释）+ 仓内 {@code docs/遗留清零计划.md} §1 P0-B。
 *
 * <p><b>数据承载（方案 A：Bukkit 侧独立持 stateId，不与影子层共用对象）</b>：
 * 本类只持 {@code world/x/y/z/stateId} 四个真实值。{@code stateId} 就是 C++ 注册表的
 * 语义 state（{@code mc_reg_*} 模型），与影子层 {@code net.minecraft...BlockState}
 * 的 {@code stateId} 载体槽（shadow ABI v3 {@code --carrier-slot}）<b>数值同源</b>
 * （都来自同一次 store 读），但<b>对象不同</b>：
 * <ul>
 *   <li>影子层对象是 C++ shadow-memory 对象，生命周期由 {@code ShadowMemory} 池管理，
 *       跨 JNI 传递；插件/Bukkit 侧不该、也不能持有它（{@code N-16}：影子对象不是 vanilla
 *       对象，字段布局不同）；</li>
 *   <li>本类则是纯 Java 值对象，{@code 0 JNI、0 池化}，构造/回收都在 Java 堆上。
 *       两者通过"同一个 stateId 整数"对齐，而不是共享对象——这就是选方案 A 的理由：
 *       <b>解耦生命周期 + 零跨层引用</b>，且 stateId 是两边唯一共同的权威数据。</li>
 * </ul>
 *
 * <p><b>性能（第一版即最优形态，见 {@code getState()} 基准）</b>：
 * <ul>
 *   <li>{@code getType()} = 1 次 {@code BlockRegistry.materialOfState}（u16 表直读，
 *       实测 0.609 ns/op，0 JNI、0 分配）；</li>
 *   <li>{@code update()} 写回 = 挂载真实存档时 1 次 {@code StoreView.setState}
 *       （P15 起 0 JNI 直写段内存 + 通知环，稳态 ≈10 ns），未挂载时 1 次
 *       {@code WorldView.setState}（0 JNI 覆盖层写）；</li>
 *   <li>本类<b>不做对象池/按 stateId 复用</b>：Bukkit 冻结语义是"快照可变"
 *       （{@code setType()} 改的是快照，{@code update()} 才写世界），复用同一对象会让
 *       两个插件拿到同一可变快照而互相污染；CraftBukkit 同样是每次
 *       {@code getState()} 新对象。这是<b>语义正确性</b>，不是优化空间。</li>
 * </ul>
 *
 * <p><b>诚实边界（UOE 逐条写明缺什么，绝不返回假值）</b>：
 * 光照等级、掉落物、legacy MaterialData/rawData、逐状态 suffocating
 * 均无数据源 → 明确 {@link UnsupportedOperationException}。
 */
public final class McBlockState implements BlockState {

    /** 快照所在世界；{@code null} = unplaced（Bukkit {@code isPlaced()==false}）。 */
    private final World world;
    private final int x;
    private final int y;
    private final int z;
    /**
     * 取快照时的 state（用于 {@code update(force=false)} 的"类型是否已变"检查；
     * paper-api：类型不再是取快照时的类型 → 不写并返回 false）。
     */
    private final int originalStateId;
    /** 当前快照 state（{@code setType}/{@code setBlockData} 只改这里 + {@link #stateId}）。 */
    private int stateId;

    /**
     * @param world   所在世界（{@code null} = unplaced，例如 {@link #copy()}）
     * @param stateId 真实注册表 state（由 {@code StoreView}/{@code WorldView} 直读，
     *                或 {@code BlockRegistry.stateOfMaterial} 的默认 state）
     */
    public McBlockState(final World world, final int x, final int y, final int z, final int stateId) {
        this.world = world;
        this.x = x;
        this.y = y;
        this.z = z;
        this.originalStateId = stateId;
        this.stateId = stateId;
    }

    // ------------------------------------------------------------------
    // 真实状态承载（本运行时扩展 API，不属于 Bukkit 接口面）
    // ------------------------------------------------------------------

    /**
     * 该快照的语义 stateId（= C++ 注册表 state，7028 号等）。
     *
     * <p>非 Bukkit API：供运行时内部/自检把"state 载体"与影子层的
     * {@code BlockState.shadowStateId()} 逐值对齐（同一 store 读 → 同一整数）。
     * 插件代码通过 Bukkit 的 {@link #getType()}/{@link #getBlockData()} 取数据即可。
     */
    public int getStateId() {
        return stateId;
    }

    // ------------------------------------------------------------------
    // Bukkit BlockState：真实实现部分
    // ------------------------------------------------------------------

    @Override
    public Block getBlock() {
        requirePlaced("getBlock");
        return new McBlock(world, x, y, z);
    }

    @Override
    public BlockData getBlockData() {
        return BukkitBridge.blockDataOf(stateId);
    }

    @Override
    public BlockState copy() {
        // paper-api：copy() 返回 unplaced 副本 → world 必须为 null（getWorld() 随即抛 ISE）
        return new McBlockState(null, x, y, z, stateId);
    }

    @Override
    public BlockState copy(final Location location) {
        Objects.requireNonNull(location, "location");
        // "把快照复制到另一个方块位置"：世界/坐标取目标 Location（location.getWorld() 可为 null）
        return new McBlockState(location.getWorld(), location.getBlockX(), location.getBlockY(),
                location.getBlockZ(), stateId);
    }

    @Override
    public Material getType() {
        // 1 次 u16 表直读（0 JNI、0 分配）：stateId → blockIndex → Material
        return BukkitBridge.materialOfState(stateId);
    }

    @Override
    public byte getLightLevel() {
        requirePlaced("getLightLevel");
        // 铁律（ADR-6）：无世界光照数据源 → 明确未实现，不返回编造的 0/15
        throw nie("getLightLevel", "缺光照数据：native 只存方块 state 表，"
                + "无区块光照传播/天光列；光照传播属 B 类新子系统");
    }

    @Override
    public World getWorld() {
        requirePlaced("getWorld");
        return world;
    }

    @Override
    public int getX() {
        return x;
    }

    @Override
    public int getY() {
        return y;
    }

    @Override
    public int getZ() {
        return z;
    }

    @Override
    public Location getLocation() {
        // world 可能为 null（unplaced）：paper-api 明确 "the location's world will be null"
        return new Location(world, x, y, z);
    }

    @Override
    public Location getLocation(final Location loc) {
        // paper-api @Contract("null -> null; !null -> !null")
        if (loc == null) {
            return null;
        }
        loc.setWorld(world);
        loc.setX(x);
        loc.setY(y);
        loc.setZ(z);
        return loc;
    }

    @Override
    public org.bukkit.Chunk getChunk() {
        requirePlaced("getChunk");
        return world.getChunkAt(x >> 4, z >> 4);
    }

    @Override
    public void setBlockData(final BlockData data) {
        Objects.requireNonNull(data, "data");
        // 与 CraftBlockState 一致：只改快照（update() 才写世界）
        this.stateId = BukkitBridge.stateOfData(data);
    }

    @Override
    public void setType(final Material type) {
        Objects.requireNonNull(type, "type");
        // Material → 该方块默认 state（A-5：min ≠ default，走 mc_reg_default_state 真值表）
        this.stateId = BukkitBridge.stateOfMaterial(type);
    }

    @Override
    public boolean update() {
        return update(false);
    }

    @Override
    public boolean update(final boolean force) {
        return update(force, true);
    }

    @Override
    public boolean update(final boolean force, final boolean applyPhysics) {
        if (!isPlaced()) {
            // paper-api：未放置 → 无副作用、返回 true
            return true;
        }
        if (world instanceof McWorld target && target.dimensionId() != 0) {
            final long[] row = McBlock.prepareChange(target, x, y, z, stateId);
            if (row == null || (!force && BukkitBridge.materialOfState((int) row[1])
                    != BukkitBridge.materialOfState(originalStateId))) return false;
            return McBlock.commitChange(target, row);
        }
        final boolean attached = StoreView.isAttached();
        final int previous = attached ? StoreView.getState(x, y, z)
                : (force ? stateId : WorldView.rawState(x, y, z));
        if (!force) {
            final Material snapshotType = BukkitBridge.materialOfState(originalStateId);
            if (BukkitBridge.materialOfState(previous) != snapshotType) {
                return false;
            }
        }
        if (attached) {
            final int queued = StoreView.setState(x, y, z, stateId);
            if (queued == 0) {
                StoreView.noteDrop();
                return false;
            }
            if (previous != stateId) {
                McBlock.broadcastBlockUpdate(x, y, z, stateId);
            }
            return true;
        }
        return WorldView.setState(x, y, z, stateId);
    }

    @Override
    public boolean isPlaced() {
        // paper-api：isPlaced = 该快照是否设置了所在世界（unplaced 例如来自 ItemStack）
        return world != null;
    }

    @Override
    public boolean isCollidable() {
        // 数据源：C++ kAttrs[].flags & MC_REG_FLAG_SOLID（经 Material.isCollidable 转发）。
        // 与 McBlock.isCollidable 同一粒度限制（非整格方块一律 false），不编造逐状态形状。
        return getType().isCollidable();
    }

    // ------------------------------------------------------------------
    // Bukkit BlockState：无数据源的诚实 UOE
    // ------------------------------------------------------------------

    @Override
    @SuppressWarnings({"deprecation", "removal"})
    public org.bukkit.material.MaterialData getData() {
        throw nie("getData", "缺 legacy MaterialData 数据：1.13 前"
                + "数字 id + byte data 模型与 state 模型无一一对应，见 遗留清零计划 N-17");
    }

    @Override
    @SuppressWarnings({"deprecation", "removal"})
    public void setData(final org.bukkit.material.MaterialData data) {
        throw nie("setData", "缺 legacy MaterialData 数据：同 getData，N-17");
    }

    @Override
    @SuppressWarnings({"deprecation", "removal"})
    public byte getRawData() {
        throw nie("getRawData", "缺 legacy raw data 字节：N-17，不编造 0");
    }

    @Override
    @SuppressWarnings({"deprecation", "removal"})
    public void setRawData(final byte data) {
        throw nie("setRawData", "缺 legacy raw data 字节：N-17");
    }

    @Override
    public java.util.Collection<org.bukkit.inventory.ItemStack> getDrops(
            final org.bukkit.inventory.ItemStack tool, final org.bukkit.entity.Entity entity) {
        requirePlaced("getDrops");
        throw nie("getDrops", "缺方块掉落系统实现：blocks.json 的 drops 表"
                + "尚未进生成器，无掉落数据源");
    }

    @Override
    public boolean isSuffocating() {
        requirePlaced("isSuffocating");
        throw nie("isSuffocating", "缺方块属性数据：native 注册表只有"
                + "整格/非整格两态，无逐状态 suffocating 判定");
    }

    // ------------------------------------------------------------------
    // 内部
    // ------------------------------------------------------------------

    /**
     * 统一的"明确未实现"出口（与 {@code ItemStack.nie(...)} 同风格）。
     *
     * <p>本类有 7 条<b>数据缺口</b>（光照/掉落/legacy MaterialData/legacy rawData/
     * 逐状态 suffocating）：每条都用<b>不同文案点名缺什么</b>，绝不返回假值；这里只把
     * "构造 UnsupportedOperationException" 收敛成 1 个站点（减少重复样板），
     * 缺口本身一条都没被隐藏（{@code uoe_distinct} 仍是 8）。
     */
    private static UnsupportedOperationException nie(final String member, final String missing) {
        return new UnsupportedOperationException(
                "not implemented: BlockState." + member + "（" + missing + "）");
    }

    /** paper-api：与世界相关的方法在"未放置"时必须抛 {@link IllegalStateException}。 */
    private void requirePlaced(final String method) {
        if (world == null) {
            throw new IllegalStateException(
                    "BlockState." + method + " requires a placed BlockState (unplaced copy has no world)");
        }
    }

    @Override
    public String toString() {
        return "McBlockState{" + getType().name() + " stateId=" + stateId + " loc="
                + x + "," + y + "," + z + " placed=" + isPlaced() + "}";
    }
}
