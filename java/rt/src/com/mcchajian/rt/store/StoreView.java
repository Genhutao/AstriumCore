package com.mcchajian.rt.store;

import com.mcchajian.rt.BlockRegistry;
import com.mcchajian.rt.NativeBridge;
import com.mcchajian.rt.ShmLayout;
import com.mcchajian.rt.UnsafeAccess;

import java.nio.ByteOrder;
import org.bukkit.Material;

/**
 * Store 视图（v1 整块镜像 / v2 段指针表）Java 侧只读视图。
 *
 * <p>契约：{@code docs/contracts/store-view-v1.md}（v1 镜像）与
 * {@code docs/contracts/store-view-v2.md}（v2 段指针表，冻结）。C++ 侧把
 * {@code mc_chunk_store} 里已装载的区块摊平成 Java 可直读的视图，Java 按固定偏移直读
 * ——<b>全程 0 次 JNI</b>（共享内存 + {@link UnsafeAccess}）。
 *
 * <p>两种形态由头里的 {@code abi} 区分：{@code abi=1} 是整块镜像副本（16 区块 = 3.0 MiB）；
 * {@code abi=2} 是<b>段指针表</b>（零副本，16 区块仅 3,072 B）——每个指针指向 store 内部
 * 8 KB 段，未分配段指针为 0（等价 air）。
 *
 * <p>v1 镜像布局（相对镜像 base，64B 对齐）：
 * <pre>
 *   +0   u64 magic   = 0x4D43535456495A31 ("MCSTVIZ1")
 *   +8   u64 abi     = 1
 *   +16  u64 chunks_x
 *   +24  u64 chunks_z
 *   +32  u64 chunk_table_off = 128
 *   +40  u64 sections_off
 *   +48  u64 bytes   （payload = chunks*24*4096*2）
 *   +56  u64 reserved
 *   +64..127 保留
 *   +128 chunk table：chunks_x*chunks_z × 8B（u32 cx, u32 cz），(cz 外层, cx 内层)
 *   ...  sections：每区块 24 段 × 4096 × u16，段内 local=(ly*16+lz)*16+lx
 * </pre>
 *
 * <p>v2 段指针表布局（{@code abi=2}，magic "MCSTVIPT"，见 store-view-v2 契约）：
 * <pre>
 *   +0   u64 magic   = 0x4D43535456495054 ("MCSTVIPT")
 *   +8   u64 abi     = 2
 *   +16  u64 chunks_x
 *   +24  u64 chunks_z
 *   +32  u64 chunk_table_off = 128
 *   +40  u64 sections_off
 *   +48  u64 bytes   （指针区大小 = chunks*24*8）
 *   +56  u64 reserved
 *   +64..127 保留
 *   +128 chunk table：chunks × 8B（u32 cx, u32 cz），(cz 外层, cx 内层)
 *   ...  sections：chunks × 24 个 u64 段指针（0 = 未分配 = air），
 *        指向 store 内部 8 KB 段；段内 local=(ly*16+lz)*16+lx
 * </pre>
 *
 * <p>段内索引（两种形态一致，必须与 store 一致）：
 * <pre>
 *   ly = y &amp; 15 ; lz = z &amp; 15 ; lx = x &amp; 15
 *   local = (ly*16 + lz)*16 + lx
 *   section = (y + 64) &gt;&gt; 4 ; chunk_index = cz_local*chunks_x + cx_local
 *   v1: addr = sections_off + ((chunk_index*24 + section)*4096 + local)*2
 *   v2: ptr  = u64[sections_off + (chunk_index*24 + section)*8]（0 = air）
 *       addr = ptr + local*2
 * </pre>
 *
 * <p>越界或未装载（区块/段/坐标超出）返回 0（air）。
 *
 * <p>P8a：同一个镜像上补了<b>镜像侧写入</b> {@link #setState}（契约
 * {@code docs/contracts/store-write-v1.md}）——写 u16 段数据，仍 0 次 JNI；只改镜像，
 * 不写回 C++ store（进程退出即丢）。写入后 {@link #getState} 立即可见（读己之写）。
 *
 * <p>P15（{@code docs/C++优先准则与搬运度矩阵.md} §8）：{@link #setState} 在 <b>v2 段指针表</b>
 * 形态下升级为<b>直写快路径</b>——先经 {@link #sectionPtrOf} 取 store 内部段指针，
 * 命中已分配段时用 {@link UnsafeAccess#getShort}/{@link UnsafeAccess#putShort} 直接读写
 * 该 8 KB 段（0 JNI，与 {@link #getState} 完全同一块内存，读己之写天然成立），并把一条
 * <b>写通知</b>追加进 Java→C++ 通知环（{@link NativeBridge#cmdRingReserve()} /
 * {@link NativeBridge#cmdRingPublish}），由 C++ 在 tick 边界 drain 并生成与
 * {@code storeSet} 等价的事件（含前值）。以下情况回退 {@link NativeBridge#storeSet}
 * （保证不丢、由 C++ 分配段并同步提交）：
 * <ul>
 *   <li>段指针为 0（该段尚未分配，等价全 air）；</li>
 *   <li>通知环未挂载（宿主未提供 {@code MCCHAJIAN_CMD_RING}）；</li>
 *   <li>通知环已满（Java 是唯一生产者，{@code tail-head>=capacity}）。</li>
 * </ul>
 *
 * <p><b>A-7 语义保持</b>：事件取消后的回滚<b>不</b>走本快路径（它必须经 C++ 计算/静默写，
 * 见 {@code Bootstrap} 的 {@code storeApplySilent} 分支），本快路径只服务<b>用户写入</b>。
 */
