package com.mcchajian.rt;

/**
 * 世界块 Java 侧 A/B 原语（契约：docs/contracts/world-layout-v1.md，已冻结）。
 *
 * <p>内存布局（相对 {@code worldBase}）：
 * <pre>
 *   0   magic      0x4D43574C445F3031 ("MCWLD_01")
 *   8   abi        1
 *   16  bits       6      // 每轴 6 位 -> 64×64×64
 *   24  blocks_off 128
 *   32  overlay_off 128 + 64^3*4
 *   40  overlay_cap 4096
 *   48  overlay_pushed    Java 写（release）
 *   56  overlay_committed C++ 写（release）
 *   128 blocks  u32 × 262144
 *   ... overlay 16B 记录（x,y,z,state）
 * </pre>
 *
 * <p><b>A 类原语</b>：{@link #getState} 的 blocks 分支直接用
 * {@code index = x | (z<<6) | (y<<12)} 算绝对地址后 {@code Unsafe.getInt}，全程 0 次 JNI。
 *
 * <p><b>B 类原语</b>：{@link #setState} 向覆盖层追加 16B 记录并 release 发布
 * {@code overlay_pushed}；{@link #getState} 先按 seq 倒序扫描未提交区间
 * {@code [committed, pushed)}，命中即返回，从而实现“读己之写”（同 tick 内立即可见）。
 *
 * <p>本类<b>不</b>调用任何 JNI；{@link #jniCalls} 恒为 0，作为 A 类零过桥的自证。
 */
public final class WorldView {

    private WorldView() {
    }

    // ---- 世界头字段偏移（相对 worldBase）----
    static final long W_MAGIC           = 0L;
    static final long W_ABI             = 8L;
    static final long W_BITS            = 16L;
    static final long W_BLOCKS_OFF      = 24L;
    static final long W_OVERLAY_OFF     = 32L;
    static final long W_OVERLAY_CAP     = 40L;
    static final long W_OVERLAY_PUSHED  = 48L;
    static final long W_OVERLAY_COMMITTED = 56L;

    /** 桥头 reserved[0]（偏移 96）存放 world_offset；0 表示无世界。 */
    static final long BRIDGE_WORLD_OFFSET = 96L;

    /** 世界 magic："MCWLD_01"。 */
    public static final long MAGIC = 0x4D43574C445F3031L;
    public static final long ABI_EXPECTED = 1L;
    public static final long BITS_EXPECTED = 6L;
    /** 每轴尺寸 = 2^bits = 64。 */
    public static final int DIM = 64;
    /** 方块总数 = 64^3。 */
    public static final int BLOCK_COUNT = DIM * DIM * DIM;

    // ---- 静态计数（验收观测点）----
    /** 本类不调用 JNI：此计数保持 0（A 类零过桥自证）。 */
    public static volatile long jniCalls = 0L;
    /** 覆盖层成功写入条数。 */
    public static volatile long overlayWrites = 0L;
    /** 覆盖层背压拒绝次数。 */
    public static volatile long overlayRejects = 0L;

    private static long worldBase = 0L;
    private static long blocksBase = 0L;
    private static long overlayOff = 0L;
    private static long overlayCap = 0L;
    private static long abi = 0L;
    private static volatile boolean ready = false;
    /**
     * P8b-5：64³ 职责退役开关。挂载真实存档镜像（{@link com.mcchajian.rt.store.StoreView#isAttached()}）
     * 时由 {@code Bootstrap} 在启动流程（交叉校验等一次性自检）之后置位；此后任何残留的
     * {@link #rawState}/{@link #setState} 调用一律短路（读返回 0、写返回 false 且不触碰内存），
     * 保证 attach 模式下 64³ 世界不再承担任何读写职责。非挂载模式此开关恒为 false，行为逐字不变。
     */
    private static volatile boolean retired = false;

