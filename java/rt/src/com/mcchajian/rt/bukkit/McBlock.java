package com.mcchajian.rt.bukkit;

import com.mcchajian.rt.NativeBridge;
import com.mcchajian.rt.WorldView;
import com.mcchajian.rt.store.StoreView;

import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockBehavior;
import org.bukkit.block.BlockFace;
import org.bukkit.block.data.BlockData;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.plugin.SimplePluginManager;

/**
 * P6a：{@link Block} 的<b>真实类</b>实现（取代 P5b 的动态代理）。
 *
 * <p>契约：{@code docs/contracts/bukkit-event-subset-v3.md}。{@code getType()} 直接
 * 走 {@link WorldView#rawState} → {@link BukkitBridge#materialOfState}。
 *
 * <p>P6b：{@code setType} 写入前先合成 {@link BlockPlaceEvent}
 * {@code (this, this, player)} 并同步派发（{@link SimplePluginManager#call}）；
 * 若被取消则<b>不写入</b>覆盖层（返回，世界保持原值），否则再走
 * {@link BukkitBridge#stateOfMaterial}（findBlock → defaultState）→
 * {@link WorldView#setState} 写入覆盖层。
 *
 * <p>P8a（契约 {@code docs/contracts/store-write-v1.md}）：以上事件语义不变，但"未取消之后"
 * 的写入目标按是否挂载真实存档镜像分流——挂载时走 {@link StoreView#setState}
 * （P15 起为<b>直写段内存 + 通知环</b>：0 JNI，稳态写 ≈10ns；仅"段未分配 / 通知环未挂载 /
 * 环满"时才在 StoreView 内部回退 1 次 JNI {@code storeSet} 由 C++ 分配段/兜底）；
 * 未挂载时仍写 64³ 覆盖层（既有行为不变）。
 * opt-3：挂载分支不再额外直写 {@link StoreView#setState}（同步 commit 已保证读己之写，
 * 镜像直写是幂等冗余，已删）。
 *
 * <p><b>A-7 不得回退</b>：本类直写的是<b>用户写入</b>（正常路径）；事件取消后的回滚仍必须
 * 经 {@code NativeBridge.storeApplySilent}（C++ 计算/静默写路径，见 {@code Bootstrap}
 * {@code dispatchBukkit2}），本类不承担回滚职责。
 *
 * <p>真实类相对动态代理省掉了 {@code Proxy}/{@code Method.invoke} 反射开销，因此
 * 1,000,000 次 {@code getType()} 的 ns/op 显著更低（见 {@code [hold]} 基准）。
 *
 * <p>P5（本轮）：补齐高频方法体——{@link #getWorld()}（注入的 {@link McWorld}）、
 * {@link #getLocation()}（世界 + 方块角点坐标）、{@link #getRelative(BlockFace)}
 * （BlockFace 枚举名 → Bukkit 冻结的 (modX,modY,modZ) 语义）、{@link #getBlockData()}
 * （state→Material 直读 + 最小 {@link BlockData} 壳，只镜像 Material、不假造方块属性）。
 * 这些方法是 {@link Block} 运行期<b>最小子集</b>（{@code org/bukkit/block/Block.java} 仅
 * 声明了 7 个方法）之外的具体方法，能被 {@link McBlock} 句柄直接调用。
 */
public class McBlock implements Block, BlockBehavior.NeighborStates {

    private final int x;
    private final int y;
    private final int z;
    /** P5：所属世界（由 {@link McWorld#getBlockAt} 传入 {@code this}；未注入时为 {@code null}）。 */
    private final World world;

    // ==================================================================
    // 插件直写成功后，把变化登记到网络线程共用的方块更新队列。
    // 同值写不登记；刷新时按 section 合并，并读取当前的权威状态。
    // ==================================================================

    /**
     * 无世界上下文构造（仅用于既有调用点；{@link #getWorld()} 会返回 {@code null}，不假造世界）。
     */
    public McBlock(final int x, final int y, final int z) {
        this(null, x, y, z);
    }

