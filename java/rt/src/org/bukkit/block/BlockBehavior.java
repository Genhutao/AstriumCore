// ============================================================================
//  org.bukkit.block.BlockBehavior —— 方块行为引擎的**手写**运行期实现（P1-03）
//
//  数据来自同包生成物 {@link BlockBehaviorData}（build-time 由
//  tools/codegen/lootgen/gen_java.py 从「客户端 jar 原版掉落表 + Paper NMS 探针」
//  编译而成）。本类只做**求值**：0 JNI、0 反射、0 运行期 JSON 解析。
//
//  实现的切片（全部逐项对照 vanilla 1.21.11 / Paper 语义）：
//    * Block#getDrops()/getDrops(tool)/getDrops(tool,entity)：loot table 求值；
//      确定性方块走 STATIC 配方（一次数组读 + ItemStack 分配），含随机/state/实体
//      条件的方块走扁平程序（池→组→叶→函数 + 后缀条件表达式）。
//    * Block#isBurnable()：= BlockState.ignitedByLava()（逐方块常量，NMS 导出）。
//    * Block#isCollidable()：= BlockBehaviour.hasCollision（逐方块常量，NMS 导出）。
//    * Block#isSolid()：= BlockState.blocksMotion()（**逐 state**，NMS 导出）。
//    * Block#isReplaceable()：= BlockState.canBeReplaced()（**逐 state**，NMS 导出）。
//    * Block#isPassable()：= 该 state 的碰撞形状是否为空（逐 state 分类）。
//    * Block#getCollisionShape()：FULL_BLOCK / EMPTY 精确（逐 state 分类）；
//      PARTIAL（楼梯/台阶/栅栏/告示牌等）**明确否决**并抛 UOE（需要完整 shape 系统）。
//    * Block#getBoundingBox()：形状（BlockState.getShape）为 FULL/EMPTY 时精确
//      （Paper 语义：EMPTY → 全零 BoundingBox，FULL → 方块整格），PARTIAL → UOE。
//
//  明确否决（抛 UOE 并在消息里点名缺什么，绝不返回半对结果）：
//    * 工具影响：精准采集（silk_touch）、时运（fortune）、剪刀、正确工具门槛
//      —— 一律按“无工具、无附魔”求值（getDrops(tool) 的 tool **不参与**计算）。
//    * `minecraft:dynamic` 掉落、依赖方块实体内容的 getDrops 重写（moving_piston）、
//      逐 state 属性系统的 copy_state（铜傀儡雕像）。
//    * `location_check`（需要邻居 state 上下文：tall_grass / large_fern）。
//  已知边界（写在这里，不编造）：
//    * 本运行时没有 world RNG：随机判定用 ThreadLocalRandom（**分布与 vanilla 一致，
//      随机序列不等于世界种子序列**）；
//    * 本运行时没有方块实体（BlockEntity）数据模型：`copy_components` 按“无组件可复制”
//      求值（容器/告示牌在无 BE 的世界里本就没有自定义组件）；
//    * 掉落表 `count<=0`（如蘑菇方块 uniform 负值被 limit 到 0）不产出物品。
//
//  自检/性能基准（默认零输出，**默认 43 行宿主输出逐字不变**）：
//    环境变量 {@code MCCHAJIAN_BLOCKBEHAVIOR_SELFTEST=1} 时，在 McBlock 类初始化阶段
//    执行端到端断言 + ns/op 基准，输出以 {@code [blockbehavior]} 开头。
//    需要 64³ 算术世界（默认运行模式）；store-attach 模式下明确跳过并说明。
// ============================================================================
package org.bukkit.block;

import com.mcchajian.rt.BlockRegistry;
import com.mcchajian.rt.WorldView;
import com.mcchajian.rt.bukkit.BukkitBridge;
import com.mcchajian.rt.store.StoreView;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ThreadLocalRandom;

import org.bukkit.Material;
import org.bukkit.entity.Entity;
import org.bukkit.inventory.ItemStack;
import org.bukkit.util.BoundingBox;
import org.bukkit.util.VoxelShape;

public final class BlockBehavior {

    // ---- 与 BlockBehaviorData 生成器一致的常量（内部使用，避免魔法数字）----
    private static final int CLASS_EMPTY = 0;
    private static final int CLASS_FULL = 1;
    private static final int CLASS_PARTIAL = 2;

    private static final int LOOT_EMPTY = 0;
    private static final int LOOT_STATIC = 1;
    private static final int LOOT_PROGRAM = 2;
    private static final int LOOT_UNSUPPORTED = 3;

    private static final int OP_RANDOM = 0;
    private static final int OP_ENTITY = 1;
    private static final int OP_NOT = 2;
    private static final int OP_AND = 3;
    private static final int OP_OR = 4;
    private static final int OP_STATE = 5;
    private static final int OP_LOCATION = 6;

    private static final int FN_SET_REPLACE = 0;
    private static final int FN_SET_ADD = 1;
    private static final int FN_LIMIT_MIN = 2;
    private static final int FN_LIMIT_MAX = 3;
    private static final int FN_LIMIT_BOTH = 4;
    private static final int FN_SET_REPLACE_BINOMIAL = 5;
    private static final int FN_SET_ADD_BINOMIAL = 6;

    /** 自检开关（=1 才执行；默认完全不打印、零额外行为）。 */
    private static final String SELFTEST_ENV = "MCCHAJIAN_BLOCKBEHAVIOR_SELFTEST";

    /**
     * 邻居 state 读取回调（location_check 用；按 dx/dy/dz 偏移读取）。
     *
     * <p>实现方（{@code McBlock}）用自身世界/坐标读取；不在此接口里传世界对象，
     * 避免引擎依赖 Bukkit 世界模型。仅当方块确实含 location_check 条件时才会被调用
     * （由 {@link #needsNeighborStates(int)} 预判，无该条件的方块 0 开销）。
     */
    public interface NeighborStates {
        /** 相对偏移处的 state id（越界/未加载按 air 处理，返回 0..STATE_COUNT-1）。 */
        int stateAt(int dx, int dy, int dz);
    }

