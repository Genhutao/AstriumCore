package org.bukkit.block;

import java.util.Collection;

import org.bukkit.Chunk;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.data.BlockData;
import org.bukkit.entity.Entity;
import org.bukkit.inventory.ItemStack;
import org.bukkit.material.MaterialData;

/**
 * 方块状态快照接口（P0-03：由生成壳改为<b>手写真实接口</b>）。
 *
 * <p>契约对齐 paper-api {@code org.bukkit.block.BlockState}（{@code javap}
 * 逐方法核对，共 25 个成员）；真实实现类是
 * {@code com.mcchajian.rt.bukkit.McBlockState}。
 *
 * <p><b>语义来源（paper-api javadoc，逐条已核）</b>：
 * <ul>
 *   <li>BlockState 是<b>某一时刻状态的快照</b>，不会随世界变化自动更新；同一坐标可以存在
 *       多个 BlockState 实例（与 {@link Block} 不同）；</li>
 *   <li>{@link #isPlaced()} = 该快照是否"放置在世界里"（即是否持有世界句柄）。
 *       从世界取到的状态（{@code Block#getState()}）为 placed；{@link #copy()} 返回
 *       <b>unplaced</b> 副本；未放置时 {@link #getWorld()}/{@link #getBlock()}/
 *       {@link #getChunk()}/{@link #getLightLevel()}/{@link #getDrops} 等与世界相关的方法
 *       抛 {@link IllegalStateException}（这是 Bukkit 冻结语义，不是本仓库的降级）；</li>
 *   <li>{@link #update()} / {@link #update(boolean)} / {@link #update(boolean, boolean)}
 *       把快照写回世界；{@code force=false} 时"若方块类型已不是取快照时的类型"则不写并返回
 *       {@code false}；未放置时无副作用并返回 {@code true}。</li>
 * </ul>
 *
 * <p><b>与生成壳的差异（有意为之，均已文档化）</b>：
 * <ul>
 *   <li>不继承 {@code org.bukkit.metadata.Metadatable}：与本仓手写的
 *       {@link org.bukkit.block.Block} 一致（{@code Block} 在 paper-api 里也继承
 *       Metadatable，本仓手写版本同样省略；元数据子系统属独立 B 类子系统，
 *       省略而不是返回假值/假集合）。{@link #getData()}/{@link #setData}/
 *       {@link #getRawData()}/{@link #setRawData} 是 legacy id+data 语义，
 *       按 {@code 遗留清零计划} N-17 明确否决（1.13 前模型与 state 模型无一一对应），
 *       实现类保持明确 UOE；</li>
 *   <li>{@link #getDrops()} / {@link #getDrops(ItemStack)} 按 paper-api 保持
 *       {@code default} 方法并委托到 {@link #getDrops(ItemStack, Entity)}
 *       （paper-api 中二者 access=1，即 default），实现类只需实现最具体的那一个。</li>
 * </ul>
 */
public interface BlockState {

    /** 该快照对应的方块（未放置时抛 {@link IllegalStateException}）。 */
    Block getBlock();

    /**
     * legacy 方块 metadata（{@link MaterialData}）。
     *
     * @deprecated 已被 {@link #getBlockData()} 取代（paper-api forRemoval）；
     *             本运行时无 legacy id+data 数据源（N-17），实现类抛 UOE。
     */
    @Deprecated(forRemoval = true, since = "1.13")
    MaterialData getData();

    /** 该快照的方块数据（本运行时为"只镜像 Material"的最小只读壳）。 */
    BlockData getBlockData();

    /** 返回该快照的 <b>unplaced</b> 副本（paper-api：as an unplaced BlockState）。 */
    BlockState copy();

    /** 把该快照复制到另一个位置（世界取 {@code location.getWorld()}）。 */
    BlockState copy(Location location);

    /** 方块材料类型（由 stateId 反查真实注册表，0 JNI）。 */
    Material getType();

    /** 当前位置的当前光照等级（0-15）。未放置抛 ISE；无光照数据时实现类抛 UOE。 */
    byte getLightLevel();

    /** 快照所在世界（未放置抛 {@link IllegalStateException}）。 */
    World getWorld();

    int getX();

    int getY();

    int getZ();

    /** 快照位置（未放置时 {@code Location#getWorld()} 为 {@code null}）。 */
    Location getLocation();

    /** 把快照位置写入给定 {@link Location} 并返回它；{@code loc == null} 时返回 {@code null}。 */
    Location getLocation(Location loc);

    /** 快照所在区块（未放置抛 ISE；本运行时无 Chunk 子系统时实现类抛 UOE）。 */
    Chunk getChunk();

    /**
     * 设置 legacy 方块 metadata。
     *
     * @deprecated 同 {@link #getData()}（N-17）。
     */
    @Deprecated(forRemoval = true, since = "1.13")
    void setData(MaterialData data);

    /** 设置快照的方块数据（只改快照，{@link #update()} 才写世界）。 */
    void setBlockData(BlockData data);

    /** 设置快照的方块类型（只改快照，{@link #update()} 才写世界）。 */
    void setType(Material type);

    /** 尝试把快照写回世界；等价于 {@code update(false)}。 */
    boolean update();

    /** 尝试把快照写回世界；{@code force=true} 时忽略"类型已变"检查。 */
    boolean update(boolean force);

    /**
     * 尝试把快照写回世界。
     *
     * @param force        {@code true} = 强制写入（不检查取快照后类型是否被改）
     * @param applyPhysics {@code true} = 允许触发周围方块的物理更新
     */
    boolean update(boolean force, boolean applyPhysics);

    /**
     * legacy 原始 data 字节。
     *
     * @deprecated paper-api forRemoval；无 legacy 数据源（N-17）。
     */
    @Deprecated(forRemoval = true)
    byte getRawData();

    /**
     * 设置 legacy 原始 data 字节。
     *
     * @deprecated paper-api forRemoval；无 legacy 数据源（N-17）。
     */
    @Deprecated(forRemoval = true)
    void setRawData(byte data);

    /** 该快照是否放置在世界里（是否持有世界句柄）。 */
    boolean isPlaced();

    /** 该方块状态是否可碰撞（数据源 {@code MC_REG_FLAG_SOLID}，粒度见实现类）。 */
    boolean isCollidable();

    /** 该快照被破坏时的掉落物（immutable 集合）。 */
    default Collection<ItemStack> getDrops() {
        return getDrops((ItemStack) null);
    }

    /** 用指定工具破坏该快照时的掉落物（immutable 集合）。 */
    default Collection<ItemStack> getDrops(ItemStack tool) {
        return getDrops(tool, null);
    }

    /** 用指定工具、由指定实体破坏该快照时的掉落物（immutable 集合）。 */
    Collection<ItemStack> getDrops(ItemStack tool, Entity entity);

    /** 该方块状态是否会使人窒息。 */
    boolean isSuffocating();
}