    /**
     * P5：带世界上下文构造——{@link McWorld#getBlockAt(int, int, int)} 传入其自身。
     *
     * @param world 所属世界（可为 {@code null}，此时不假造）
     */
    public McBlock(final World world, final int x, final int y, final int z) {
        this.world = world;
        this.x = x;
        this.y = y;
        this.z = z;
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
    public Material getType() {
        // P7c：已挂载真实存档镜像则走 StoreView（世界坐标，0 JNI），否则回退旧 64³ 视图。
        return BukkitBridge.materialOfState(stateId());
    }

    /**
     * 当前方块 state（P1-03 方块行为引擎的唯一数据入口）。
     *
     * <p>与 {@link #getType()} 同一读源（{@code StoreView} 挂载时 0 JNI 直读段内存，
     * 否则 64³ 覆盖层视图），一次 u16 读；方块行为引擎的**逐 state** 判定
     * （碰撞形状/描边形状/isSolid/isPassable）都基于它，因此不会退化成按 Material
     * 猜值。
     */
    protected int stateId() {
        return readState(x, y, z);
    }

    private int readState(int x, int y, int z) {
        if (world instanceof McWorld handle) return handle.stateAt(x, y, z);
        return StoreView.isAttached() ? StoreView.getState(x, y, z) : WorldView.rawState(x, y, z);
    }

    /**
     * P1-03：{@code location_check} 的邻居 state 读取（实现
     * {@link BlockBehavior.NeighborStates}，0 分配）。
     *
     * <p>只有需要邻居条件的方块才会真正调用（{@code BlockBehavior} 按
     * {@code BLOCK_FLAGS} bit2 预判）；越界坐标由读源按 air 处理
     * （{@link WorldView#rawState} 越界返回 0；StoreView 未加载区块同样返回 0）。
     */
    @Override
    public int stateAt(final int dx, final int dy, final int dz) {
        return readState(x + dx, y + dy, z + dz);
    }

    @Override
    public void setType(final Material type) {
        setType(type, true);
    }

    /** Register a committed Bukkit block change for the native packet flush. */
    static void broadcastBlockUpdate(final int x, final int y, final int z,
                                     final int state) {
        NativeBridge.queueBlockUpdate(x, y, z, state);
    }

    @Override
    public void setType(final Material type, final boolean applyPhysics) {
        setBlockState(BukkitBridge.stateOfMaterial(type), applyPhysics);
    }

    /**
     * 当前方块的真实注册表 state id（与 {@link #getType()} 同一读源：挂载 store 时读
     * {@link StoreView#getState}，否则读 64³ 覆盖层）。供命令层（{@code /setblock}、
     * {@code /fill}）在写前读取被替换/过滤的精确方块状态。
     *
     * @return 0..65535 的 state id
     */
    public int rawStateId() {
        return stateId();
    }

    /**
     * 以<b>精确 state id</b> 写方块（{@code /setblock}、{@code /fill} 的属性方块写入路径；
     * {@link #setType(Material, boolean)} 是它按默认 state 的特例）。
     *
     * <p>语义与 {@code setType} 完全一致：先派发 {@link BlockPlaceEvent}（被取消则不写），
     * 再走 {@link StoreView#setState}（挂载真实存档）或 {@link WorldView#setState}（64³
     * 覆盖层）；store 接受且状态确有变化时登记 Block Update(0x08) 广播。
     *
     * @param state 精确 state id（u16；非法值直接拒绝，不写）
     * @param applyPhysics 物理标志（本运行时当前无独立物理开关，保留参数语义）
     * @return true = 事件未取消且写入被接受；false = 事件取消/越界/未装载/被拒绝
     */
    public boolean setBlockState(final int state, final boolean applyPhysics) {
        if (state < 0 || (state & ~0xFFFF) != 0) {
            return false;
        }
        // StoreView is a zero-copy view of the primary only. Capture both
        // state and container revision before invoking any reentrant listener.
        final McWorld target = world instanceof McWorld w && w.dimensionId() != 0 ? w : null;
        final long[] change = target == null ? null : prepareChange(target, x, y, z, state);
        if (target != null && change == null) return false;
        // P6b：先触发 BlockPlaceEvent；被取消则不写（世界保持写前值）。
        // P8a：事件语义完全不变——只在"未取消"之后分流写入目标。
        final SimplePluginManager pm = BukkitBridge.pluginManager();
        if (pm != null) {
            final BlockPlaceEvent event = new BlockPlaceEvent(this, this, BukkitBridge.player());
            pm.call(event);
            if (event.isCancelled()) {
                return false;
            }
        }
        if (target != null) return commitChange(target, change);
        if (StoreView.isAttached()) {
            // P8a/P15：已挂载真实存档镜像。事件语义（上面的 BlockPlaceEvent）完全不变；
            // "未取消之后"走 StoreView.setState 直写快路径——命中已分配段时 0 JNI（直写同一块
            // 段内存 + 通知环追加，读己之写立即成立），段未分配/通知环未挂载/环满时由
            // StoreView 内部回退 NativeBridge.storeSet 一次（C++ 分配段 + 同步提交）。
            final int previous = stateId();
            final int queued = StoreView.setState(x, y, z, state);
            if (queued == 0) {
                // 未挂载 / 越界 / C++ 侧没接住：世界未变，记录一次丢弃（与旧 storeSet==0 同义）。
                StoreView.noteDrop();
                return false;
            }
            // A2：store 已接受的一次"插件直写" → 广播 Block Update(0x08)。
            // 同值写不广播（Paper setBlockState 只在真的变化时 sendBlockUpdated），
            // 因此这里不会产生"重复/空包"。
            if (previous != state) {
                NativeBridge.queueEngineChange(x, y, z, previous, state);
                broadcastBlockUpdate(x, y, z, state);
            }
            return true;
        }
        return WorldView.setState(x, y, z, state);
    }

    // A single edit uses the same state/revision validation, storage
    // transaction, dirty tracking and scoped packet flush as a command batch.
    static long[] prepareChange(McWorld target, int x, int y, int z, int state) {
        final long[] row = new long[6];
        if (NativeBridge.worldReadCommandBlocks(target.dimensionId(), x, y, z, 1, 1, 1, row) != 1) {
            return null;
        }
        row[2] = row[1]; // container revision
        row[1] = row[0]; // prior state
        row[0] = (long) x << 38 | (long) (z & 0x3ffffff) << 12 | (y & 0xfff);
        row[3] = state;
        row[4] = Long.MIN_VALUE; // no source copy
        return row;
    }

    static boolean commitChange(McWorld target, long[] change) {
        return change[1] == change[3] ||
                NativeBridge.worldApplyCommandBlocks(target.dimensionId(), change, 1, false) == 1;
    }

    @Override
    public World getWorld() {
        // implemented: 构造时注入的世界句柄（McWorld.getBlockAt 传 this）；未注入返回 null（不假造）
        return world;
    }

    /**
     * P5：方块位置 → {@link Location}（Bukkit 语义：方块<b>角点</b>坐标，非中心）。
     *
     * <p>语义来源：Bukkit {@code Block#getLocation()} = {@code new Location(world, getX(), getY(), getZ())}；
     * world 取 {@link #getWorld()}（即 {@link McWorld#getBlockAt} 注入的真实世界句柄）。
     *
     * @return 世界 + (x,y,z) 的新 {@link Location}（world 可能为 null，仅当本句柄无世界上下文）
     */
    public Location getLocation() {
        // implemented: world + (x,y,z) 角点坐标（真实数据，非编造）
        return new Location(world, x, y, z);
    }

    @Override public Block getRelative(BlockFace face) {
        return getRelative(face, 1);
    }

    /** Returns a read-only snapshot of the exact state read from the world. */
    public BlockData getBlockData() {
        final int state = stateId();
        return BukkitBridge.blockDataOf(state);
    }

    @Override public boolean equals(Object value) {
        return this == value || value instanceof McBlock other && x == other.x && y == other.y && z == other.z
                && java.util.Objects.equals(world, other.world);
    }

    @Override public int hashCode() {
        return ((y + z * 31) * 31 + x) ^ java.util.Objects.hashCode(world);
    }

    @Override
    public String toString() {
        return "Block{" + x + "," + y + "," + z + "}";
    }







    // ==== 以下为 B1（task-114）补齐的 API 面：由 paper-api javap 对比生成，只增不改 ====
    public  byte getData() {
        throw new UnsupportedOperationException(
                "not implemented: McBlock.getData（缺旧版 byte data 数据源）");
    }
    public  org.bukkit.block.Block getRelative(int p0, int p1, int p2) {
        return new com.mcchajian.rt.bukkit.McBlock(world, x + p0, y + p1, z + p2);
    }
    @Override public Block getRelative(BlockFace face, int distance) {
        if (face == null) throw new IllegalArgumentException("face == null");
        return getRelative(face.getModX() * distance, face.getModY() * distance, face.getModZ() * distance);
    }
    /**
     * P1-12：本地原始亮度（Bukkit {@code Block#getLightLevel} 语义 =
     * {@code max(sky - skyDarken, block)}）。
     *
     * <p>数据源：{@link McWorld#getLightLevelAt} → native {@code worldLightAt}（1 次 JNI）
     * → world/light.cpp 的 {@code mc_light_compute} BFS（与 chunk_packet 发给客户端的
     * 光照同一引擎；按区块懒计算 + 缓存）。无世界上下文 / 区块未装载 / y 越界 ->
     * 明确 UOE，绝不返回假 0/15。
     */
    @Override
    public byte getLightLevel() {
        return (byte) requireWorld("getLightLevel").getLightLevelAt(x, y, z);
    }

    /** P1-12：天空光原始值（Bukkit {@code Block#getLightFromSky} 语义，0..15）。 */
    @Override
    public byte getLightFromSky() {
        return (byte) requireWorld("getLightFromSky").getSkyLightAt(x, y, z);
    }

    /** P1-12：方块光原始值（Bukkit {@code Block#getLightFromBlocks} 语义，0..15）。 */
    @Override
    public byte getLightFromBlocks() {
        return (byte) requireWorld("getLightFromBlocks").getBlockLightAt(x, y, z);
    }

    /**
     * P1-12：取本方块所在位置的 {@link McWorld} 句柄（{@link McWorld#getBlockAt} 注入）。
     * 无世界上下文（例如旧调用点只给坐标构造）时明确 UOE —— 数据源需要世界对象，
     * 不返回假 0/15。
     */
    private McWorld requireWorld(final String what) {
        final World w = world;
        if (w instanceof McWorld) {
            return (McWorld) w;
        }
        throw new UnsupportedOperationException(
                "not implemented: McBlock." + what + "（本方块句柄没有世界上下文："
                + "由 McWorld.getBlockAt(...) 创建时才有数据源；绝不返回假 0/15）");
    }
    public  boolean isValidTool(org.bukkit.inventory.ItemStack p0) {
        throw new UnsupportedOperationException(
                "not implemented: McBlock.isValidTool（缺 ItemStack 实现）");
    }
    public  org.bukkit.Location getLocation(org.bukkit.Location p0) {
        return new org.bukkit.Location(world, x, y, z);
    }
    public  org.bukkit.Chunk getChunk() {
        return requireWorld("getChunk").getChunkAt(x >> 4, z >> 4);
    }
    public  void setBlockData(org.bukkit.block.data.BlockData p0) {
        setBlockData(p0, true);
    }
    public  void setBlockData(org.bukkit.block.data.BlockData p0, boolean p1) {
        setBlockState(BukkitBridge.stateOfData(p0), p1);
    }
    public  org.bukkit.block.BlockFace getFace(org.bukkit.block.Block p0) {
        if (p0 == null) {
            throw new IllegalArgumentException("block == null");
        }
        final int dx = p0.getX() - x;
        final int dy = p0.getY() - y;
        final int dz = p0.getZ() - z;
        for (final org.bukkit.block.BlockFace face : org.bukkit.block.BlockFace.values()) {
            if (face.getModX() == dx && face.getModY() == dy && face.getModZ() == dz) {
                return face;
            }
        }
        return null;
    }
    /**
     * P0-03：取该方块的<b>状态快照</b>（真实实现类 {@link McBlockState}）。
     *
     * <p>语义：一次 0-JNI state 直读（与 {@link #getType()} <b>完全同源</b>：挂载真实存档
     * 时走 {@link StoreView#getState}，否则走 {@link WorldView#rawState}）→ 快照对象持有
     * {@code world/x/y/z/stateId}。因为是快照，世界之后的变化不会回写进该对象
     * （paper-api：BlockState "will not change automatically"）。
     *
     * <p>性能：1 次 store 读（≈10 ns）+ 1 次对象分配；具体 ns/op 与理论下限见
     * P0-03 交付报告的 {@code [hold] getState} 实测。**不做对象池/复用**：Bukkit 快照
     * 是可变对象（{@code setType()} 改快照、{@code update()} 才写世界），复用会破坏并发
     * 插件之间的隔离；CraftBukkit 同样每次新对象。
     *
     * @return 真实状态快照（永不 null）
     */
    @Override
    public org.bukkit.block.BlockState getState() {
        return stateSnapshot();
    }

    /**
     * P0-03：取状态快照（{@code useSnapshot} 变体）。
     *
     * <p>paper-api：{@code getState(boolean useSnapshot)} —— {@code true} 取创建时刻的快照，
     * {@code false} 返回"随世界实时读取"的句柄。本运行时的 BlockState 实现在两种取值下
     * <b>都返回创建时刻的真实快照</b>：没有"live 视图"这一形态的真实数据通路
     * （{@link McBlockState} 持不可变坐标 + 可变 stateId，读方法都走快照字段）。
     * 这是<b>形态差异而非错误值</b>：两者的 {@code getType()} 在调用时刻相同；差异只会在
     * "取快照后世界被别的插件改了、随后读旧句柄"的场景出现，此时 {@code useSnapshot=false}
     * 在 CraftBukkit 会看到新值而本实现看到旧值。此差异已在 P0-03 报告中登记，
     * 消除它需要"live BlockState"第二形态（当前无调用方需求）。
     *
     * @param useSnapshot 是否取快照（本实现忽略，两种取值都返回真实快照）
     * @return 真实状态快照（永不 null）
     */
    @Override
    public org.bukkit.block.BlockState getState(final boolean useSnapshot) {
        return stateSnapshot();
    }

    /** 读当前 state → 构造真实状态快照（{@link #getType()} 同源读路径）。 */
    private org.bukkit.block.BlockState stateSnapshot() {
        final int state = stateId();
        return new McBlockState(world, x, y, z, state);
    }
    /** P1-12：真实群系（native 存档 sections[].biomes；与 {@link McWorld#getBiome} 同源）。 */
    public  org.bukkit.block.Biome getBiome() {
        return requireWorld("getBiome").getBiome(x, y, z);
    }
    /**
     * P1-12：生成器视角群系 —— 与本运行时唯一的真实群系来源同源（没有独立的
     * 生成器群系层，见 {@link McWorld#getComputedBiome(int,int,int)}）。
     */
    public  org.bukkit.block.Biome getComputedBiome() {
        return requireWorld("getComputedBiome").getComputedBiome(x, y, z);
    }
    public void setBiome(org.bukkit.block.Biome biome) {
        requireWorld("setBiome").setBiome(x, y, z, biome);
    }
    public  boolean isBlockPowered() {
        throw new UnsupportedOperationException(
                "not implemented: McBlock.isBlockPowered（缺红石供电数据）");
    }
    public  boolean isBlockIndirectlyPowered() {
        throw new UnsupportedOperationException(
                "not implemented: McBlock.isBlockIndirectlyPowered（缺红石供电数据）");
    }
    public  boolean isBlockFacePowered(org.bukkit.block.BlockFace p0) {
        throw new UnsupportedOperationException(
                "not implemented: McBlock.isBlockFacePowered（缺红石供电数据）");
    }
    public  boolean isBlockFaceIndirectlyPowered(org.bukkit.block.BlockFace p0) {
        throw new UnsupportedOperationException(
                "not implemented: McBlock.isBlockFaceIndirectlyPowered（缺红石供电数据）");
    }
    public  int getBlockPower(org.bukkit.block.BlockFace p0) {
        throw new UnsupportedOperationException(
                "not implemented: McBlock.getBlockPower（缺红石供电数据）");
    }
    public  int getBlockPower() {
        throw new UnsupportedOperationException(
                "not implemented: McBlock.getBlockPower（缺红石供电数据）");
    }
    public  boolean isEmpty() {
        // 与 Material.isEmpty() 同源（AIR/CAVE_AIR/VOID_AIR/LEGACY_AIR）；真实数据判定。
        return getType().isEmpty();
    }
    public  boolean isLiquid() {
        // 真实语义（CraftBlock.isLiquid = BlockState.liquid()）：只有水/岩浆两种流体方块。
        // Minecraft 的流体方块集合是固定常量（water/lava，含 legacy 静止水/岩浆）。
        final org.bukkit.Material t = getType();
        return t == org.bukkit.Material.WATER || t == org.bukkit.Material.LAVA
                || t == org.bukkit.Material.LEGACY_WATER || t == org.bukkit.Material.LEGACY_LAVA
                || t == org.bukkit.Material.LEGACY_STATIONARY_WATER
                || t == org.bukkit.Material.LEGACY_STATIONARY_LAVA;
    }
    /**
     * A 类接线（task-120）：本方块是否为整格实体方块。
     *
     * <p>数据源 = native 注册表 {@code flags & MC_REG_FLAG_SOLID}（由
     * {@code blocks.json} 的 {@code boundingBox != empty} 生成）；经
     * {@link org.bukkit.Material#isSolid()} 转发（Material 生成壳已真实化，
     * 其数据来自 C++ {@code kAttrs[]}，0 JNI 直读）。
     *
     * <p>{@code isBuildable()} 在 native 注册表里<b>没有独立语义位</b>（blocks.json
     * 无 buildable 字段），故与"整格实体"同源实现；这是<b>数据粒度限制</b>，不是编造
     * 一个假值（审计 §3 已把真正的 buildable 规则列为 B 类新子系统）。
     */
    public  boolean isBuildable() {
        // implemented: 复用 SOLID(整格) 位；无独立 buildable 数据（诚实标注）
        return getType().isSolid();
    }
    public  boolean isBurnable() {
        // implemented: BlockState.ignitedByLava()（Paper CraftBlock#isBurnable 的同一数据源；
        // 逐方块常量由 tools/codegen/lootgen 的 NMS 探针导出，经 BlockBehaviorData 位表直读）
        return BlockBehavior.isBurnable(stateId());
    }
    public  boolean isReplaceable() {
        // implemented: BlockState.canBeReplaced()（Paper CraftBlock#isReplaceable 的逐字节实现；
        // 逐 state 位平面由 tools/codegen/lootgen 的 NMS 探针导出 → BlockBehaviorData.STATE_REPLACEABLE）
        return BlockBehavior.isReplaceable(stateId());
    }
    /**
     * A 类接线（task-120）：是否为整格实体方块（{@code MC_REG_FLAG_SOLID}）。
     *
     * <p>语义来源 {@link org.bukkit.Material#isSolid()}（Bukkit：非方块恒 false）。
     */
    public  boolean isSolid() {
        // implemented: BlockState.blocksMotion()（Paper CraftBlock#isSolid 的同一数据源；
        // **逐 state** 位平面由 NMS 探针导出 → BlockBehaviorData.STATE_MOTION）
        return BlockBehavior.isSolid(stateId());
    }
    /**
     * A 类接线（task-120）：是否可与之碰撞。
     *
     * <p>数据源同一 {@code MC_REG_FLAG_SOLID}（native 注册表只有"整格 / 非整格"两态：
     * {@code blocks.json} 的 {@code boundingBox} 只有 {@code block}/{@code empty}）。
     * 因此本方法对"整格"方块返回 true、对"非整格"（含部分碰撞形状的按钮/栅栏等）
     * 返回 false；这是<b>数据粒度限制</b>，不是编造。
     */
    public  boolean isCollidable() {
        // implemented: BlockBehaviour.hasCollision（Paper CraftBlock#isCollidable 的同一数据源；
        // 逐方块常量由 NMS 探针导出 → BlockBehaviorData.BLOCK_FLAGS bit1）
        return BlockBehavior.isCollidable(stateId());
    }
    public  double getTemperature() {
        return requireWorld("getTemperature").getTemperature(x, y, z);
    }
    public  double getHumidity() {
        return requireWorld("getHumidity").getHumidity(x, y, z);
    }
    public org.bukkit.block.PistonMoveReaction getPistonMoveReaction() {
        return getBlockData().getPistonMoveReaction();
    }
    public  boolean breakNaturally() {
        throw new UnsupportedOperationException(
                "not implemented: McBlock.breakNaturally（缺方块掉落/破坏系统实现）");
    }
    public  boolean breakNaturally(org.bukkit.inventory.ItemStack p0) {
        throw new UnsupportedOperationException(
                "not implemented: McBlock.breakNaturally（缺 ItemStack 实现）");
    }
    public  boolean breakNaturally(boolean p0, boolean p1) {
        throw new UnsupportedOperationException(
                "not implemented: McBlock.breakNaturally（缺方块掉落/破坏系统实现）");
    }
    public  boolean breakNaturally(org.bukkit.inventory.ItemStack p0, boolean p1, boolean p2) {
        throw new UnsupportedOperationException(
                "not implemented: McBlock.breakNaturally（缺 ItemStack 实现）");
    }
    public  boolean breakNaturally(org.bukkit.inventory.ItemStack p0, boolean p1, boolean p2, boolean p3) {
        throw new UnsupportedOperationException(
                "not implemented: McBlock.breakNaturally（缺 ItemStack 实现）");
    }
    public  void tick() {
        throw new UnsupportedOperationException(
                "not implemented: McBlock.tick（缺方块 tick 系统实现）");
    }
    public  void fluidTick() {
        throw new UnsupportedOperationException(
                "not implemented: McBlock.fluidTick（缺流体 tick 系统实现）");
    }
    public  void randomTick() {
        throw new UnsupportedOperationException(
                "not implemented: McBlock.randomTick（缺随机 tick 系统实现）");
    }
    public  boolean applyBoneMeal(org.bukkit.block.BlockFace p0) {
        throw new UnsupportedOperationException(
                "not implemented: McBlock.applyBoneMeal（缺骨粉系统实现）");
    }
    /**
     * {@code Block#getDrops()} —— 真实掉落表求值（P1-03）。
     *
     * <p>数据源 = 客户端 jar 原版 loot table（构建期编译成 {@code BlockBehaviorData}
     * 常量表）；无工具上下文（等价 {@code getDrops(null)}）。
     */
    public  java.util.Collection<org.bukkit.inventory.ItemStack> getDrops() {
        return getDrops(null, null);
    }

    /**
     * {@code Block#getDrops(ItemStack tool)} —— 真实掉落表求值。
     *
     * <p><b>工具影响明确否决</b>：{@code tool} 不参与计算（附魔/精准采集/时运/
     * 剪刀/正确工具门槛全部按“无工具、无附魔”求值，见 {@code BlockBehavior} 文件头）。
     */
    public  java.util.Collection<org.bukkit.inventory.ItemStack> getDrops(org.bukkit.inventory.ItemStack p0) {
        return getDrops(p0, null);
    }

    /**
     * {@code Block#getDrops(ItemStack tool, Entity entity)} —— 真实掉落表求值。
     *
     * <p>{@code tool} 不参与计算（明确否决工具影响）；{@code entity} 只用于
     * {@code minecraft:entity_properties}（1.21.11 仅 snow/chorus_flower 使用，
     * 空 predicate = “实体在场”）。
     *
     * @throws UnsupportedOperationException 该方块掉落需要明确否决的语义
     *         （dynamic 掉落 / 方块实体内容 / location_check / copy_state）
     */
    public  java.util.Collection<org.bukkit.inventory.ItemStack> getDrops(org.bukkit.inventory.ItemStack p0, org.bukkit.entity.Entity p1) {
        final java.util.ArrayList<org.bukkit.inventory.ItemStack> out = new java.util.ArrayList<>(2);
        BlockBehavior.collectDrops(stateId(), p0, p1, out, this);
        return out;
    }
    @Override public boolean isPreferredTool(org.bukkit.inventory.ItemStack tool) {
        return BlockMining.preferred(getType(), tool);
    }
    @Override public float getBreakSpeed(org.bukkit.entity.Player player) {
        return BlockMining.progress(getType(), player);
    }
    /**
     * A 类接线（task-120）：{@code Block#isPassable()} —— 可穿过。
     *
     * <p>语义 = {@code !isCollidable()}（同一 {@code MC_REG_FLAG_SOLID} 数据源；
     * 粒度限制同 {@link #isCollidable()}）。
     */
    public  boolean isPassable() {
        // implemented: 该 state 的碰撞形状为空（Paper CraftBlock#isPassable 的同一语义；
        // **逐 state** 分类由 NMS 探针导出 → BlockBehavior.collisionClass）
        return BlockBehavior.isPassable(stateId());
    }
    @Override public float getDestroySpeed(org.bukkit.inventory.ItemStack tool) {
        return getDestroySpeed(tool, false);
    }
    @Override public float getDestroySpeed(org.bukkit.inventory.ItemStack tool, boolean enchantments) {
        return BlockMining.destroySpeed(getType(), tool, enchantments);
    }
    @Override public org.bukkit.util.RayTraceResult rayTrace(org.bukkit.Location start,
            org.bukkit.util.Vector direction, double distance, org.bukkit.FluidCollisionMode fluid) {
        if (!(world instanceof McWorld handle)) {
            throw new IllegalStateException("Block ray tracing requires a live world");
        }
        if (start != null) start.checkFinite();
        return WorldRays.blocks(handle, start, direction, distance, fluid,
                io.papermc.paper.raytracing.BlockCollisionMode.OUTLINE, null, this);
    }
    @Override public org.bukkit.util.BoundingBox getBoundingBox() {
        return BlockBehavior.boundingBox(x, y, z, stateId());
    }

    @Override public org.bukkit.util.VoxelShape getCollisionShape() {
        return BlockBehavior.collisionShape(stateId(), x, z);
    }

    public boolean canPlace(org.bukkit.block.data.BlockData candidate) {
        if (candidate == null) throw new IllegalArgumentException("Block data is required");
        return BlockPlacementSupport.supported(RegistryBlockData.stateOf(candidate), this);
    }
    public com.destroystokyo.paper.block.BlockSoundGroup getSoundGroup() {
        return soundProfile();
    }
    public org.bukkit.SoundGroup getBlockSoundGroup() {
        return soundProfile();
    }

    private BlockSoundProfile soundProfile() {
        int state = stateId();
        return BlockDataMetadata.sound(com.mcchajian.rt.BlockRegistry.materialOfState(state), state);
    }
    public  java.lang.String getTranslationKey() {
        // 真实数据：Material.getBlockTranslationKey()（block.minecraft.<name>）
        final String key = getType().getBlockTranslationKey();
        if (key == null) {
            throw new IllegalStateException(
                    "not implemented: McBlock.getTranslationKey（该 Material 不是方块："
                    + getType() + "，无 block 翻译键）");
        }
        return key;
    }
    public  boolean isSuffocating() {
        throw new UnsupportedOperationException(
                "not implemented: McBlock.isSuffocating（缺方块属性数据）");
    }

    static {
        // P1-03：方块行为引擎自检/性能基准（环境变量 MCCHAJIAN_BLOCKBEHAVIOR_SELFTEST=1
        // 才执行；默认零输出 → 宿主默认 43 行逐字不变）。放在 McBlock 类初始化是因为
        // 自检需要“真实 Block 句柄 + 64³ 算术世界”，而本类首个使用点是 getType 基准。
        BlockBehavior.selftestIfRequested();
    }

}
