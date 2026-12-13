package com.mcchajian.rt;

/**
 * 共享内存布局清单（{@code MCLAYOUT}）Java 消费者 —— R3（P1，修审查 B7 / Q5）。
 *
 * <p>背景：C++ 侧 {@code native/src/bridge/layout.cpp} 早已实现一份进程内清单
 * （magic {@code 0x4D434C41594F5554} = "MCLAYOUT"，abi=1），宿主在 JVM 创建前把清单
 * 基址写进环境变量 {@code MCCHAJIAN_LAYOUT}（十进制地址），但 Java 侧此前**零消费者**
 * ——清单只是只写诊断物，Java 布局常量仍各自硬编码（审查实测 7 处）。
 *
 * <p>本类把清单变成 Java 的运行期真源：
 * <ul>
 *   <li>{@link #base(int)} / {@link #bytes(int)} / {@link #capacity(int)}：按 kind 读区域描述；</li>
 *   <li>{@link #ready()}：清单是否可用（环境变量缺失 = 未挂载，正常回退旧硬编码）；</li>
 *   <li><b>类初始化 fail-fast</b>：环境变量存在但 magic/abi 不符、area_count 非法、
 *       任一区 bytes/capacity 为 0、kind 重复/越界、total_bytes 与地址区间并不一致、
 *       或 bytes 与该 kind 的容量指纹不一致 → 抛 {@link IllegalStateException}。</li>
 * </ul>
 *
 * <p>清单内存布局（与 {@code layout.h} 的 {@code mc_layout_manifest} 逐字节一致，全 u64，
 * 小端）：
 * <pre>
 *   +0  u64 magic       = 0x4D434C41594F5554
 *   +8  u64 abi         = 1
 *   +16 u64 total_bytes
 *   +24 u64 area_count  (<= 64)
 *   +32 area[0] … area[63]：每项 4 × u64 = { kind, base, bytes, capacity }
 * </pre>
 *
 * <p>线程安全：类初始化后只读；{@link IllegalArgumentException} 不会出现（kind 越界返回 0）。
 */
public final class ShmLayout {

    /** 区域种类（与 C++ {@code layout.h} 的 {@code MC_LA_*} 一致）。 */
    public static final int BRIDGE       = 1;
    public static final int WORLD        = 2;
    public static final int VIEW         = 3;
    public static final int CMDRING      = 4;
    public static final int EVENTRING    = 5;
    public static final int ENTITY       = 6;
    public static final int REGTABLE     = 7;
    public static final int DEFAULTSTATE = 8;

    private static final long MAGIC          = 0x4D434C41594F5554L;
    private static final long ABI            = 1L;
    private static final int  MAX_AREAS      = 64;
    private static final long MANIFEST_BYTES = 32L + (long) MAX_AREAS * 32L; // 2080 B

    /** 清单中 kind 的最大编号（= 数组长度 - 1）。 */
    private static final int KIND_MAX = 8;

    /** 环境变量名（Java 侧消费 MCLAYOUT 的唯一入口）。 */
    private static final String ENV_LAYOUT = "MCCHAJIAN_LAYOUT";
    /** 系统属性回退（与 StoreView 的 {@code -Dmcchajian.storeView} 同风格，便于自测）。 */
    private static final String PROP_LAYOUT = "mcchajian.layout";

    private static boolean ready = false;
    private static long manifestAddr = 0L;
    private static int  areaCount = 0;
    private static long totalBytes = 0L;
    private static final boolean[] present = new boolean[KIND_MAX + 1];
    private static final long[] baseByKind     = new long[KIND_MAX + 1];
    private static final long[] bytesByKind    = new long[KIND_MAX + 1];
    private static final long[] capacityByKind = new long[KIND_MAX + 1];

    static {
        String raw = System.getenv(ENV_LAYOUT);
        if (raw == null || raw.trim().isEmpty()) {
            raw = System.getProperty(PROP_LAYOUT);
        }
        if (raw == null || raw.trim().isEmpty()) {
            ready = false; // 未挂载：保留旧硬编码 fallback 一版（不抛异常）
        } else {
            final long addr;
            try {
                addr = Long.parseUnsignedLong(raw.trim());
            } catch (NumberFormatException e) {
                throw new IllegalStateException(
                        ENV_LAYOUT + " 非法地址: " + raw, e);
            }
            // 地址存在即必须通过全部布局校验（fail-fast，绝不静默错读）。
            validateAndLoad(addr);
            manifestAddr = addr;
            ready = true;
        }
    }