    /**
     * 定位并校验世界块。
     *
     * @param bridgeBase 宿主映射的桥内存基址
     * @throws IllegalStateException 世界块缺失或 magic/abi/bits 不符（消息携带实际值）
     */
    public static synchronized void init(long bridgeBase) {
        ready = false;
        retired = false;
        worldBase = 0L;
        blocksBase = 0L;
        overlayOff = 0L;
        overlayCap = 0L;
        abi = 0L;

        if (bridgeBase == 0L) {
            throw new IllegalStateException("bridgeBase=0 (Bootstrap.start not called)");
        }

        final long off = UnsafeAccess.getLong(bridgeBase + BRIDGE_WORLD_OFFSET);
        if (off == 0L) {
            throw new IllegalStateException(
                    "world_offset=0 (header.reserved[0] unset; world block not created)");
        }
        final long wb = bridgeBase + off;

        final long magic = UnsafeAccess.getLong(wb + W_MAGIC);
        final long wAbi = UnsafeAccess.getLong(wb + W_ABI);
        final long bits = UnsafeAccess.getLong(wb + W_BITS);
        if (magic != MAGIC) {
            throw new IllegalStateException(String.format(
                    "magic=0x%016x expected 0x%016x (world_offset=%d, worldBase=0x%x)",
                    magic, MAGIC, off, wb));
        }
        if (wAbi != ABI_EXPECTED) {
            throw new IllegalStateException(String.format(
                    "abi=%d expected %d (worldBase=0x%x)", wAbi, ABI_EXPECTED, wb));
        }
        if (bits != BITS_EXPECTED) {
            throw new IllegalStateException(String.format(
                    "bits=%d expected %d (worldBase=0x%x)", bits, BITS_EXPECTED, wb));
        }

        final long blocksOff = UnsafeAccess.getLong(wb + W_BLOCKS_OFF);
        final long ooff = UnsafeAccess.getLong(wb + W_OVERLAY_OFF);
        final long cap = UnsafeAccess.getLong(wb + W_OVERLAY_CAP);
        if (blocksOff <= 0L) {
            throw new IllegalStateException("blocks_off=" + blocksOff + " invalid (must be > 0)");
        }
        if (ooff <= 0L) {
            throw new IllegalStateException("overlay_off=" + ooff + " invalid (must be > 0)");
        }
        if (cap <= 0L || (cap & (cap - 1L)) != 0L) {
            throw new IllegalStateException("overlay_cap=" + cap + " invalid (must be a power of two)");
        }

        blocksBase = wb + blocksOff;
        overlayOff = ooff;
        overlayCap = cap;
        abi = wAbi;
        worldBase = wb;
        ready = true;
    }

    /** 世界块是否已成功初始化。 */
    /** 绕过覆盖层直读 blocks（仅用于验证 tick 边界提交，测试用）。 */
    public static int rawState(int x, int y, int z) {
        if (retired) return 0;
        if (!ready || (x & ~63) != 0 || (y & ~63) != 0 || (z & ~63) != 0) return 0;
        return UnsafeAccess.getInt(blocksBase + (long) ((x | (z << 6) | (y << 12)) * 4));
    }

    public static boolean isReady() {
        return ready;
    }

    /**
     * P8b-5：退役 64³ 职责（挂载真实存档时调用）。置位后 {@link #rawState} 恒返回 0、
     * {@link #setState} 恒返回 {@code false} 且不触碰内存。
     *
     * <p>必须由 {@code Bootstrap} 在启动阶段所有一次性自检（如 store/world 交叉校验）<b>之后</b>
     * 调用，避免影响这些合法的启动期读取。非挂载模式不调用，行为不变。
     */
    public static void retire() {
        retired = true;
    }

    /** 64³ 职责是否已退役（诊断用）。 */
    public static boolean isRetired() {
        return retired;
    }

    /** 世界 ABI（校验通过后可用）。 */
    public static long abi() {
        return abi;
    }

    /** 每轴尺寸（64）。 */
    public static int dim() {
        return DIM;
    }

    /** worldBase（诊断用；未初始化返回 0）。 */
    public static long worldBase() {
        return worldBase;
    }

    /**
     * 读一格状态。
     *
     * <p>越界返回 0（AIR）且不触碰内存；否则先扫覆盖层未提交区间
     * {@code [committed, pushed)}（seq 倒序取最新），再回落到 blocks。
     */
    public static int getState(int x, int y, int z) {
        if ((x & ~63) != 0 || (y & ~63) != 0 || (z & ~63) != 0) {
            return 0; // 越界：不做任何访问
        }
        final long wb = worldBase;
        if (wb == 0L) {
            return 0;
        }

        // 覆盖层：先读水位（acquire），只有存在未提交记录时才逐个比对
        final long pushed = UnsafeAccess.getLongVolatile(wb + W_OVERLAY_PUSHED);
        final long committed = UnsafeAccess.getLongVolatile(wb + W_OVERLAY_COMMITTED);
        if (pushed > committed) {
            final long mask = overlayCap - 1L;
            final long off = overlayOff;
            for (long seq = pushed - 1L; seq >= committed; seq--) {
                final long rec = wb + off + ((seq & mask) << 4);
                if (UnsafeAccess.getInt(rec) == x
                        && UnsafeAccess.getInt(rec + 4L) == y
                        && UnsafeAccess.getInt(rec + 8L) == z) {
                    return UnsafeAccess.getInt(rec + 12L);
                }
            }
        }

        // blocks：纯位运算定位，Unsafe 绝对地址读，0 JNI
        final int index = x | (z << 6) | (y << 12);
        return UnsafeAccess.getInt(blocksBase + (((long) index) << 2));
    }