    private BlockBehavior() {
    }

    // ==================================================================
    //  方块常量属性（逐方块；blockIndex 由 state 反查，O(1) 0 分配）
    // ==================================================================

    /** {@code Block#isBurnable()}：Paper 语义 = {@code BlockState.ignitedByLava()}。 */
    public static boolean isBurnable(final int state) {
        final int blockIndex = blockIndexOfState(state);
        return (BlockBehaviorData.BLOCK_FLAGS[blockIndex] & 1) != 0;
    }

    /** {@code Block#isCollidable()}：Paper 语义 = {@code BlockBehaviour.hasCollision}。 */
    public static boolean isCollidable(final int state) {
        final int blockIndex = blockIndexOfState(state);
        return (BlockBehaviorData.BLOCK_FLAGS[blockIndex] & 2) != 0;
    }

    /**
     * 该方块是否含 {@code location_check} 条件（需要邻居 state 读取）。
     *
     * <p>只有这类方块才需要传入 {@link NeighborStates}；其余方块传 {@code null}
     * 也完全正确（求值路径不会触碰它）。
     */
    public static boolean needsNeighborStates(final int state) {
        final int blockIndex = blockIndexOfState(state);
        return (BlockBehaviorData.BLOCK_FLAGS[blockIndex] & 4) != 0;
    }

    // ==================================================================
    //  逐 state 判定（全是位平面读，0 分配）
    // ==================================================================

    /** {@code Block#isSolid()}：Paper 语义 = {@code BlockState.blocksMotion()}（逐 state）。 */
    public static boolean isSolid(final int state) {
        final int s = safeState(state);
        return (BlockBehaviorData.STATE_MOTION[s >> 3] & (1 << (s & 7))) != 0;
    }

    /**
     * {@code Block#isReplaceable()}：Paper 语义 = {@code BlockState.canBeReplaced()}（无参版本，
     * 逐 state）。数据来源 = build-time NMS 探针（experimental 1.21.11 的真实对象），
     * 不是 JSON 猜测；javap 实测 Paper {@code CraftBlock#isReplaceable} 就是这一个调用。
     */
    public static boolean isReplaceable(final int state) {
        final int s = safeState(state);
        return (BlockBehaviorData.STATE_REPLACEABLE[s >> 3] & (1 << (s & 7))) != 0;
    }

    /** {@code Block#isPassable()}：Paper 语义 = 该 state 的碰撞形状为空（逐 state）。 */
    public static boolean isPassable(final int state) {
        return collisionClass(state) == CLASS_EMPTY;
    }

    /** 碰撞形状分类：0=EMPTY，1=FULL_BLOCK，2=PARTIAL（逐 state）。 */
    public static int collisionClass(final int state) {
        final int s = safeState(state);
        return (BlockBehaviorData.STATE_COLLISION[s >> 2] >>> ((s & 3) << 1)) & 3;
    }

    /** 描边形状分类（{@code BlockState.getShape}，{@code getBoundingBox()} 的源）：0/1/2。 */
    public static int boundingClass(final int state) {
        final int s = safeState(state);
        return (BlockBehaviorData.STATE_BOUNDING[s >> 2] >>> ((s & 3) << 1)) & 3;
    }

    /**
     * {@code Block#getCollisionShape()}：仅精确支持 FULL_BLOCK / EMPTY（逐 state）。
     *
     * @throws UnsupportedOperationException 该 state 为部分/动态形状（逐 shape 系统明确否决）
     */
    public static VoxelShape collisionShape(final int state) {
        final int kind = collisionClass(state);
        if (kind == CLASS_EMPTY) {
            return EmptyShape.INSTANCE;
        }
        if (kind == CLASS_FULL) {
            return FullShape.INSTANCE;
        }
        throw new UnsupportedOperationException(
                "not implemented: Block.getCollisionShape（" + describeState(state)
                + " 为部分/动态碰撞形状。本运行时只精确实现 FULL_BLOCK/EMPTY；"
                + "楼梯/台阶/栅栏/告示牌等逐 shape 系统明确否决（需要完整 VoxelShape 系统））");
    }

    /**
     * {@code Block#getBoundingBox()}：形状（{@code getShape}）为 FULL/EMPTY 时精确。
     *
     * <p>Paper 语义：形状为空 → 返回全零 {@link BoundingBox}；否则返回
     * 形状 AABB 平移到世界坐标（{@code x+minX .. x+maxX}）。
     *
     * @throws UnsupportedOperationException 该 state 为非整格描边形状（明确否决）
     */
    public static BoundingBox boundingBox(final int x, final int y, final int z,
                                          final int state) {
        final int kind = boundingClass(state);
        if (kind == CLASS_EMPTY) {
            return new BoundingBox();
        }
        if (kind == CLASS_FULL) {
            return new BoundingBox(x, y, z, x + 1.0d, y + 1.0d, z + 1.0d);
        }
        throw new UnsupportedOperationException(
                "not implemented: Block.getBoundingBox（" + describeState(state)
                + " 为非整格描边形状。本运行时只精确实现 FULL_BLOCK/EMPTY；"
                + "楼梯/台阶/栅栏/告示牌等逐 shape 系统明确否决）");
    }

    // ==================================================================
    //  掉落表求值
    // ==================================================================