public final class StoreView {

    /** 写被 C++ 覆盖层拒绝的次数（覆盖层满 / 未挂载）。 */
    private static volatile long drops = 0L;

    /** 记录一次被拒绝的写入（供 McBlock 在 storeSet 返回 0 时调用）。 */
    public static void noteDrop() {
        drops++;
    }

    /** 累计被拒绝的写入次数。 */
    public static long drops() {
        return drops;
    }


    private StoreView() {
    }

    /** v1 整块镜像 magic："MCSTVIZ1"。 */
    public static final long MAGIC = 0x4D43535456495A31L;
    /** v2 段指针表 magic："MCSTVIPT"。 */
    public static final long MAGIC_V2 = 0x4D43535456495054L;
    /** abi=1：v1 整块镜像副本。 */
    public static final long ABI_V1 = 1L;
    /** abi=2：v2 段指针表（零副本）。 */
    public static final long ABI_V2 = 2L;
    /** 旧名兼容：v1 abi（既有调用方可能引用）。 */
    public static final long ABI_EXPECTED = ABI_V1;

    // ---- 头字段偏移（相对镜像 base）----
    static final long H_MAGIC         = 0L;
    static final long H_ABI           = 8L;
    static final long H_CHUNKS_X      = 16L;
    static final long H_CHUNKS_Z      = 24L;
    static final long H_CHUNK_TABLE_OFF = 32L;
    static final long H_SECTIONS_OFF  = 40L;
    static final long H_BYTES         = 48L;
    static final long H_RESERVED      = 56L;
    /**
     * R3（P0）：表级代际 epoch 偏移（v2 头保留区 +64）。
     *
     * <p>审查 B1/B2：v2 指针表原无代际，卸载/重建后表里仍是已释放段的旧 VA（悬垂）。
     * C++ 侧任何指针表结构变更都会把该值 +1（release）；读者用
     * {@code do { e1 = epoch; p = ptr; e2 = epoch; } while (e1 != e2 || e1 == 0)}
     * 乐观读，避免把"新指针 + 旧代际"或"旧指针 + 新代际"配对使用。
     * {@code 0} = 旧视图（代际协议未启用），回退旧的直读路径（兼容一版）。
     */
    static final long H_EPOCH         = 64L;
    /**
     * v2 chunk 原点（+56，u64：低 32 = cx0、高 32 = cz0）。
     *
     * <p>审查 B6/Q5：旧 Java 代码<b>忽略 chunk table、硬假设 origin=(0,0)</b>（还直接
     * 拒绝 x&lt;0/z&lt;0），非 (0,0) 起始或负坐标视图必然错格。R3 起从头部读 origin，
     * 并用 chunk table 在类初始化时逐项校验（O(chunks)，一次性）。
     */
    static final long H_ORIGIN        = 56L;
    /** 乐观读重试上限（持续结构变更时放弃，返回 air 而不是死循环）。 */
    static final int EPOCH_RETRIES    = 16;