    private ShmLayout() {
    }

    // ------------------------------------------------------------------ 公共查询

    /** 清单是否可用（环境变量存在且校验通过）。 */
    public static boolean ready() {
        return ready;
    }

    /** 清单基址（进程 VA；未挂载返回 0）。 */
    public static long manifestAddress() {
        return manifestAddr;
    }

    /** 已登记区域数（未挂载返回 0）。 */
    public static int areaCount() {
        return areaCount;
    }

    /** 所有区域地址区间并集字节数（与 C++ {@code total_bytes} 校验一致）。 */
    public static long totalBytes() {
        return totalBytes;
    }

    /** 该 kind 是否已登记。 */
    public static boolean present(final int kind) {
        return kind >= 1 && kind <= KIND_MAX && present[kind];
    }

    /** 区域基址（进程 VA）；未挂载 / 未登记返回 0。 */
    public static long base(final int kind) {
        return present(kind) ? baseByKind[kind] : 0L;
    }

    /** 区域字节数；未挂载 / 未登记返回 0。 */
    public static long bytes(final int kind) {
        return present(kind) ? bytesByKind[kind] : 0L;
    }

    /** 区域容量（语义随 kind）；未挂载 / 未登记返回 0。 */
    public static long capacity(final int kind) {
        return present(kind) ? capacityByKind[kind] : 0L;
    }

    /**
     * 容量读取：清单可用且该 kind 已登记时返回清单值，否则回退 {@code fallback}。
     *
     * <p>用于生成物（如 {@code BlockRegistry}）把"运行期容量"从清单读取、同时保留
     * 一版旧硬编码 fallback：清单缺失（例如非宿主嵌入场景）时可判定地降级。
     */
    public static int capacityOr(final int kind, final int fallback) {
        if (ready && present(kind)) {
            final long cap = capacityByKind[kind];
            if (cap > 0L && cap <= Integer.MAX_VALUE) {
                return (int) cap;
            }
        }
        return fallback;
    }

    // --------------------------------------------------------- 生成物运行期校验

    /**
     * 校验清单中该 kind 的容量与生成期数据源一致（清单缺失时**不校验**，走 fallback）。
     *
     * @throws IllegalStateException 清单可用但该区缺失 / 容量不符
     */
    public static void requireCapacity(final int kind, final long expected, final String what) {
        if (!ready) {
            return; // fallback 模式：由调用方的旧硬编码兜底
        }
        if (!present(kind)) {
            throw new IllegalStateException("MCLAYOUT 缺少区域 " + kindName(kind)
                    + "（" + what + "）：期望 capacity=" + expected);
        }
        final long got = capacityByKind[kind];
        if (got != expected) {
            throw new IllegalStateException("MCLAYOUT 容量与运行期数据源不一致："
                    + kindName(kind) + "（" + what + "）capacity=" + got
                    + " 期望 " + expected + "（清单可能被篡改或版本漂移）");
        }
    }

    /** 校验 u16 表区域 bytes 恰为 {@code count * 2}（清单缺失时跳过）。 */
    public static void requireU16TableBytes(final int kind, final long count) {
        if (!ready) {
            return;
        }
        if (!present(kind)) {
            throw new IllegalStateException("MCLAYOUT 缺少区域 " + kindName(kind));
        }
        final long expect = count * 2L;
        final long got = bytesByKind[kind];
        if (got != expect) {
            throw new IllegalStateException("MCLAYOUT 区域 " + kindName(kind)
                    + " bytes=" + got + " 期望 " + expect + "（容量/字节数指纹不符）");
        }
    }