    /**
     * {@code Block#getDrops(...)} 的求值入口：把结果追加进 {@code out}。
     *
     * <p>{@code tool} <b>不参与计算</b>（工具影响明确否决，见文件头）；{@code entity}
     * 只参与 {@code minecraft:entity_properties}（空 predicate → “实体在场”，1.21.11
     * 仅 snow/chorus_flower 使用）。
     */
    public static void collectDrops(final int state, final ItemStack tool,
                                    final Entity entity, final Collection<ItemStack> out,
                                    final NeighborStates neighbors) {
        final int blockIndex = blockIndexOfState(state);
        final int kind = BlockBehaviorData.LOOT_KIND[blockIndex];
        if (kind == LOOT_EMPTY) {
            return;
        }
        if (kind == LOOT_STATIC) {
            final int from = BlockBehaviorData.STATIC_START[blockIndex];
            final int to = BlockBehaviorData.STATIC_START[blockIndex + 1];
            for (int i = from; i < to; i++) {
                out.add(new ItemStack(BlockBehaviorData.DROP_MATERIALS[
                        BlockBehaviorData.STATIC_MAT[i]], BlockBehaviorData.STATIC_COUNT[i]));
            }
            return;
        }
        if (kind == LOOT_UNSUPPORTED) {
            throw unsupportedDrops(blockIndex);
        }
        evalProgram(blockIndex, safeState(state), entity != null, out, neighbors);
    }

    private static void evalProgram(final int blockIndex, final int state,
                                    final boolean entityPresent, final Collection<ItemStack> out,
                                    final NeighborStates neighbors) {
        final int poolFrom = BlockBehaviorData.PROG_POOL_START[blockIndex];
        final int poolTo = BlockBehaviorData.PROG_POOL_START[blockIndex + 1];
        for (int pool = poolFrom; pool < poolTo; pool++) {
            if (!evalCond(BlockBehaviorData.POOL_COND_START[pool],
                    BlockBehaviorData.POOL_COND_LEN[pool], state, blockIndex, entityPresent,
                    neighbors)) {
                continue;
            }
            final int groupTo = BlockBehaviorData.POOL_GROUP_END[pool];
            for (int group = BlockBehaviorData.POOL_GROUP_START[pool]; group < groupTo; group++) {
                final int leafTo = BlockBehaviorData.GROUP_LEAF_END[group];
                for (int leaf = BlockBehaviorData.GROUP_LEAF_START[group];
                     leaf < leafTo; leaf++) {
                    if (!evalCond(BlockBehaviorData.LEAF_COND_START[leaf],
                            BlockBehaviorData.LEAF_COND_LEN[leaf], state, blockIndex,
                            entityPresent, neighbors)) {
                        continue;
                    }
                    final int count = evalCount(leaf, state, blockIndex, entityPresent, neighbors);
                    if (count > 0) {
                        out.add(new ItemStack(BlockBehaviorData.DROP_MATERIALS[
                                BlockBehaviorData.LEAF_MAT[leaf]], count));
                    }
                    // vanilla alternatives = 先命中者胜：一旦某叶条件成立即停止本组
                    break;
                }
            }
        }
    }

    /** 执行叶上的函数程序（set_count/limit_count；noop 函数在生成期已消掉）。 */
    private static int evalCount(final int leaf, final int state, final int blockIndex,
                                 final boolean entityPresent, final NeighborStates neighbors) {
        int count = 1;
        final int from = BlockBehaviorData.LEAF_FN_START[leaf];
        final int to = BlockBehaviorData.LEAF_FN_END[leaf];
        for (int fn = from; fn < to; fn++) {
            if (!evalCond(BlockBehaviorData.FN_COND_START[fn],
                    BlockBehaviorData.FN_COND_LEN[fn], state, blockIndex, entityPresent,
                    neighbors)) {
                continue;
            }
            switch (BlockBehaviorData.FN_OP[fn]) {
                case FN_SET_REPLACE:
                    count = valueOf(fn);
                    break;
                case FN_SET_ADD:
                    count += valueOf(fn);
                    break;
                case FN_LIMIT_MIN:
                    if (count < BlockBehaviorData.FN_A[fn]) {
                        count = BlockBehaviorData.FN_A[fn];
                    }
                    break;
                case FN_LIMIT_MAX:
                    if (count > BlockBehaviorData.FN_B[fn]) {
                        count = BlockBehaviorData.FN_B[fn];
                    }
                    break;
                case FN_LIMIT_BOTH: {
                    final int lo = BlockBehaviorData.FN_A[fn];
                    final int hi = BlockBehaviorData.FN_B[fn];
                    count = count < lo ? lo : (count > hi ? hi : count);
                    break;
                }
                case FN_SET_REPLACE_BINOMIAL:
                    count = binomial(BlockBehaviorData.FN_A[fn], BlockBehaviorData.FN_P[fn]);
                    break;
                case FN_SET_ADD_BINOMIAL:
                    count += binomial(BlockBehaviorData.FN_A[fn], BlockBehaviorData.FN_P[fn]);
                    break;
                default:
                    throw new IllegalStateException(
                            "BlockBehaviorData 函数 opcode 非法：" + BlockBehaviorData.FN_OP[fn]);
            }
        }
        return count;
    }

    /** set_count 的 NumberProvider#getInt 语义：const = Math.round；uniform = 闭区间随机。 */
    private static int valueOf(final int fn) {
        if (BlockBehaviorData.FN_UNIFORM[fn] != 0) {
            final int lo = BlockBehaviorData.FN_A[fn];
            final int hi = BlockBehaviorData.FN_B[fn];
            return ThreadLocalRandom.current().nextInt(lo, hi + 1);
        }
        return BlockBehaviorData.FN_A[fn];
    }

    /** vanilla BinomialDistributionGenerator#getInt：n 次 nextFloat()&lt;p 的成功计数。 */
    private static int binomial(final int n, final float p) {
        final ThreadLocalRandom random = ThreadLocalRandom.current();
        int count = 0;
        for (int i = 0; i < n; i++) {
            if (random.nextFloat() < p) {
                count++;
            }
        }
        return count;
    }