    /** 每区块 24 段（y -64..319）。 */
    static final int SECTIONS = 24;
    /** v2 段指针表条目字节数（u64）。 */
    static final int PTR_ENTRY = 8;
    /** 每段 4096 格（16³）。 */
    static final int BLOCKS_PER_SECTION = 4096;
    /** 世界最小 y（section 0 的底层）。 */
    static final int MIN_Y = -64;
    /** 世界 y 上界（不含）：-64 + 24*16 = 320。 */
    static final int MAX_Y_EXCL = MIN_Y + SECTIONS * 16;
    // The shared memory layout always starts at -64. In a dedicated
    // 1.16 world the four padding sections at each end are inaccessible.
    public static final boolean CLASSIC_HEIGHT = "1".equals(System.getenv("MCCHAJIAN_INTERNAL_WORLD_754"));
    private static final int FIRST_Y = CLASSIC_HEIGHT ? 0 : MIN_Y;
    private static final int LIMIT_Y = CLASSIC_HEIGHT ? 256 : MAX_Y_EXCL;

    /** 镜像是否已挂载（magic/abi 校验通过）。 */
    private static volatile boolean attached = false;

    private static long base = 0L;
    private static long abi = 0L;
    private static long chunksX = 0L;
    private static long chunksZ = 0L;
    private static long chunkTableOff = 0L;
    private static long sectionsBase = 0L;
    private static long bytes = 0L;
    /** R3：v2 表级代际字段地址（0 = 旧视图/未启用 -> 回退直读路径）。 */
    private static long epochAddr = 0L;
    /** R3（B6）：chunk 原点（视图覆盖范围的起始区块坐标，frozen 头 +56）。 */
    private static int originCx = 0;
    private static int originCz = 0;