    /**
     * 校验 v2 段指针表视图区域（StoreView 用；清单缺失时跳过）。
     *
     * @param viewBase  视图实际基址（{@code MCCHAJIAN_STORE_VIEW}）
     * @param viewBytes 由视图头计算的总字节数（头 128 + chunk table + 指针区）
     * @param chunks    chunks_x * chunks_z
     */
    public static void requireView(final long viewBase, final long viewBytes, final long chunks) {
        if (!ready) {
            return;
        }
        if (!present(VIEW)) {
            throw new IllegalStateException(
                    "MCLAYOUT 缺少 VIEW 区域：store 视图已挂载但清单未登记（宿主注册顺序错误）");
        }
        if (baseByKind[VIEW] != viewBase) {
            throw new IllegalStateException(String.format(
                    "MCLAYOUT VIEW base=0x%x 与 MCCHAJIAN_STORE_VIEW=0x%x 不一致（双真源漂移）",
                    baseByKind[VIEW], viewBase));
        }
        if (capacityByKind[VIEW] != chunks) {
            throw new IllegalStateException("MCLAYOUT VIEW capacity=" + capacityByKind[VIEW]
                    + " 期望 chunks=" + chunks);
        }
        if (bytesByKind[VIEW] != viewBytes) {
            throw new IllegalStateException("MCLAYOUT VIEW bytes=" + bytesByKind[VIEW]
                    + " 期望 " + viewBytes + "（视图头与清单不一致）");
        }
    }

    /** 诊断：一行摘要（未挂载返回原因）。 */
    public static String describe() {
        if (!ready) {
            return "MCLAYOUT unavailable (env " + ENV_LAYOUT + " missing)";
        }
        final StringBuilder sb = new StringBuilder(256);
        sb.append(String.format("MCLAYOUT areas=%d total_bytes=%d", areaCount, totalBytes));
        for (int kind = 1; kind <= KIND_MAX; kind++) {
            if (!present[kind]) {
                continue;
            }
            sb.append(String.format(" %s{base=0x%x bytes=%d capacity=%d}",
                    kindName(kind), baseByKind[kind], bytesByKind[kind], capacityByKind[kind]));
        }
        return sb.toString();
    }

    // ------------------------------------------------------------------ 校验实现

    private static void validateAndLoad(final long addr) {
        if (addr == 0L) {
            throw new IllegalStateException(ENV_LAYOUT + " 地址为 0");
        }
        // 先做一次最小读取探针：地址不可读会由 Unsafe 抛异常，转为清晰的 fail-fast。
        final long magic;
        final long abi;
        try {
            magic = UnsafeAccess.getLong(addr);
            abi = UnsafeAccess.getLong(addr + 8L);
        } catch (Throwable t) {
            throw new IllegalStateException(
                    String.format("MCLAYOUT 地址 0x%x 不可读（清单已释放？）", addr), t);
        }
        if (magic != MAGIC) {
            throw new IllegalStateException(String.format(
                    "MCLAYOUT magic=0x%016x 期望 0x%016x (addr=0x%x)", magic, MAGIC, addr));
        }
        if (abi != ABI) {
            throw new IllegalStateException(String.format(
                    "MCLAYOUT abi=%d 期望 %d (addr=0x%x)", abi, ABI, addr));
        }
        final long declaredTotal = UnsafeAccess.getLong(addr + 16L);
        final long count = UnsafeAccess.getLong(addr + 24L);
        if (count <= 0L || count > MAX_AREAS) {
            throw new IllegalStateException("MCLAYOUT area_count=" + count
                    + " 非法（期望 1.." + MAX_AREAS + "）");
        }
        // 清单结构体必须完整落在可读范围内：先按 2080 B 读最后一项的 capacity 做探针。
        final long used = 32L + count * 32L;
        if (used > MANIFEST_BYTES) {
            throw new IllegalStateException("MCLAYOUT area_count=" + count + " 越界结构体");
        }

        final long[] ivBegin = new long[(int) count];
        final long[] ivEnd = new long[(int) count];
        int n = 0;
        for (int i = 0; i < (int) count; i++) {
            final long off = addr + 32L + (long) i * 32L;
            final long kind = UnsafeAccess.getLong(off);
            final long base = UnsafeAccess.getLong(off + 8L);
            final long bytes = UnsafeAccess.getLong(off + 16L);
            final long capacity = UnsafeAccess.getLong(off + 24L);
            if (kind < 1L || kind > KIND_MAX) {
                throw new IllegalStateException("MCLAYOUT area[" + i + "] kind=" + kind + " 越界");
            }
            final int k = (int) kind;
            if (present[k]) {
                throw new IllegalStateException("MCLAYOUT kind=" + k + "（" + kindName(k)
                        + "）重复登记（清单损坏）");
            }
            if (base == 0L) {
                throw new IllegalStateException("MCLAYOUT 区域 " + kindName(k) + " base=0");
            }
            if (bytes <= 0L) {
                throw new IllegalStateException("MCLAYOUT 区域 " + kindName(k) + " bytes=0");
            }
            if (capacity <= 0L) {
                throw new IllegalStateException("MCLAYOUT 区域 " + kindName(k) + " capacity=0");
            }
            present[k] = true;
            baseByKind[k] = base;
            bytesByKind[k] = bytes;
            capacityByKind[k] = capacity;
            ivBegin[n] = base;
            ivEnd[n] = (base > Long.MAX_VALUE - bytes) ? Long.MAX_VALUE : base + bytes;
            ++n;
        }
        // 地址区间并集必须等于清单 total_bytes（防止 base/bytes 被改动而未被发现）。
        totalBytes = unionBytes(ivBegin, ivEnd, n);
        if (declaredTotal != totalBytes) {
            throw new IllegalStateException("MCLAYOUT total_bytes=" + declaredTotal
                    + " 与区域区间并集 " + totalBytes + " 不一致（清单被篡改/损坏）");
        }
        areaCount = (int) count;
        // 每个 kind 的"容量 ↔ 字节数"指纹（能发现篡改任一区 capacity 而不改 bytes）。
        requireFingerprint(BRIDGE);
        requireFingerprint(WORLD);
        requireFingerprint(VIEW);
        requireFingerprint(CMDRING);
        requireFingerprint(EVENTRING);
        requireFingerprint(ENTITY);
        requireFingerprint(REGTABLE);
        requireFingerprint(DEFAULTSTATE);
    }