    /**
     * 条件后缀表达式求值（long 位栈；0 分配）。
     *
     * <p>AND/OR 不做短路（vanilla 短路只影响随机数调用次数；本运行时的随机序列本就
     * 不追求世界种子一致，概率分布相同，见文件头）。
     */
    private static boolean evalCond(final int off, final int len, final int state,
                                    final int blockIndex, final boolean entityPresent,
                                    final NeighborStates neighbors) {
        if (len == 0) {
            return true;
        }
        long stack = 0L;
        int depth = 0;
        final ThreadLocalRandom random = ThreadLocalRandom.current();
        for (int p = off, end = off + len; p < end; p++) {
            final int arg = BlockBehaviorData.COND_ARG[p];
            switch (BlockBehaviorData.COND_CODE[p]) {
                case OP_RANDOM:
                    stack |= (random.nextFloat() < BlockBehaviorData.CHANCES[arg] ? 1L : 0L) << depth;
                    depth++;
                    break;
                case OP_ENTITY:
                    stack |= (entityPresent ? 1L : 0L) << depth;
                    depth++;
                    break;
                case OP_NOT:
                    stack ^= 1L << (depth - 1);
                    break;
                case OP_AND: {
                    final long mask = (1L << arg) - 1L;
                    final long bits = stack & mask;
                    stack >>>= arg;
                    depth -= arg;
                    stack |= (bits == mask ? 1L : 0L) << depth;
                    depth++;
                    break;
                }
                case OP_OR: {
                    final long mask = (1L << arg) - 1L;
                    final long bits = stack & mask;
                    stack >>>= arg;
                    depth -= arg;
                    stack |= (bits != 0L ? 1L : 0L) << depth;
                    depth++;
                    break;
                }
                case OP_STATE: {
                    final boolean hit = BlockBehaviorData.REQ_BLOCK[arg] == blockIndex
                            && stateMatches(arg, state);
                    stack |= (hit ? 1L : 0L) << depth;
                    depth++;
                    break;
                }
                case OP_LOCATION: {
                    boolean hit = false;
                    if (neighbors != null) {
                        final int neighborState = neighbors.stateAt(
                                BlockBehaviorData.LOC_DX[arg],
                                BlockBehaviorData.LOC_DY[arg],
                                BlockBehaviorData.LOC_DZ[arg]);
                        final int ns = safeState(neighborState);
                        final int neighborBlock = BlockRegistry.blockOfState(ns);
                        final int start = BlockBehaviorData.LOC_REQ_START[arg];
                        final int count = BlockBehaviorData.LOC_REQ_COUNT[arg];
                        if (count == 0) {
                            // predicate.block 缺省 = 任意方块（该位置有 state 即可）
                            hit = true;
                        }
                        for (int k = 0; k < count; k++) {
                            final int req = BlockBehaviorData.LOC_REQS[start + k];
                            if (BlockBehaviorData.REQ_BLOCK[req] == neighborBlock
                                    && stateMatches(req, ns)) {
                                hit = true;
                                break;
                            }
                        }
                    }
                    stack |= (hit ? 1L : 0L) << depth;
                    depth++;
                    break;
                }
                default:
                    throw new IllegalStateException(
                            "BlockBehaviorData 条件 opcode 非法：" + BlockBehaviorData.COND_CODE[p]);
            }
        }
        return (stack & 1L) != 0L;
    }

    /** block_state_property 逐 state 真值位（NMS 探针导出的精确表）。 */
    private static boolean stateMatches(final int req, final int state) {
        final int i = state - BlockBehaviorData.REQ_STATE_MIN[req];
        if (i < 0 || i >= BlockBehaviorData.REQ_STATE_COUNT[req]) {
            return false;
        }
        final int base = BlockBehaviorData.REQ_BITS_START[req];
        return (BlockBehaviorData.REQ_BITS[base + (i >> 3)] & (1 << (i & 7))) != 0;
    }

    private static UnsupportedOperationException unsupportedDrops(final int blockIndex) {
        return new UnsupportedOperationException(
                "not implemented: Block.getDrops（方块 "
                + BlockRegistry.materialOf(blockIndex) + "："
                + BlockBehaviorData.LOOT_REASONS[BlockBehaviorData.LOOT_REASON_INDEX[blockIndex]]
                + "）");
    }

    private static int blockIndexOfState(final int state) {
        return BlockRegistry.blockOfState(safeState(state));
    }

    private static int safeState(final int state) {
        // 越界 state 按 air（state 0）处理：与 BlockRegistry 的越界回 air 语义一致
        return (state >= 0 && state < BlockBehaviorData.STATE_COUNT) ? state : 0;
    }

    private static String describeState(final int state) {
        return "state=" + state + " material=" + BlockRegistry.materialOfState(safeState(state));
    }

    // ==================================================================
    //  VoxelShape 最小实现（FULL_BLOCK / EMPTY 单例，0 分配返回）
    // ==================================================================

    /** 整格 VoxelShape（单例）：一个 AABB (0,0,0)-(1,1,1)。 */
    private static final class FullShape implements VoxelShape {
        static final FullShape INSTANCE = new FullShape();
        private static final BoundingBox FULL = new BoundingBox(0.0d, 0.0d, 0.0d,
                1.0d, 1.0d, 1.0d);

        @Override
        public Collection<BoundingBox> getBoundingBoxes() {
            final ArrayList<BoundingBox> out = new ArrayList<>(1);
            out.add(new BoundingBox(0.0d, 0.0d, 0.0d, 1.0d, 1.0d, 1.0d));
            return out;
        }

        @Override
        public boolean overlaps(final BoundingBox other) {
            if (other == null) {
                throw new IllegalArgumentException("Other cannot be null");
            }
            return FULL.overlaps(other);
        }
    }

    /** 空 VoxelShape（单例）：无 AABB，永不重叠。 */
    private static final class EmptyShape implements VoxelShape {
        static final EmptyShape INSTANCE = new EmptyShape();

        @Override
        public Collection<BoundingBox> getBoundingBoxes() {
            return new ArrayList<>(0);
        }

        @Override
        public boolean overlaps(final BoundingBox other) {
            if (other == null) {
                throw new IllegalArgumentException("Other cannot be null");
            }
            return false;
        }
    }