    /**
     * 读环境变量 {@code MCCHAJIAN_STORE_VIEW}（十进制地址）→ 校验 magic/abi → 解析头。
     *
     * <p>宿主 {@code --store-attach} 会把镜像地址写入该环境变量；为兼容契约 §3 里提到的
     * {@code -Dmcchajian.storeView}，环境变量缺失时回退读同名系统属性。
     *
     * @return {@code true} 已挂载；{@code false} 未提供地址（未挂载，正常回退旧视图）
     * @throws IllegalStateException 地址存在但 magic/abi/头字段非法
     */
    public static synchronized boolean init() {
        attached = false;
        base = 0L;
        abi = 0L;
        chunksX = 0L;
        chunksZ = 0L;
        chunkTableOff = 0L;
        sectionsBase = 0L;
        bytes = 0L;
        epochAddr = 0L;
        originCx = 0;
        originCz = 0;

        String v = System.getenv("MCCHAJIAN_STORE_VIEW");
        if (v == null || v.trim().isEmpty()) {
            v = System.getProperty("mcchajian.storeView");
        }
        if (v == null || v.trim().isEmpty()) {
            return false;
        }

        final long addr;
        try {
            addr = Long.parseUnsignedLong(v.trim());
        } catch (NumberFormatException e) {
            throw new IllegalStateException("MCCHAJIAN_STORE_VIEW 非法地址: " + v, e);
        }
        if (addr == 0L) {
            return false;
        }

        final long magic = UnsafeAccess.getLong(addr + H_MAGIC);
        if (magic != MAGIC && magic != MAGIC_V2) {
            throw new IllegalStateException(String.format(
                    "store view magic=0x%016x expected 0x%016x/0x%016x (base=0x%x)",
                    magic, MAGIC, MAGIC_V2, addr));
        }
        final long hv = UnsafeAccess.getLong(addr + H_ABI);
        if (hv != ABI_V1 && hv != ABI_V2) {
            throw new IllegalStateException(String.format(
                    "store view abi=%d expected %d or %d (base=0x%x)",
                    hv, ABI_V1, ABI_V2, addr));
        }

        final long cx = UnsafeAccess.getLong(addr + H_CHUNKS_X);
        final long cz = UnsafeAccess.getLong(addr + H_CHUNKS_Z);
        final long toff = UnsafeAccess.getLong(addr + H_CHUNK_TABLE_OFF);
        final long soff = UnsafeAccess.getLong(addr + H_SECTIONS_OFF);
        final long hbytes = UnsafeAccess.getLong(addr + H_BYTES);
        if (cx <= 0L || cz <= 0L) {
            throw new IllegalStateException("store view chunks invalid: chunks_x=" + cx + " chunks_z=" + cz);
        }
        if (toff <= 0L || soff <= 0L || hbytes <= 0L) {
            throw new IllegalStateException(String.format(
                    "store view header invalid: chunk_table_off=%d sections_off=%d bytes=%d",
                    toff, soff, hbytes));
        }
        final long expectBytes = (hv == ABI_V2)
                ? cx * cz * (long) SECTIONS * PTR_ENTRY
                : cx * cz * (long) SECTIONS * BLOCKS_PER_SECTION * 2L;
        if (hbytes != expectBytes) {
            throw new IllegalStateException(String.format(
                    "store view bytes=%d expected %d (abi=%d chunks_x=%d chunks_z=%d)",
                    hbytes, expectBytes, hv, cx, cz));
        }

        base = addr;
        abi = hv;
        chunksX = cx;
        chunksZ = cz;
        chunkTableOff = toff;
        sectionsBase = addr + soff;
        bytes = hbytes;
        // R3（B6/Q5）：从头部读 chunk 原点（+56；v1 该字段恒 0），不再硬假设 origin=(0,0)。
        final long origin = UnsafeAccess.getLong(addr + H_ORIGIN);
        originCx = (int) (origin & 0xFFFFFFFFL);
        originCz = (int) (origin >>> 32);
        // 用 chunk table（cz 外层, cx 内层）逐项交叉校验 origin：非零 origin / 负坐标的
        // 视图也必须与表一致；表损坏/错位 -> 启动即失败（绝不静默错格）。
        validateChunkTable(addr, toff, cx, cz);
        if (hv == ABI_V2) {
            // R3（P0）：v2 代际字段（+64）。0 = 旧视图（未启用代际协议）-> 回退旧直读路径。
            final long epoch = UnsafeAccess.getLong(addr + H_EPOCH);
            epochAddr = (epoch != 0L) ? (addr + H_EPOCH) : 0L;
            // R3（P1/B7）：用 MCLAYOUT 清单校验视图范围（单一真源，不再硬编码）。
            // 清单缺失 = 未挂载/宿主未发布 -> ShmLayout.ready()=false，跳过（旧硬编码 fallback）。
            final long viewTotal = soff + hbytes; // 头 128 + chunk table + 指针区
            ShmLayout.requireView(addr, viewTotal, cx * cz);
        }
        attached = true;
        // P15：挂载 Java→C++ 通知环（环境变量缺失 = 未启用，写路径保持 JNI 慢路径）。
        // 地址存在但头非法时 initCmdRing 会抛 IllegalStateException（不静默降级）。
        NativeBridge.initCmdRing();
        return true;
    }

    /** 镜像是否已挂载。 */
    public static boolean isAttached() {
        return attached;
    }

    /** 已装载区块数 = chunks_x * chunks_z。 */
    public static long chunks() {
        return chunksX * chunksZ;
    }

    /** 每轴区块数（诊断用）。 */
    public static long chunksX() {
        return chunksX;
    }

    /** 每轴区块数（诊断用）。 */
    public static long chunksZ() {
        return chunksZ;
    }

    /**
     * 视图 abi（1 = 整块镜像；2 = 段指针表）。未挂载返回 0。
     */
    public static long abi() {
        return abi;
    }