    /**
     * 写一格状态（覆盖层追加 + release 发布）。
     *
     * @return {@code true} 已入队；{@code false} 越界或覆盖层已满（背压，不覆盖旧记录）
     */
    public static boolean setState(int x, int y, int z, int state) {
        if (retired) return false;
        if ((x & ~63) != 0 || (y & ~63) != 0 || (z & ~63) != 0) {
            return false;
        }
        final long wb = worldBase;
        if (wb == 0L) {
            return false;
        }

        // seq：本线程 relaxed 读；committed：需看到 C++ 的 release，用 acquire 读
        final long seq = UnsafeAccess.getLong(wb + W_OVERLAY_PUSHED);
        final long committed = UnsafeAccess.getLongVolatile(wb + W_OVERLAY_COMMITTED);
        if (seq - committed >= overlayCap) {
            overlayRejects++;
            return false; // 背压：满，不覆盖
        }

        final long rec = wb + overlayOff + ((seq & (overlayCap - 1L)) << 4);
        UnsafeAccess.putInt(rec, x);
        UnsafeAccess.putInt(rec + 4L, y);
        UnsafeAccess.putInt(rec + 8L, z);
        UnsafeAccess.putInt(rec + 12L, state);

        // 记录写完后 release 发布：overlay_pushed = seq + 1
        UnsafeAccess.putLongVolatile(wb + W_OVERLAY_PUSHED, seq + 1L);
        overlayWrites++;
        return true;
    }

    /** 未提交的覆盖层记录数（pushed - committed）。 */
    public static long pendingOverlay() {
        final long wb = worldBase;
        if (wb == 0L) {
            return 0L;
        }
        return UnsafeAccess.getLongVolatile(wb + W_OVERLAY_PUSHED)
                - UnsafeAccess.getLongVolatile(wb + W_OVERLAY_COMMITTED);
    }

    // ==================================================================
    // 探针专用辅助（生产路径不使用：正常提交由 C++ 在 begin_tick 完成）
    // ==================================================================

    /**
     * 探针专用：把未提交区间 {@code [committed, pushed)} 应用进 blocks 并推进
     * {@code committed}，等价于 C++ 在每个 tick 开始做的提交。
     *
     * <p>存在的理由：探针在 {@code Bootstrap.start} 内、首个 tick 之前同步执行，此时
     * C++ 尚未提交；而覆盖层容量仅 4096，要验证 10000 条写入的读己之写必须先滚动水位。
     *
     * @return 实际应用进 blocks 的记录条数
     */
    public static long probeCommit() {
        final long wb = worldBase;
        if (wb == 0L) {
            return 0L;
        }
        final long pushed = UnsafeAccess.getLongVolatile(wb + W_OVERLAY_PUSHED);
        final long committed = UnsafeAccess.getLongVolatile(wb + W_OVERLAY_COMMITTED);
        if (pushed <= committed) {
            return 0L;
        }
        final long mask = overlayCap - 1L;
        long applied = 0L;
        for (long seq = committed; seq < pushed; seq++) {
            final long rec = wb + overlayOff + ((seq & mask) << 4);
            final int x = UnsafeAccess.getInt(rec);
            final int y = UnsafeAccess.getInt(rec + 4L);
            final int z = UnsafeAccess.getInt(rec + 8L);
            if ((x & ~63) != 0 || (y & ~63) != 0 || (z & ~63) != 0) {
                continue; // 越界记录不应用（与 C++ 侧一致）
            }
            final int index = x | (z << 6) | (y << 12);
            UnsafeAccess.putInt(blocksBase + (((long) index) << 2), UnsafeAccess.getInt(rec + 12L));
            applied++;
        }
        UnsafeAccess.putLongVolatile(wb + W_OVERLAY_COMMITTED, pushed);
        return applied;
    }

    /**
     * 探针专用：把 blocks 复位为初始生成模式并清零覆盖层水位，使世界恢复干净状态，
     * 避免探针的写入影响宿主/后续验收对初始方块模式的扫描。
     */
    public static void probeResetInitial() {
        final long wb = worldBase;
        if (wb == 0L) {
            return;
        }
        final long bb = blocksBase;
        for (int i = 0; i < BLOCK_COUNT; i++) {
            UnsafeAccess.putInt(bb + (((long) i) << 2), i & 0x3FFFF);
        }
        UnsafeAccess.putLongVolatile(wb + W_OVERLAY_PUSHED, 0L);
        UnsafeAccess.putLongVolatile(wb + W_OVERLAY_COMMITTED, 0L);
    }
}