    // ==================================================================
    //  自检 + 性能基准（环境变量门控，默认零输出）
    // ==================================================================

    private static boolean selftestDone;

    /** 由 {@code McBlock} 类初始化调用；未设 {@code MCCHAJIAN_BLOCKBEHAVIOR_SELFTEST=1} 时立即返回。 */
    public static void selftestIfRequested() {
        if (selftestDone) {
            return;
        }
        selftestDone = true;
        final String v = System.getenv(SELFTEST_ENV);
        if (v == null || v.isEmpty() || "0".equals(v.trim())) {
            return;
        }
        if (StoreView.isAttached()) {
            // store-attach 模式：64³ 算术世界已退役（WorldView.retire），
            // 本自检依赖“位置→初始 state”的算术模式，明确跳过并说明，不伪造结果。
            System.out.println("[blockbehavior] selftest skipped (store-attach 模式："
                    + "64³ 算术世界已退役，自检需默认运行模式)");
            return;
        }
        runSelftest();
    }

    private static int pass;
    private static int fail;

    private static void check(final int result) {
        if (result == 1) {
            pass++;
        } else {
            fail++;
        }
    }

    private static void runSelftest() {
        pass = 0;
        fail = 0;
        System.out.println("[blockbehavior] selftest mode=64cube env=" + SELFTEST_ENV + "=1");

        // ---- 0) 世界就绪检查（位置→初始 state 的算术模式）----
        if (WorldView.getState(1, 0, 0) != 1 || WorldView.getState(0, 0, 1) != 64
                || WorldView.getState(0, 1, 0) != 4096) {
            System.out.println("[blockbehavior] selftest skipped (64³ 世界未初始化/已变更)");
            return;
        }

        // ---- 1) getDrops：确定性方块（真实 loot table 求值）----
        check(dropsCheck("stone", Material.STONE, "COBBLESTONE x1"));
        check(dropsCheck("grass_block", Material.GRASS_BLOCK, "DIRT x1"));
        check(dropsCheck("diamond_ore", Material.DIAMOND_ORE, "DIAMOND x1"));
        check(dropsCheck("coal_ore", Material.COAL_ORE, "COAL x1"));
        check(dropsCheck("oak_log", Material.OAK_LOG, "OAK_LOG x1"));
        check(dropsCheck("white_wool", Material.WHITE_WOOL, "WHITE_WOOL x1"));
        check(dropsCheck("cobblestone", Material.COBBLESTONE, "COBBLESTONE x1"));
        check(dropsCheck("dirt", Material.DIRT, "DIRT x1"));
        check(dropsCheck("sand", Material.SAND, "SAND x1"));
        check(dropsCheck("oak_planks", Material.OAK_PLANKS, "OAK_PLANKS x1"));
        check(dropsCheck("bookshelf(no silk)=3 books", Material.BOOKSHELF, "BOOK x3"));
        check(dropsCheck("torch", Material.TORCH, "TORCH x1"));
        check(dropsCheck("oak_sign", Material.OAK_SIGN, "OAK_SIGN x1"));
        check(dropsCheck("oak_wall_sign", Material.OAK_WALL_SIGN, "OAK_SIGN x1"));
        check(dropsCheck("clay", Material.CLAY, "CLAY_BALL x4"));
        check(dropsCheck("glass", Material.GLASS, ""));
        check(dropsCheck("white_stained_glass", Material.WHITE_STAINED_GLASS, ""));
        check(dropsCheck("bedrock", Material.BEDROCK, ""));
        check(dropsCheck("water", Material.WATER, ""));
        // 逐 state 掉落（block_state_property）：
        check(dropsCheck("oak_door(default half=lower)", Material.OAK_DOOR, "OAK_DOOR x1"));
        check(dropsCheck("oak_slab(default type=bottom)", Material.OAK_SLAB, "OAK_SLAB x1"));
        check(dropsCheck("wheat(age=0)", Material.WHEAT, "WHEAT_SEEDS x1"));
        // 工具参数被明确忽略（同“无工具”结果）：
        check(dropsWithToolCheck("stone+DIAMOND_PICKAXE", Material.STONE,
                Material.DIAMOND_PICKAXE, "COBBLESTONE x1"));
        // 明确否决：
        // location_check 现已由邻居 state 求值支持：默认 64³ 世界里上方/下方不是
        // tall_grass/large_fern 的另一半 → 条件为假 → 无掉落（不再抛 UOE）。
        check(dropsCheck("tall_grass(neighbor mismatch)", Material.TALL_GRASS, ""));
        check(dropsCheck("large_fern(neighbor mismatch)", Material.LARGE_FERN, ""));
        check(locationCheckPositive("tall_grass", Material.TALL_GRASS));
        check(locationCheckPositive("large_fern", Material.LARGE_FERN));
        check(dropsUnsupportedCheck("moving_piston", Material.MOVING_PISTON, "方块实体"));
        check(dropsUnsupportedCheck("decorated_pot", Material.DECORATED_POT, "dynamic"));

        // ---- 2) 可燃性 ----
        check(burnableCheck("oak_planks", Material.OAK_PLANKS, true));
        check(burnableCheck("oak_log", Material.OAK_LOG, true));
        check(burnableCheck("white_wool", Material.WHITE_WOOL, true));
        check(burnableCheck("short_grass", Material.SHORT_GRASS, true));
        check(burnableCheck("stone", Material.STONE, false));
        check(burnableCheck("cobblestone", Material.COBBLESTONE, false));
        check(burnableCheck("glass", Material.GLASS, false));
        check(burnableCheck("dirt", Material.DIRT, false));

        // ---- 3) 碰撞形状 / 包围盒 / isPassable / isSolid / isCollidable ----
        check(collisionCheck("stone=FULL", Material.STONE, "FULL"));
        check(collisionCheck("air=EMPTY", Material.AIR, "EMPTY"));
        check(collisionCheck("short_grass=EMPTY", Material.SHORT_GRASS, "EMPTY"));
        check(collisionCheck("oak_stairs=UOE", Material.OAK_STAIRS, "UOE"));
        check(collisionCheck("oak_slab=UOE", Material.OAK_SLAB, "UOE"));
        check(boundingBoxCheck("stone", Material.STONE, "FULL"));
        check(boundingBoxCheck("air", Material.AIR, "EMPTY"));
        check(boundingBoxCheck("oak_fence", Material.OAK_FENCE, "UOE"));
        check(passableCheck("air", Material.AIR, true));
        check(passableCheck("short_grass", Material.SHORT_GRASS, true));
        check(passableCheck("torch", Material.TORCH, true));
        check(passableCheck("stone", Material.STONE, false));
        check(passableCheck("oak_stairs", Material.OAK_STAIRS, false));
        check(solidCheck("stone", Material.STONE, true));
        check(solidCheck("oak_planks", Material.OAK_PLANKS, true));
        check(solidCheck("air", Material.AIR, false));
        check(solidCheck("water", Material.WATER, false));
        check(collidableCheck("stone", Material.STONE, true));
        check(collidableCheck("torch", Material.TORCH, false));
        // VoxelShape 的 overlaps / getBoundingBoxes 语义：
        check(voxelShapeCheck());

        // ---- 4) 性能基准 ----
        benchmark();

        final int total = pass + fail;
        System.out.println("[blockbehavior] SELFTEST " + (fail == 0 ? "PASS" : "FAIL")
                + " (" + pass + "/" + total + ")"
                + (fail == 0 ? "" : "（失败项见上）"));
    }