    /**
     * 头里登记的 payload 字节数。未挂载返回 0。
     *
     * <p>abi=1 为镜像区大小（chunks*24*4096*2）；abi=2 为<b>指针区</b>大小
     * （chunks*24*8，16 区块即 3,072 B）。
     */
    public static long bytes() {
        return bytes;
    }

    /** 镜像 base（诊断用；未挂载返回 0）。 */
    public static long base() {
        return base;
    }

    /** chunk table 偏移（诊断用）。 */
    public static long chunkTableOff() {
        return chunkTableOff;
    }

    /**
     * R3（B6）：用 chunk table 逐项交叉校验 origin（类初始化时一次性；O(chunks)）。
     *
     * <p>表项 i = {{u32 cx, u32 cz}}（cz 外层、cx 内层），必须等于
     * {@code (originCx + i % chunks_x, originCz + i / chunks_x)}。这样"读 origin 后
     * 不扫表"的 O(1) 热路径仍能证明与冻结契约的 chunk table 完全一致。
     */
    private static void validateChunkTable(final long addr, final long tableOff,
                                           final long nx, final long nz) {
        final long count = nx * nz;
        for (long i = 0; i < count; i++) {
            final long rec = addr + tableOff + i * 8L;
            final int cx = (int) (UnsafeAccess.getLong(rec) & 0xFFFFFFFFL);
            final int cz = (int) (UnsafeAccess.getLong(rec + 4L) & 0xFFFFFFFFL);
            final int expectCx = originCx + (int) (i % nx);
            final int expectCz = originCz + (int) (i / nx);
            if (cx != expectCx || cz != expectCz) {
                throw new IllegalStateException(String.format(
                        "store view chunk table[%d]=(%d,%d) 与 origin=(%d,%d) 推导 (%d,%d) 不一致",
                        i, cx, cz, originCx, originCz, expectCx, expectCz));
            }
        }
    }

    /**
     * v1（abi=1）：把世界坐标折算为镜像里该格 u16 的绝对地址（0 JNI）。
     *
     * <p>abi=1 下 {@link #getState} 与 {@link #setState} 共用同一折算，保证读写落在同一格上。
     * R3（B6）起左右坐标都按头部 origin 折算 —— 不再拒绝 x&lt;0/z&lt;0，也不再硬假设
     * origin=(0,0)。
     *
     * @return 绝对地址；越界/未装载返回 {@code -1}（不是合法地址）
     */
    private static long addressOf(final int x, final int y, final int z) {
        if (!attached) {
            return -1L;
        }
        if (y < FIRST_Y || y >= LIMIT_Y) {
            return -1L;
        }
        final long cxl = (long) (x >> 4) - (long) originCx;
        final long czl = (long) (z >> 4) - (long) originCz;
        if (cxl < 0L || czl < 0L || cxl >= chunksX || czl >= chunksZ) {
            return -1L;
        }

        final int section = (y - MIN_Y) >>> 4; // == (y+64)>>4
        final int ly = y & 15;
        final int lz = z & 15;
        final int lx = x & 15;

        final long chunkIndex = czl * chunksX + cxl;
        final long local = (long) ((ly * 16 + lz) * 16 + lx);
        return sectionsBase
                + ((chunkIndex * SECTIONS + section) * BLOCKS_PER_SECTION + local) * 2L;
    }

    /**
     * v2（abi=2）：取该格所在 store 段的 u64 指针（0 = 未分配 = air）。
     *
     * <p>指针槽 = {@code sections_off + (chunkIndex*24 + section)*8}；指针本身由 C++ 侧
     * 填 store 内部 8 KB 段的地址（同进程，Java 可直接按绝对地址读写）。
     *
     * @return 段首绝对地址；越界/未装载/该段未分配返回 {@code 0}
     */
    private static long sectionPtrOf(final int x, final int y, final int z) {
        final long slot = slotOf(x, y, z);
        return (slot == 0L) ? 0L : UnsafeAccess.getLong(slot);
    }

