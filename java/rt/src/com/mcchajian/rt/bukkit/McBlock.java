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
        if (StoreView.isAttached()) {
            return StoreView.getState(x, y, z);
        }
        return WorldView.rawState(x, y, z);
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
        final int nx = x + dx;
        final int ny = y + dy;
        final int nz = z + dz;
        if (StoreView.isAttached()) {
            return StoreView.getState(nx, ny, nz);
        }
        return WorldView.rawState(nx, ny, nz);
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

    /**
     * P5：相邻方块（Bukkit {@code Block#getRelative(BlockFace)}）。
     *
     * <p>语义来源：Bukkit 用 {@code face.getModX()/getModY()/getModZ()} 作为偏移。本仓库的
     * {@code org.bukkit.block.BlockFace} 是<b>生成壳</b>（{@code getModX()} 等方法体为
     * {@code throw UnsupportedOperationException("stub")}），因此<b>不能</b>调用它；
     * 这里按枚举名映射到 Bukkit 冻结的偏移表（由 paper-api {@code BlockFace.<clinit>}
     * 反汇编逐项核对：对角/次方位 = 两个基向量相加，故次方位可出现 ±2）。
     *
     * @param face 方向（非 null）
     * @return 偏移后的新方块句柄（同一世界）
     * @throws IllegalArgumentException face 为 null
     */
    public Block getRelative(final BlockFace face) {
        // implemented: BlockFace 枚举名 → Bukkit 冻结 (modX,modY,modZ) 偏移表（生成壳不可调用 getModX）
        if (face == null) {
            throw new IllegalArgumentException("face == null");
        }
        return new McBlock(world, x + modX(face), y + modY(face), z + modZ(face));
    }

    /** Returns a read-only snapshot of the exact state read from the world. */
    public BlockData getBlockData() {
        final int state = StoreView.isAttached()
                ? StoreView.getState(x, y, z)
                : WorldView.rawState(x, y, z);
        return BukkitBridge.blockDataOf(state);
    }

    // ------------------------------------------------------------------
    // BlockFace → Bukkit 冻结偏移（对照 paper-api BlockFace.<clinit> 反汇编）
    // ------------------------------------------------------------------

    /** {@code face.getModX()} 的等价实现（BlockFace 生成壳的 getModX 是 stub，不可调用）。 */
    private static int modX(final BlockFace face) {
        return switch (face) {
            case EAST, NORTH_EAST, NORTH_NORTH_EAST, SOUTH_EAST, SOUTH_SOUTH_EAST -> 1;
            case WEST, NORTH_WEST, NORTH_NORTH_WEST, SOUTH_WEST, SOUTH_SOUTH_WEST -> -1;
            case EAST_NORTH_EAST, EAST_SOUTH_EAST -> 2;
            case WEST_NORTH_WEST, WEST_SOUTH_WEST -> -2;
            default -> 0;
        };
    }

    /** {@code face.getModY()} 的等价实现。 */
    private static int modY(final BlockFace face) {
        return switch (face) {
            case UP -> 1;
            case DOWN -> -1;
            default -> 0;
        };
    }

    /** {@code face.getModZ()} 的等价实现。 */
    private static int modZ(final BlockFace face) {
        return switch (face) {
            case SOUTH, SOUTH_EAST, SOUTH_WEST, EAST_SOUTH_EAST, WEST_SOUTH_WEST -> 1;
            case NORTH, NORTH_EAST, NORTH_WEST, EAST_NORTH_EAST, WEST_NORTH_WEST -> -1;
            case SOUTH_SOUTH_EAST, SOUTH_SOUTH_WEST -> 2;
            case NORTH_NORTH_EAST, NORTH_NORTH_WEST -> -2;
            default -> 0;
        };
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
    public  org.bukkit.block.Block getRelative(org.bukkit.block.BlockFace p0, int p1) {
        if (p0 == null) { throw new IllegalArgumentException("face == null"); }
        int dist = p1;
        int dx = 0, dy = 0, dz = 0;
        if (dist == 0) {
            dist = 1;
        }
        dx = modX(p0) * dist;
        dy = modY(p0) * dist;
        dz = modZ(p0) * dist;
        return new com.mcchajian.rt.bukkit.McBlock(world, x + dx, y + dy, z + dz);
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
        throw new UnsupportedOperationException(
                "not implemented: McBlock.getChunk（缺 Chunk 实现）");
    }
    public  void setBlockData(org.bukkit.block.data.BlockData p0) {
        setType(com.mcchajian.rt.bukkit.BukkitBridge.materialOfData(p0));
    }
    public  void setBlockData(org.bukkit.block.data.BlockData p0, boolean p1) {
        setType(com.mcchajian.rt.bukkit.BukkitBridge.materialOfData(p0), p1);
    }
    public  org.bukkit.block.BlockFace getFace(org.bukkit.block.Block p0) {
        if (p0 == null) {
            throw new IllegalArgumentException("block == null");
        }
        final int dx = p0.getX() - x;
        final int dy = p0.getY() - y;
        final int dz = p0.getZ() - z;
        if (dx == 0 && dy == 0 && dz == 0) {
            return null;
        }
        for (final org.bukkit.block.BlockFace face : org.bukkit.block.BlockFace.values()) {
            if (modX(face) == dx && modY(face) == dy && modZ(face) == dz) {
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
        final int state = StoreView.isAttached()
                ? StoreView.getState(x, y, z)
                : WorldView.rawState(x, y, z);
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
    public  void setBiome(org.bukkit.block.Biome p0) {
        throw new UnsupportedOperationException(
                "not implemented: McBlock.setBiome（缺 biome 写回通道：native 只有只读群系查询，"
                + "没有「改区块 biome 调色板 + 写回 region」的路径；静默成功会伪装「已改动」）");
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
        throw new UnsupportedOperationException(
                "not implemented: McBlock.getTemperature（缺生物群系数据）");
    }
    public  double getHumidity() {
        throw new UnsupportedOperationException(
                "not implemented: McBlock.getHumidity（缺生物群系数据）");
    }
    public  org.bukkit.block.PistonMoveReaction getPistonMoveReaction() {
        throw new UnsupportedOperationException(
                "not implemented: McBlock.getPistonMoveReaction（缺方块属性数据）");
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
    public  boolean isPreferredTool(org.bukkit.inventory.ItemStack p0) {
        throw new UnsupportedOperationException(
                "not implemented: McBlock.isPreferredTool（缺 ItemStack 实现）");
    }
    /**
     * A 类接线（task-120）：破坏速度（Paper {@code Block#getBreakSpeed(Player)}）。
     *
     * <p>数据源 = native 注册表 {@code hardness_bits}（IEEE-754 float32，0 JNI 直读，
     * 见 {@link com.mcchajian.rt.RegAttrs#hardness}）。当前返回方块的 <b>base</b>
     * destroy speed（=hardness：stone=1.5、air=0）；工具效率/附魔/急迫等修正属未实现的
     * 破坏速度计算（B 类），本方法<b>不编造</b>这些加成，{@code p0} 不参与计算。
     */
    public  float getBreakSpeed(org.bukkit.entity.Player p0) {
        // implemented: base destroy speed ← C++ kAttrs[].hardness_bits（工具修正未实现）
        return com.mcchajian.rt.RegAttrs.hardness(getType());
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
    /**
     * A 类接线（task-120）：{@code Block#getDestroySpeed(ItemStack)} —— 破坏速度。
     *
     * <p>Paper 语义 = 该方块在给定工具下的 destroy speed；本运行时的 native 注册表只有
     * hardness 数据，故返回 <b>base</b> destroy speed（=hardness，air=0、stone=1.5）。
     * 工具参数 {@code tool} 暂不参与（工具效率/附魔加成属 B 类未实现），此处不编造加成。
     *
     * @param tool 工具（可为 {@code null}；当前不参与计算）
     * @return 方块 hardness（IEEE-754 float32 还原值）
     */
    @Override
    public float getDestroySpeed(final org.bukkit.inventory.ItemStack tool) {
        // implemented: base destroy speed ← C++ kAttrs[].hardness_bits（工具修正未实现）
        return com.mcchajian.rt.RegAttrs.hardness(getType());
    }
    public  org.bukkit.util.RayTraceResult rayTrace(org.bukkit.Location p0, org.bukkit.util.Vector p1, double p2, org.bukkit.FluidCollisionMode p3) {
        throw new UnsupportedOperationException(
                "not implemented: McBlock.rayTrace（缺射线追踪实现）");
    }
    /**
     * {@code Block#getBoundingBox()} —— 方块描边形状的世界坐标包围盒（逐 state）。
     *
     * <p>Paper 语义：形状为空 → 全零 {@code BoundingBox}；否则形状 AABB 平移方块坐标。
     * 只精确支持整格/空（NMS 逐 state 分类），非整格形状明确否决并抛 UOE。
     */
    public  org.bukkit.util.BoundingBox getBoundingBox() {
        return BlockBehavior.boundingBox(x, y, z, stateId());
    }
    /**
     * {@code Block#getCollisionShape()} —— 碰撞形状（逐 state）。
     *
     * <p>精确支持 {@code FULL_BLOCK}/{@code EMPTY}（由 NMS 探针逐 state 分类）；
     * 部分/动态形状（楼梯/台阶/栅栏/告示牌等）<b>明确否决</b>并抛 UOE —— 需要完整
     * VoxelShape 系统，不在 P1-03 切片内。
     */
    public  org.bukkit.util.VoxelShape getCollisionShape() {
        return BlockBehavior.collisionShape(stateId());
    }
    public  boolean canPlace(org.bukkit.block.data.BlockData p0) {
        throw new UnsupportedOperationException(
                "not implemented: McBlock.canPlace（缺方块放置规则实现）");
    }
    public  com.destroystokyo.paper.block.BlockSoundGroup getSoundGroup() {
        throw new UnsupportedOperationException(
                "not implemented: McBlock.getSoundGroup（缺声音系统实现）");
    }
    public  org.bukkit.SoundGroup getBlockSoundGroup() {
        throw new UnsupportedOperationException(
                "not implemented: McBlock.getBlockSoundGroup（缺声音系统实现）");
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