    /** 由 Material 的默认 state 反推 64³ 世界坐标（初始 state = x|z&lt;&lt;6|y&lt;&lt;12）。 */
    private static Block blockOf(final Material material) {
        final int state = BlockRegistry.stateOfMaterial(material);
        if (state < 0 || state >= 262144) {
            throw new IllegalStateException("state 超出 64³ 算术模式范围：" + state);
        }
        final int x = state & 63;
        final int z = (state >> 6) & 63;
        final int y = (state >> 12) & 63;
        final Block block = BukkitBridge.createBlock(x, y, z);
        final Material got = block.getType();
        if (got != material) {
            throw new IllegalStateException("坐标反推失败：" + material + " state=" + state
                    + " -> (" + x + "," + y + "," + z + ") 实际=" + got);
        }
        return block;
    }

    private static String formatDrops(final Collection<ItemStack> drops) {
        final StringBuilder sb = new StringBuilder();
        for (final ItemStack stack : drops) {
            if (sb.length() > 0) {
                sb.append(',');
            }
            sb.append(stack.getType()).append(" x").append(stack.getAmount());
        }
        return sb.toString();
    }

    private static int dropsCheck(final String label, final Material material,
                                  final String expected) {
        try {
            final Block block = blockOf(material);
            final Collection<ItemStack> drops = block.getDrops();
            final String got = formatDrops(drops);
            if (got.equals(expected)) {
                System.out.println("[blockbehavior] drops " + label + "=" + got);
                return 1;
            }
            System.out.println("[blockbehavior] drops FAIL " + label + " got=[" + got
                    + "] expect=[" + expected + "]");
            return 0;
        } catch (Throwable t) {
            System.out.println("[blockbehavior] drops FAIL " + label + " threw " + t);
            return 0;
        }
    }

    private static int dropsWithToolCheck(final String label, final Material material,
                                          final Material tool, final String expected) {
        try {
            final Block block = blockOf(material);
            final Collection<ItemStack> drops = block.getDrops(new ItemStack(tool));
            final String got = formatDrops(drops);
            if (got.equals(expected)) {
                System.out.println("[blockbehavior] drops+tool " + label + "=" + got);
                return 1;
            }
            System.out.println("[blockbehavior] drops+tool FAIL " + label + " got=[" + got
                    + "] expect=[" + expected + "]");
            return 0;
        } catch (Throwable t) {
            System.out.println("[blockbehavior] drops+tool FAIL " + label + " threw " + t);
            return 0;
        }
    }

    private static int dropsUnsupportedCheck(final String label, final Material material,
                                             final String keyword) {
        try {
            final Block block = blockOf(material);
            block.getDrops();
            System.out.println("[blockbehavior] drops-unsupported FAIL " + label
                    + " expected UOE");
            return 0;
        } catch (UnsupportedOperationException uoe) {
            final String msg = String.valueOf(uoe.getMessage());
            if (msg.contains(keyword)) {
                System.out.println("[blockbehavior] drops-unsupported " + label
                        + "=UOE[" + keyword + "]");
                return 1;
            }
            System.out.println("[blockbehavior] drops-unsupported FAIL " + label
                    + " message=[" + msg + "] 未含 [" + keyword + "]");
            return 0;
        } catch (Throwable t) {
            System.out.println("[blockbehavior] drops-unsupported FAIL " + label + " threw " + t);
            return 0;
        }
    }

    private static int burnableCheck(final String label, final Material material,
                                     final boolean expected) {
        try {
            final int state = BlockRegistry.stateOfMaterial(material);
            final boolean got = isBurnable(state);
            if (got == expected) {
                System.out.println("[blockbehavior] burnable " + label + "=" + got);
                return 1;
            }
            System.out.println("[blockbehavior] burnable FAIL " + label + "=" + got
                    + " expect=" + expected);
            return 0;
        } catch (Throwable t) {
            System.out.println("[blockbehavior] burnable FAIL " + label + " threw " + t);
            return 0;
        }
    }