    /**
     * v2：该格所在指针槽的绝对地址（越界 / 未挂载 / 非 v2 返回 {@code 0}）。
     *
     * <p>R3：把"槽地址计算"与"槽值读取"拆开，读者才能在两次 epoch 读之间复用同一个
     * 槽地址做乐观读（见 {@link #getState}）。
     */
    private static long slotOf(final int x, final int y, final int z) {
        if (!attached || abi != ABI_V2) {
            return 0L;
        }
        if (y < FIRST_Y || y >= LIMIT_Y) {
            return 0L;
        }
        final long cxl = (long) (x >> 4) - (long) originCx;
        final long czl = (long) (z >> 4) - (long) originCz;
        if (cxl < 0L || czl < 0L || cxl >= chunksX || czl >= chunksZ) {
            return 0L;
        }

        final int section = (y - MIN_Y) >>> 4; // == (y+64)>>4
        final long chunkIndex = czl * chunksX + cxl;
        return sectionsBase + (chunkIndex * SECTIONS + section) * (long) PTR_ENTRY;
    }

    /**
     * 段内字节偏移：{@code local=(ly*16+lz)*16+lx}，每格 u16。
     *
     * <p>段内布局 v1/v2 与 store 一致，两种形态共用。
     */
    private static long localByteOffset(final int x, final int y, final int z) {
        final int ly = y & 15;
        final int lz = z & 15;
        final int lx = x & 15;
        return (long) ((ly * 16 + lz) * 16 + lx) * 2L;
    }

    /**
     * 读一格方块 state（世界坐标）。命中共享视图时 0 JNI，视图外查询权威存储。
     *
     * <p>abi=1 直接读镜像；abi=2 先读段指针表（0 = 未分配 → air），再读 store 段内 u16。
     *
     * @param x 世界 x（≥0，区块起点为 0）
     * @param y 世界 y（[-64, 320)）
     * @param z 世界 z（≥0，区块起点为 0）
     * @return u16 state；越界或未装载为 0
     */
    public static int getState(final int x, final int y, final int z) {
        if (abi == ABI_V2) {
            return getStateV2(x, y, z);
        }
        final long addr = addressOf(x, y, z);
        if (addr < 0L) {
            return getStateOutsideView(x, y, z);
        }
        return UnsafeAccess.getShort(addr) & 0xFFFF;
    }

    /**
     * v2 读：表级 epoch 乐观读（R3，P0）。
     *
     * <p>协议（与 C++ 侧一致）：
     * <pre>
     *   do { e1 = epoch; p = ptr; e2 = epoch; } while (e1 != e2 || e1 == 0);
     * </pre>
     * C++ 写者顺序：先发布新指针（release）再 epoch++（release）；失效则是先清槽再
     * epoch++。因此"e1 == e2 且 p != 0"时 p 是有效段地址（段在 retire 宽限期前绝不
     * free）。持续结构变更（重试耗尽）返回 air，绝不返回撕裂值。
     *
     * <p>{@code epochAddr == 0} = 旧视图（代际协议未启用）：回退旧的直读路径（保留一版）。
     */
    private static int getStateOutsideView(final int x, final int y, final int z) {
        return attached && y >= FIRST_Y && y < LIMIT_Y ? NativeBridge.storeGet(x, y, z) : 0;
    }

    private static int getStateV2(final int x, final int y, final int z) {
        final long slot = slotOf(x, y, z);
        if (slot == 0L) {
            return getStateOutsideView(x, y, z);
        }
        final long off = localByteOffset(x, y, z);
        if (epochAddr == 0L) {
            final long ptr = UnsafeAccess.getLong(slot);
            return (ptr == 0L) ? 0 : (UnsafeAccess.getShort(ptr + off) & 0xFFFF);
        }
        for (int attempt = 0; attempt < EPOCH_RETRIES; attempt++) {
            final long e1 = UnsafeAccess.getLong(epochAddr);
            final long ptr = UnsafeAccess.getLong(slot);
            final long e2 = UnsafeAccess.getLong(epochAddr);
            if (e1 != e2) {
                continue; // 读窗口里发生结构变更 -> 重试
            }
            if (ptr == 0L) {
                return 0; // air
            }
            return UnsafeAccess.getShort(ptr + off) & 0xFFFF;
        }
        return 0; // 重试耗尽：放弃本轮（air），绝不返回可能撕裂的指针值
    }