    private static void requireFingerprint(final int kind) {
        if (!present[kind]) {
            return;
        }
        final long b = bytesByKind[kind];
        final long c = capacityByKind[kind];
        final long expect;
        switch (kind) {
            case VIEW:
                // 头 128 B + chunk table(cap*8) + 指针区(cap*24*8)
                expect = 128L + c * 200L;
                break;
            case CMDRING:
                // 头 64 B + cap*32 B 记录
                expect = 64L + c * 32L;
                break;
            case EVENTRING:
                expect = c * 32L;
                break;
            case ENTITY:
                expect = c * 48L;
                break;
            case REGTABLE:
            case DEFAULTSTATE:
                expect = c * 2L;
                break;
            case WORLD:
                // world-layout-v1：头 128 + 64³*4 + overlay(cap*16)
                expect = 128L + 64L * 64L * 64L * 4L + c * 16L;
                break;
            case BRIDGE:
            default:
                expect = b; // BRIDGE 的 capacity 是命令环容量，无简单线性关系
                break;
        }
        if (b != expect) {
            throw new IllegalStateException("MCLAYOUT 区域 " + kindName(kind) + " bytes=" + b
                    + " 与其 capacity=" + c + " 的指纹不一致（期望 " + expect
                    + "，清单可能被篡改）");
        }
    }

    private static long unionBytes(final long[] begin, final long[] end, final int n) {
        // 插入排序（n <= 64），再合并区间。
        for (int i = 1; i < n; i++) {
            final long kb = begin[i];
            final long ke = end[i];
            int j = i;
            while (j > 0 && begin[j - 1] > kb) {
                begin[j] = begin[j - 1];
                end[j] = end[j - 1];
                --j;
            }
            begin[j] = kb;
            end[j] = ke;
        }
        long total = 0L;
        if (n == 0) {
            return 0L;
        }
        long curBegin = begin[0];
        long curEnd = end[0];
        for (int i = 1; i < n; i++) {
            if (begin[i] > curEnd) {
                total += curEnd - curBegin;
                curBegin = begin[i];
                curEnd = end[i];
            } else if (end[i] > curEnd) {
                curEnd = end[i];
            }
        }
        total += curEnd - curBegin;
        return total;
    }

    private static String kindName(final int kind) {
        switch (kind) {
            case BRIDGE:       return "BRIDGE(1)";
            case WORLD:        return "WORLD(2)";
            case VIEW:         return "VIEW(3)";
            case CMDRING:      return "CMDRING(4)";
            case EVENTRING:    return "EVENTRING(5)";
            case ENTITY:       return "ENTITY(6)";
            case REGTABLE:     return "REGTABLE(7)";
            case DEFAULTSTATE: return "DEFAULTSTATE(8)";
            default:           return "UNKNOWN(" + kind + ")";
        }
    }
}