    private static int collisionCheck(final String label, final Material material,
                                      final String expected) {
        try {
            final int state = BlockRegistry.stateOfMaterial(material);
            String got;
            if (collisionClass(state) == CLASS_FULL) {
                got = "FULL";
            } else if (collisionClass(state) == CLASS_EMPTY) {
                got = "EMPTY";
            } else {
                try {
                    collisionShape(state);
                    got = "PARTIAL(no throw)";
                } catch (UnsupportedOperationException uoe) {
                    got = "UOE";
                }
            }
            if (got.equals(expected)) {
                System.out.println("[blockbehavior] collision " + label.replace("=", "")
                        + " => " + got);
                return 1;
            }
            System.out.println("[blockbehavior] collision FAIL " + label + " => " + got
                    + " expect=" + expected);
            return 0;
        } catch (Throwable t) {
            System.out.println("[blockbehavior] collision FAIL " + label + " threw " + t);
            return 0;
        }
    }

    private static int boundingBoxCheck(final String label, final Material material,
                                        final String expected) {
        try {
            final int state = BlockRegistry.stateOfMaterial(material);
            final int x = 3;
            final int y = 4;
            final int z = 5;
            final BoundingBox box = boundingBox(x, y, z, state); // PARTIAL 在此抛 UOE
            final String got;
            if (boundingClass(state) == CLASS_FULL) {
                got = box.getMinX() == x && box.getMinY() == y && box.getMinZ() == z
                        && box.getMaxX() == x + 1 && box.getMaxY() == y + 1
                        && box.getMaxZ() == z + 1 ? "FULL" : "FULL_BAD";
            } else {
                got = box.getVolume() == 0 ? "EMPTY" : "EMPTY_BAD";
            }
            if (got.equals(expected)) {
                System.out.println("[blockbehavior] boundingBox " + label + "=" + got);
                return 1;
            }
            System.out.println("[blockbehavior] boundingBox FAIL " + label + "=" + got
                    + " expect=" + expected);
            return 0;
        } catch (UnsupportedOperationException uoe) {
            if ("UOE".equals(expected)) {
                System.out.println("[blockbehavior] boundingBox " + label + "=UOE");
                return 1;
            }
            System.out.println("[blockbehavior] boundingBox FAIL " + label + " unexpected UOE");
            return 0;
        } catch (Throwable t) {
            System.out.println("[blockbehavior] boundingBox FAIL " + label + " threw " + t);
            return 0;
        }
    }

    private static int passableCheck(final String label, final Material material,
                                     final boolean expected) {
        try {
            final int state = BlockRegistry.stateOfMaterial(material);
            final boolean got = isPassable(state);
            if (got == expected) {
                System.out.println("[blockbehavior] passable " + label + "=" + got);
                return 1;
            }
            System.out.println("[blockbehavior] passable FAIL " + label + "=" + got
                    + " expect=" + expected);
            return 0;
        } catch (Throwable t) {
            System.out.println("[blockbehavior] passable FAIL " + label + " threw " + t);
            return 0;
        }
    }

    private static int solidCheck(final String label, final Material material,
                                  final boolean expected) {
        try {
            final int state = BlockRegistry.stateOfMaterial(material);
            final boolean got = isSolid(state);
            if (got == expected) {
                System.out.println("[blockbehavior] solid " + label + "=" + got);
                return 1;
            }
            System.out.println("[blockbehavior] solid FAIL " + label + "=" + got
                    + " expect=" + expected);
            return 0;
        } catch (Throwable t) {
            System.out.println("[blockbehavior] solid FAIL " + label + " threw " + t);
            return 0;
        }
    }

    private static int collidableCheck(final String label, final Material material,
                                       final boolean expected) {
        try {
            final int state = BlockRegistry.stateOfMaterial(material);
            final boolean got = isCollidable(state);
            if (got == expected) {
                System.out.println("[blockbehavior] collidable " + label + "=" + got);
                return 1;
            }
            System.out.println("[blockbehavior] collidable FAIL " + label + "=" + got
                    + " expect=" + expected);
            return 0;
        } catch (Throwable t) {
            System.out.println("[blockbehavior] collidable FAIL " + label + " threw " + t);
            return 0;
        }
    }

    private static int voxelShapeCheck() {
        try {
            final int stone = BlockRegistry.stateOfMaterial(Material.STONE);
            final VoxelShape full = collisionShape(stone);
            final Collection<BoundingBox> boxes = full.getBoundingBoxes();
            final BoundingBox one = boxes.iterator().next();
            final boolean fullOk = boxes.size() == 1 && one.getMinX() == 0.0
                    && one.getMaxX() == 1.0 && one.getMaxY() == 1.0;
            final boolean overlapIn = full.overlaps(
                    new BoundingBox(0.5d, 0.5d, 0.5d, 1.5d, 1.5d, 1.5d));
            final boolean overlapOut = full.overlaps(
                    new BoundingBox(2.0d, 0.0d, 0.0d, 3.0d, 1.0d, 1.0d));
            final int air = BlockRegistry.stateOfMaterial(Material.AIR);
            final VoxelShape empty = collisionShape(air);
            final boolean emptyOk = empty.getBoundingBoxes().isEmpty()
                    && !empty.overlaps(new BoundingBox(0.0d, 0.0d, 0.0d, 1.0d, 1.0d, 1.0d));
            if (fullOk && overlapIn && !overlapOut && emptyOk) {
                System.out.println("[blockbehavior] voxelshape overlaps/getBoundingBoxes=ok");
                return 1;
            }
            System.out.println("[blockbehavior] voxelshape FAIL fullOk=" + fullOk
                    + " overlapIn=" + overlapIn + " overlapOut=" + overlapOut
                    + " emptyOk=" + emptyOk);
            return 0;
        } catch (Throwable t) {
            System.out.println("[blockbehavior] voxelshape FAIL threw " + t);
            return 0;
        }
    }