    /**
     * 写一格方块 state（世界坐标，稳态 0 JNI）。越界/未装载返回 {@code 0}。
     *
     * <p>abi=1（契约 {@code docs/contracts/store-write-v1.md} §2）：只改独立镜像副本，
     * 不写回 C++ store；abi=2（契约 {@code docs/contracts/store-view-v2.md} §3）：
     * <b>P15 直写快路径</b>——命中已分配段时直接写 store 内部 8 KB 段内存（与
     * {@link #getState} 同一块内存，读己之写天然成立）并把写通知追加进 Java→C++ 通知环
     * （0 次 JNI）；段未分配 / 通知环未挂载 / 环满时回退 {@link NativeBridge#storeSet}
     * （由 C++ 分配段并同步提交，保证事件不丢）。
     *
     * <p>返回值：{@code 1} = 已接受（直写或回退 JNI 成功）；{@code 0} = 未挂载 / 越界 /
     * C++ 拒绝（覆盖层满等）。未挂载（attached=false）恒返回 {@code 0}（保留旧语义）。
     *
     * @param x     世界 x（≥0，区块起点为 0）
     * @param y     世界 y（[-64, 320)）
     * @param z     世界 z（≥0，区块起点为 0）
     * @param state u16 方块 state（高 16 位被丢弃）
     * @return {@code 1} 已写入/已入队；{@code 0} 未挂载或越界/被拒绝
     */
    public static int setState(final int x, final int y, final int z, final int state) {
        if (CLASSIC_HEIGHT && (y < FIRST_Y || y >= LIMIT_Y)) return 0;
        if (abi == ABI_V2) {
            return setStateV2(x, y, z, state);
        }
        final long addr = addressOf(x, y, z);
        if (addr < 0L) {
            return 0;
        }
        UnsafeAccess.putShort(addr, (short) (state & 0xFFFF));
        return 1;
    }

    /**
     * v2 写：表级 epoch 乐观读 + 直写快路径（0 JNI，R3 后同协议）。
     *
     * <p>读窗口内（两次 epoch 读之间）取段指针；写后再验一次代际——若窗口内发生
     * 结构变更（段被 retire / 视图重建），本次写落在已退役段上，直接重试（不发布
     * 通知，环的 tail 未推进，不会产生重复记录）。重试耗尽或段未分配/环满时回退
     * JNI 权威路径，保证"写与事件都不丢"。
     */
    private static final boolean LITTLE_ENDIAN = ByteOrder.nativeOrder() == ByteOrder.LITTLE_ENDIAN;

    // Lazy so the standalone v1 view still works without native registries.
    // Compute once per block type, including all of its property variants.
    // Ordinary writes still use one registry read and no JNI transition.
    private static final class Synchronous {
        static final boolean[] BLOCKS = classify();

        private static boolean[] classify() {
            boolean[] result = new boolean[BlockRegistry.BLOCK_COUNT];
            for (int i = 0; i < result.length; ++i) {
                Material material = BlockRegistry.materialOf(i);
                String name = material.name();
                result[i] = switch (material) {
                    case CHEST, TRAPPED_CHEST, BARREL, HOPPER, DISPENSER, DROPPER, BREWING_STAND,
                            FURNACE, BLAST_FURNACE, SMOKER, SHULKER_BOX, BEACON, END_GATEWAY, SPAWNER -> true;
                    default -> name.endsWith("_SHULKER_BOX") ||
                            name.endsWith("_SIGN") && !name.endsWith("_HANGING_SIGN");
                };
            }
            return result;
        }
    }

    private static boolean synchronous(final int state) {
        return Synchronous.BLOCKS[BlockRegistry.blockOfState(state)];
    }