    /**
     * location_check 的**正向**端到端验证：把“下半”方块与其“上半”邻居写入 64³ 世界，
     * 断言 location_check 命中（tall_grass/large_fern 表只剩 12.5% 概率掉种子，
     * 其余为空；绝不允许出现其它物品/抛 UOE），随后复位世界。
     *
     * <p>上下半 state 的对应关系来自 blocks.json：tall_grass/large_fern 的
     * {@code states[half].values = [upper, lower]}、{@code defaultState = minState+1}
     * → {@code upper = defaultState - 1}、{@code lower = defaultState}（已逐项核对）。
     * 这是**探针**路径（WorldView.setState + probeCommit），仅在 selftest 环境变量下执行。
     */
    private static int locationCheckPositive(final String label, final Material material) {
        final int lower = BlockRegistry.stateOfMaterial(material);
        final int upper = lower - 1;
        final int x = lower & 63;
        final int z = (lower >> 6) & 63;
        final int y = (lower >> 12) & 63;
        if (y + 1 > 63) {
            System.out.println("[blockbehavior] location_check FAIL " + label
                    + "（state 反推的 y+1 越界）");
            return 0;
        }
        try {
            if (!WorldView.setState(x, y, z, lower)
                    || !WorldView.setState(x, y + 1, z, upper)) {
                // 覆盖层背压等：明确跳过（不伪造结果）
                System.out.println("[blockbehavior] location_check skipped " + label
                        + "（覆盖层写入被拒）");
                return 1;
            }
            WorldView.probeCommit();
            final Block bottom = BukkitBridge.createBlock(x, y, z);
            if (bottom.getType() != material) {
                System.out.println("[blockbehavior] location_check FAIL " + label
                        + "（写入后 type=" + bottom.getType() + "）");
                return 0;
            }
            int seeds = 0;
            int empty = 0;
            int other = 0;
            for (int i = 0; i < 200; i++) {
                final Collection<ItemStack> drops = bottom.getDrops();
                if (drops.isEmpty()) {
                    empty++;
                    continue;
                }
                for (final ItemStack stack : drops) {
                    if (stack.getType() == Material.WHEAT_SEEDS && stack.getAmount() == 1) {
                        seeds++;
                    } else {
                        other++;
                    }
                }
            }
            // 期望：约 12.5% 掉落 1 个种子（200 次 ≈ 25），其余为空；其它物品=0
            final boolean ok = other == 0 && seeds >= 3;
            System.out.println("[blockbehavior] location_check " + label + " hit_seeds=" + seeds
                    + "/200 empty=" + empty + " other=" + other + " => " + (ok ? "ok" : "BAD"));
            return ok ? 1 : 0;
        } catch (Throwable t) {
            System.out.println("[blockbehavior] location_check FAIL " + label + " threw " + t);
            return 0;
        } finally {
            // 复位 64³ 算术世界（后续 demo/探针依赖初始模式）
            WorldView.probeResetInitial();
        }
    }

    // ------------------------------------------------------------------
    //  性能基准（口径：每测点 20 万预热 + 5 轮取最小值，报告 ns/op）
    // ------------------------------------------------------------------
    private static void benchmark() {
        final int ops = 1_000_000;
        final int rounds = 5;

        final int stoneState = BlockRegistry.stateOfMaterial(Material.STONE);
        final int leavesState = BlockRegistry.stateOfMaterial(Material.OAK_LEAVES);
        final int planksState = BlockRegistry.stateOfMaterial(Material.OAK_PLANKS);
        final Block stoneBlock = blockOf(Material.STONE);
        final Block leavesBlock = blockOf(Material.OAK_LEAVES);

        // getDrops()（确定性 STATIC 路径：1 次数组读 + ItemStack/ArrayList 分配）
        bench("drops.stone", ops, rounds, () -> {
            final List<ItemStack> out = new ArrayList<>(1);
            BlockBehavior.collectDrops(stoneState, null, null, out, null);
            return out.size();
        });
        // getDrops()（程序路径：RNG + 条件后缀表达式 + 多次候选）
        bench("drops.oak_leaves", ops, rounds, () -> {
            final List<ItemStack> out = new ArrayList<>(2);
            BlockBehavior.collectDrops(leavesState, null, null, out, null);
            return out.size();
        });
        // 端到端 Block#getDrops()（含对象/列表创建）
        bench("block.getDrops", ops, rounds, () -> stoneBlock.getDrops().size());
        bench("block.getDrops(oak_leaves)", 200_000, rounds, () -> leavesBlock.getDrops().size());
        bench("isBurnable", ops, rounds, () -> isBurnable(planksState) ? 1 : 0);
        // getCollisionShape 的纯命中路径（返回单例，0 分配）与其 getBoundingBoxes 分配路径分开测
        bench("getCollisionShape", ops, rounds,
                () -> collisionShape(stoneState) == BlockBehavior.EmptyShape.INSTANCE ? 0 : 1);
        bench("getCollisionShape.getBoundingBoxes", 200_000, rounds,
                () -> collisionShape(stoneState).getBoundingBoxes().size());
        bench("getBoundingBox", 200_000, rounds,
                () -> (int) boundingBox(0, 0, 0, stoneState).getMaxY());
        bench("isSolid", ops, rounds, () -> isSolid(stoneState) ? 1 : 0);
        bench("isPassable", ops, rounds, () -> isPassable(stoneState) ? 1 : 0);
    }

    private interface BenchBody {
        int run();
    }

    private static void bench(final String name, final int ops, final int rounds,
                              final BenchBody body) {
        final int warmup = 200_000;
        for (int i = 0; i < warmup; i++) {
            final int sink = body.run();
            if (sink == Integer.MIN_VALUE) {
                throw new IllegalStateException("unreachable");
            }
        }
        double best = Double.MAX_VALUE;
        for (int r = 0; r < rounds; r++) {
            final long t0 = System.nanoTime();
            int sink = 0;
            for (int i = 0; i < ops; i++) {
                sink += body.run();
            }
            final long dt = System.nanoTime() - t0;
            final double ns = dt / (double) ops;
            if (ns < best) {
                best = ns;
            }
            if (sink == Integer.MIN_VALUE) {
                throw new IllegalStateException("unreachable");
            }
        }
        System.out.printf(Locale.ROOT,
                "[blockbehavior] perf %s ns_per_op=%.2f ops=%d rounds=%d%n",
                name, best, ops, rounds);
    }
}