    private static int setStateV2(final int x, final int y, final int z, final int state) {
        if ((state & ~0xFFFF) != 0 || synchronous(state)) {
            NativeBridge.noteCmdFallback();
            return NativeBridge.storeSet(x, y, z, state);
        }
        final long slot = slotOf(x, y, z);
        if (slot == 0L) {
            // 越界 / 未装载：与旧语义一致地交给 C++ 判定（返回 0）。
            NativeBridge.noteCmdFallback();
            return NativeBridge.storeSet(x, y, z, state);
        }
        final long off = localByteOffset(x, y, z);
        if (epochAddr == 0L) {
            // 旧视图（无代际协议）：保留旧的直读路径。
            final long ptr = UnsafeAccess.getLong(slot);
            if (ptr == 0L) {
                NativeBridge.noteCmdFallback();
                return NativeBridge.storeSet(x, y, z, state);
            }
            return fastPathWrite(ptr, off, x, y, z, state);
        }
        for (int attempt = 0; attempt < EPOCH_RETRIES; attempt++) {
            final long e1 = UnsafeAccess.getLong(epochAddr);
            final long ptr = UnsafeAccess.getLong(slot);
            final long e2 = UnsafeAccess.getLong(epochAddr);
            if (e1 != e2) {
                continue; // 读窗口里发生结构变更 -> 重试
            }
            if (ptr == 0L) {
                // 该段尚未分配（全 air）：交给 C++ 分配段并同步提交。
                NativeBridge.noteCmdFallback();
                return NativeBridge.storeSet(x, y, z, state);
            }
            final long tail = NativeBridge.cmdRingReserve();
            if (tail < 0L) {
                // 通知环未挂载 / 环满：直写会绕过 C++（丢事件/丢标脏），必须走 JNI 权威路径。
                NativeBridge.noteCmdFallback();
                return NativeBridge.storeSet(x, y, z, state);
            }
            final int old = compareAndWriteOrdinary(ptr + off, state);
            if (old == -1) {
                NativeBridge.noteCmdFallback();
                return NativeBridge.storeSet(x, y, z, state);
            }
            if (old == -2) continue;
            // 写后复验：窗口内若发生结构变更，本次写落在已退役/迁移的段上 -> 重试。
            if (UnsafeAccess.getLong(epochAddr) != e1) {
                continue;
            }
            NativeBridge.cmdRingPublish(tail, x, y, z, state, old);
            return 1; // 读己之写：getState 读的就是刚写的同一块段内存
        }
        NativeBridge.noteCmdFallback();
        return NativeBridge.storeSet(x, y, z, state);
    }

    /** 直写快路径（已取到有效段指针与段内偏移）：读旧值 -> 写 u16 -> 发布通知。 */
    private static int fastPathWrite(final long ptr, final long off,
                                     final int x, final int y, final int z, final int state) {
        final long tail = NativeBridge.cmdRingReserve();
        if (tail < 0L) {
            NativeBridge.noteCmdFallback();
            return NativeBridge.storeSet(x, y, z, state);
        }
        final int old = compareAndWriteOrdinary(ptr + off, state);
        if (old < 0) {
            NativeBridge.noteCmdFallback();
            return NativeBridge.storeSet(x, y, z, state);
        }
        NativeBridge.cmdRingPublish(tail, x, y, z, state, old);
        return 1;
    }

    /** -1 routes the tile and its state through one synchronous write. -2 requests a retry. */
    private static int compareAndWriteOrdinary(final long address, final int state) {
        // Segment bases are aligned. The containing 32-bit word stays within the
        // segment even for its last cell. CAS preserves the adjacent block state.
        final long wordAddress = address & ~3L;
        final int half = (int) (address & 2L);
        final int shift = (LITTLE_ENDIAN ? half : 2 - half) * 8;
        final int word = UnsafeAccess.getInt(wordAddress);
        final int old = (word >>> shift) & 0xFFFF;
        // The requested ordinary state is already present. Keep the notification
        // semantics and avoid a physical write that could replace a newer block.
        if (old == state) return old;
        if (synchronous(old)) return -1;
        final int updated = (word & ~(0xFFFF << shift)) | (state << shift);
        return UnsafeAccess.compareAndSwapInt(wordAddress, word, updated) ? old : -2;
    }
}
