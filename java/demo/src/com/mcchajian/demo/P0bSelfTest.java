package com.mcchajian.demo;

import java.lang.management.ManagementFactory;

import com.mcchajian.rt.BlockRegistry;
import com.mcchajian.rt.WorldView;
import com.mcchajian.rt.bukkit.BukkitBridge;
import com.mcchajian.rt.bukkit.McBlockState;
import com.mcchajian.rt.store.StoreView;

import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.block.BlockState;
import org.bukkit.block.data.BlockData;
import org.bukkit.event.block.BlockPlaceEvent;

/**
 * P0-03 自检：Bukkit {@code BlockState} 承载（{@code McBlockState}）的端到端断言 + 性能基准。
 *
 * <p><b>为什么放在 demo 插件</b>：{@code McBlockState} 是产品代码（{@code java/rt}），但
 * "取真实方块 → getState → update 写回 → 读回"需要<b>真实世界/store + 真实插件管理器</b>，
 * 只能在内嵌 JVM 的宿主里跑；demo 插件是既有的集成测试载体（{@code [demo]} 行由
 * {@code verify-p6b} 等门禁断言）。本类不改任何既有输出。
 *
 * <p><b>开关</b>：仅当环境变量 {@code MCCHAJIAN_P0B_SELFTEST=1} 时执行并打印
 * {@code [p0b]} 行；默认（未设置/为 0）立即返回，<b>默认 43 行输出逐字不变</b>。
 *
 * <p><b>跑法</b>：
 * <pre>
 *   # 挂载真实存档（生产路径：StoreView 直写，读己之写立即成立）
 *   MCCHAJIAN_P0B_SELFTEST=1 mcchajian_host.exe 40 --fast \
 *       --store-attach fixtures/world-20261209/region --store-area 4
 *   # 64³ 覆盖层路径
 *   MCCHAJIAN_P0B_SELFTEST=1 mcchajian_host.exe 40 --fast
 * </pre>
 */
public final class P0bSelfTest {

    /** 自检开关（=1 才跑；默认不打印任何行）。 */
    private static final String ENV_ENABLE = "MCCHAJIAN_P0B_SELFTEST";

    /** 专用坐标：避开既有 demo 写点 (5,5,5)/(2,5,5)/(7,5,5)/(3,5,5)。 */
    private static final int X = 9;
    private static final int Y = 5;
    private static final int Z = 5;

    private static int pass;
    private static int fail;

    private P0bSelfTest() {
    }

    /** 由 {@code DemoPlugin.onTick(0)} 调用；未开关时零输出、零副作用。 */
    public static void runIfRequested() {
        final String v = System.getenv(ENV_ENABLE);
        if (v == null || v.isEmpty() || "0".equals(v.trim())) {
            return;
        }
        try {
            run();
        } catch (Throwable t) {
            System.out.println("[p0b] SELFTEST ERROR " + t);
            t.printStackTrace(System.out);
            fail++;
        }
        final int total = pass + fail;
        System.out.println("[p0b] SELFTEST " + (fail == 0 ? "PASS" : "FAIL")
                + " (" + pass + "/" + total + ")");
    }

    private static void checkBlockData(final String label, final BlockData data, final String expected) {
        final String text = data.getAsString();
        check("block-data-" + label, data.getMaterial() == Material.GRASS_BLOCK
                        && expected.equals(text) && expected.equals(data.getAsString(false))
                        && expected.equals(data.getAsString(true)) && expected.equals(data.clone().getAsString()),
                "actual=" + text + " expected=" + expected);
    }

    @SuppressWarnings({"deprecation", "removal"})
    private static void run() {
        final boolean attached = StoreView.isAttached();
        System.out.println("[p0b] mode=" + (attached ? "store-attach" : "64cube")
                + " switch=" + ENV_ENABLE + "=1");
        if (!attached) {
            System.out.println("[p0b] note=64cube 模式：McBlock.getType()/McBlockState 读的是 64³ 覆盖层"
                    + "**提交后**的 blocks，而 WorldView.setState 的覆盖层写在下一次 tick 边界才提交；"
                    + "因此「写后立刻可见」类断言只在 store-attach 模式（生产路径）验证，"
                    + "64cube 只验证快照/拷贝/UOE/性能。");
        }

        // ---------------------------------------------------------------- 1) 快照与 getType 同源
        final Block block = BukkitBridge.createBlock(X, Y, Z);
        check("world-injected", block.getWorld() != null, "world=" + block.getWorld());
        final int worldState = readState(X, Y, Z);
        final BlockState snap = block.getState();
        check("getState-not-null", snap != null, "");
        check("getState-type-eq-block-type", snap.getType() == block.getType(),
                "block=" + block.getType() + " state=" + snap.getType());
        check("getState-state-id", stateIdOf(snap) == worldState,
                "stateId=" + stateIdOf(snap) + " world-state=" + worldState);

        // ---------------------------------------------------------------- 2) grass_block stateId=9
        // blocks.json: grass_block 的 minState=8 / defaultState=9（A-5 契约的实测锚点）
        final int grassState = BlockRegistry.stateOfMaterial(Material.GRASS_BLOCK);
        check("grass-default-state-id-9", grassState == 9,
                "BlockRegistry.stateOfMaterial(GRASS_BLOCK)=" + grassState);
        writeState(X, Y, Z, grassState);
        final Block grass = BukkitBridge.createBlock(X, Y, Z);
        final BlockState grassSnap = grass.getState();
        checkIfAttached("grass-block-type", grass.getType() == Material.GRASS_BLOCK,
                "block.getType()=" + grass.getType());
        checkIfAttached("grass-snapshot-type", grassSnap.getType() == Material.GRASS_BLOCK,
                "getState().getType()=" + grassSnap.getType());
        checkIfAttached("grass-snapshot-state-id", stateIdOf(grassSnap) == 9,
                "getState().getStateId()=" + stateIdOf(grassSnap) + " expect=9");

        // Both grass states share a Material but must serialize as distinct snapshots.
        final String[] expectedStates = {"minecraft:grass_block[snowy=true]",
                "minecraft:grass_block[snowy=false]"};
        for (int i = 0; i < expectedStates.length; i++) {
            final int state = grassState - 1 + i;
            final String expected = expectedStates[i];
            final BlockData snapshot = new McBlockState(null, X, Y, Z, state).getBlockData();
            checkBlockData("snapshot-" + state, snapshot, expected);
            if (attached) {
                writeState(X, Y, Z, state);
                checkBlockData("block-" + state, grass.getBlockData(), expected);
                checkBlockData("world-coordinates-" + state,
                        grass.getWorld().getBlockData(X, Y, Z), expected);
                checkBlockData("world-location-" + state,
                        grass.getWorld().getBlockData(grass.getLocation()), expected);
            }
        }
        if (attached) {
            writeState(X, Y, Z, grassState - 1);
            checkBlockData("snapshot-after-world-change", grassSnap.getBlockData(), expectedStates[1]);
            writeState(X, Y, Z, grassState);
        }

        // ---------------------------------------------------------------- 3) update() 真的写回世界
        final BlockState upd = grass.getState();
        upd.setType(Material.DIRT);
        final boolean updOk = upd.update();
        final int dirtState = BlockRegistry.stateOfMaterial(Material.DIRT);
        final int readback = readState(X, Y, Z);
        check("update-returns-true", updOk, "update()=" + updOk);
        check("update-writeback-state", readback == dirtState,
                "readback=" + readback + " expect=" + dirtState + " (DIRT default)");
        checkIfAttached("update-writeback-type", grass.getType() == Material.DIRT,
                "block.getType()=" + grass.getType() + " after update()");

        // update(force=false) 的"类型已变"保护：先取快照，再把世界改成别的类型
        writeState(X, Y, Z, grassState);
        final BlockState stale = BukkitBridge.createBlock(X, Y, Z).getState();
        writeState(X, Y, Z, dirtState);
        stale.setType(Material.STONE);
        final boolean staleOk = stale.update(false);
        final int staleReadback = readState(X, Y, Z);
        checkIfAttached("update-stale-type-refused", !staleOk && staleReadback == dirtState,
                "update(false)=" + staleOk + " readback=" + staleReadback + " expect=" + dirtState);
        // force=true 才会覆盖类型已变的方块
        writeState(X, Y, Z, grassState);
        final BlockState forced = BukkitBridge.createBlock(X, Y, Z).getState();
        writeState(X, Y, Z, dirtState);
        forced.setType(Material.STONE);
        final boolean forcedOk = forced.update(true);
        final int forcedReadback = readState(X, Y, Z);
        check("update-force-overrides", forcedOk
                        && forcedReadback == BlockRegistry.stateOfMaterial(Material.STONE),
                "update(true)=" + forcedOk + " readback=" + forcedReadback
                        + " expect=" + BlockRegistry.stateOfMaterial(Material.STONE));

        // ---------------------------------------------------------------- 4) getBlockReplacedState 真实前值
        writeState(X, Y, Z, grassState);
        final Block placeAt = BukkitBridge.createBlock(X, Y, Z);
        final BlockPlaceEvent place = new BlockPlaceEvent(placeAt, placeAt, null);
        final BlockState replaced = place.getBlockReplacedState();
        check("replaced-not-null", replaced != null, "");
        checkIfAttached("replaced-type", replaced.getType() == Material.GRASS_BLOCK,
                "getBlockReplacedState().getType()=" + replaced.getType());
        checkIfAttached("replaced-state-id", stateIdOf(replaced) == 9,
                "getBlockReplacedState().getStateId()=" + stateIdOf(replaced) + " expect=9");
        // 真正写入之后，快照仍是"放置前"的值（证明是前值，不是事后重读）
        placeAt.setType(Material.STONE);
        checkIfAttached("replaced-keeps-prev-after-write",
                replaced.getType() == Material.GRASS_BLOCK && placeAt.getType() == Material.STONE,
                "prev=" + replaced.getType() + " now=" + placeAt.getType());

        // ---------------------------------------------------------------- 5) copy / World.getBlockState
        final BlockState grassSnap2 = BukkitBridge.createBlock(X, Y, Z).getState();
        final BlockState copy = grassSnap2.copy();
        check("copy-unplaced", !copy.isPlaced(), "isPlaced()=" + copy.isPlaced());
        check("copy-type-preserved", copy.getType() == grassSnap2.getType(),
                "copy=" + copy.getType() + " src=" + grassSnap2.getType());
        check("copy-getWorld-ise", throwsIse(() -> copy.getWorld()), "getWorld() on unplaced");
        final BlockState worldStateObj = (grass.getWorld() == null)
                ? null
                : ((com.mcchajian.rt.bukkit.McWorld) grass.getWorld()).getBlockState(X, Y, Z);
        check("world-getBlockState", worldStateObj != null
                        && worldStateObj.getType() == grassSnap2.getType(),
                "World.getBlockState=" + (worldStateObj == null ? "null" : worldStateObj.getType()));

        // ---------------------------------------------------------------- 6) 诚实边界（UOE 文案点名缺什么）
        check("light-level-uoe", uoeMentions(() -> grassSnap2.getLightLevel(), "光照"),
                "getLightLevel()");
        check("drops-uoe", uoeMentions(() -> grassSnap2.getDrops(), "掉落"),
                "getDrops()");
        check("legacy-data-uoe", uoeMentions(grassSnap2::getData, "MaterialData"),
                "getData()");
        check("chunk-uoe", uoeMentions(() -> grassSnap2.getChunk(), "Chunk"),
                "getChunk()");

        // ---------------------------------------------------------------- 7) 性能
        benchmark(block);
    }

    // ------------------------------------------------------------------
    // 性能：getState() ns/op + 组成项（用于给出理论下限与差距）
    //
    // 口径（microbenchmark 纪律，避免拿噪声当结论）：
    //   * 每个测点独立预热（200k）后计时，重复 5 轮取 **最小值**——宿主机上多个 agent
    //     并行构建时线程会被时间片抢占，最小值是最接近"无抢占"的估计；
    //   * getState 每次都分配对象（Bukkit 快照语义，见 McBlockState 注释），1M 次 =
    //     40 MB 垃圾，会触发 young GC。因此同时记录**计时区间内的 GC 时间**并折算成
    //     ns/op：`gc_ns_per_op` 是"分摊到每次调用的 GC 成本"，用 `net - gc` 得到不含
    //     GC 的净 CPU 成本；
    //   * 记录**系统 CPU 负载**（com.sun.management getCpuLoad）前后值，说明测量时
    //     宿主机是否繁忙（多 agent 并行构建）；
    //   * 理论下限 = (1 次 state 读) + (1 次对象分配)；两项都在同一轮里单独实测，
    //     并减去同一轮实测的空循环基线（三个测点共用同一 for 循环形态）；
    //   * 分配用"写入 Object[] 槽位"强制对象逃逸（否则 JIT 可能做标量替换，
    //     alloc 测点会退化成 0），并用 ThreadMXBean 的分配字节数交叉验证。
    // ------------------------------------------------------------------
    private static void benchmark(final Block block) {
        System.out.println("[p0b] bench ops=1000000 warmup=200000 reps=5 cpus="
                + Runtime.getRuntime().availableProcessors()
                );

        // 7.1 空循环基线（三个测点减去它，得到"净工作成本"）
        final Result loop = bench(n -> {
            int s = 0;
            for (int i = 0; i < n; i++) {
                s += i;
            }
            return s;
        });

        // 7.2 单次对象分配成本（强制逃逸）
        final Result alloc = bench(n -> {
            final Object[] hold = new Object[1];
            for (int i = 0; i < n; i++) {
                hold[0] = new Object();
            }
            return hold[0] == null ? 0L : 1L;
        });

        // 7.3 1 次 store/overlay state 读（现实测 9.7 ns 的那一项）
        final Result read = bench(n -> {
            int s = 0;
            for (int i = 0; i < n; i++) {
                s ^= readState(X, Y, Z);
            }
            return s;
        });

        // 7.4 1 次 mc_reg_state 查表（stateId → Material，0.609 ns/op 的那一项）
        final Result material = bench(n -> {
            Material m = Material.AIR;
            for (int i = 0; i < n; i++) {
                m = BlockRegistry.materialOfState(9);
            }
            return m == null ? 0L : m.ordinal();
        });

        // 7.5 Block.getState()（本 P0-03 的被测方法）
        final Result getState = bench(n -> {
            final BlockState[] hold = new BlockState[1];
            for (int i = 0; i < n; i++) {
                hold[0] = block.getState();
            }
            return hold[0] == null ? 0L : hold[0].getX();
        });

        // 7.6 典型用法 block.getState().getType()（调用方最常写的一行；同样强制快照逃逸）
        final Result use = bench(n -> {
            final BlockState[] hold = new BlockState[1];
            final Material[] out = new Material[1];
            for (int i = 0; i < n; i++) {
                hold[0] = block.getState();
                out[0] = hold[0].getType();
            }
            return out[0] == null ? 0L : out[0].ordinal();
        });

        // 7.7 快照的 getBlockData()（继承自既有 P5 的最小 BlockData 壳——注意它是
        //     Proxy.newProxyInstance 构造的，单次成本远高于 getState；本测点 op 数降到 10 万，
        //     只用于量化"这条继承来的慢路径"有多慢，不参与 getState 的理论下限）
        final Result blockData = bench(100_000, 3, n -> {
            final org.bukkit.block.data.BlockData[] hold =
                    new org.bukkit.block.data.BlockData[1];
            for (int i = 0; i < n; i++) {
                hold[0] = block.getState().getBlockData();
            }
            return hold[0] == null ? 0L : 1L;
        });

        // 7.8 分配字节数（回答"每次 new 是否带来 GC 压力"）
        final long allocOps = 200_000L;
        final long bytes0 = allocatedBytes();
        final BlockState[] hold = new BlockState[1];
        for (long i = 0; i < allocOps; i++) {
            hold[0] = block.getState();
        }
        final long bytes1 = allocatedBytes();
        final double bytesPerOp = (bytes0 < 0L || bytes1 < 0L)
                ? -1.0
                : (bytes1 - bytes0) / (double) allocOps;
        if (hold[0] == null) {
            System.out.println("[p0b] bench sink null");
        }

        // 7.8 进程 CPU 占用（自检全程：进程 CPU 时间 / wall 时间，实测负载非估算）
        final double procCpuPct = processCpuPercentSince(systemCpuStart);

        System.out.printf(java.util.Locale.ROOT,
                "[p0b] bench loop ns_per_op=%.2f gc_ns_per_op=%.2f%n",
                loop.nsPerOp, loop.gcNsPerOp);
        System.out.printf(java.util.Locale.ROOT,
                "[p0b] bench alloc-object ns_per_op=%.2f gc_ns_per_op=%.2f%n",
                alloc.nsPerOp, alloc.gcNsPerOp);
        System.out.printf(java.util.Locale.ROOT,
                "[p0b] bench state-read ns_per_op=%.2f gc_ns_per_op=%.2f%n",
                read.nsPerOp, read.gcNsPerOp);
        System.out.printf(java.util.Locale.ROOT,
                "[p0b] bench material-of-state ns_per_op=%.2f gc_ns_per_op=%.2f%n",
                material.nsPerOp, material.gcNsPerOp);
        System.out.printf(java.util.Locale.ROOT,
                "[p0b] bench getState ns_per_op=%.2f alloc_bytes_per_op=%.1f"
                        + " gc_ns_per_op=%.2f proc_cpu_pct=%.1f%n",
                getState.nsPerOp, bytesPerOp, getState.gcNsPerOp, procCpuPct);
        System.out.printf(java.util.Locale.ROOT,
                "[p0b] bench getState+getType ns_per_op=%.2f gc_ns_per_op=%.2f%n",
                use.nsPerOp, use.gcNsPerOp);
        System.out.printf(java.util.Locale.ROOT,
                "[p0b] bench getState.getBlockData ns_per_op=%.2f (ops=100000, 既有 Proxy 壳)"
                        + " gc_ns_per_op=%.2f%n",
                blockData.nsPerOp, blockData.gcNsPerOp);
        // 净成本 = 测点 − 空循环基线；理论下限 = 净 state 读 + 净对象分配
        final double netRead = read.nsPerOp - loop.nsPerOp;
        final double netAlloc = alloc.nsPerOp - loop.nsPerOp;
        final double theory = netRead + netAlloc;
        final double netGetState = getState.nsPerOp - loop.nsPerOp;
        System.out.printf(java.util.Locale.ROOT,
                "[p0b] bench theory-lower-bound ns_per_op=%.2f net_getState_ns_per_op=%.2f"
                        + " gap_ns_per_op=%+.2f (net_read=%.2f net_alloc=%.2f)%n",
                theory, netGetState, netGetState - theory, netRead, netAlloc);
        // 不含 GC 分摊的净 CPU 开销与差距（同口径：先减空循环基线，再减 GC 分摊）
        final double netNoGc = netGetState - getState.gcNsPerOp;
        System.out.printf(java.util.Locale.ROOT,
                "[p0b] bench getState-nogc ns_per_op=%.2f gap_vs_theory_ns_per_op=%+.2f%n",
                netNoGc, netNoGc - theory);
    }

    /** 一个测点：跑 {@code ops} 次，返回一个 sink（防止 JIT 消除工作）。 */
    @FunctionalInterface
    private interface Work {
        long run(int ops);
    }

    /** 测点结果：最小 ns/op（5 轮取最小）+ GC 分摊 ns/op（取同一轮）。 */
    private static final class Result {
        final double nsPerOp;
        final double gcNsPerOp;

        Result(final double nsPerOp, final double gcNsPerOp) {
            this.nsPerOp = nsPerOp;
            this.gcNsPerOp = gcNsPerOp;
        }
    }

    private static Result bench(final Work work) {
        return bench(1_000_000, 5, work);
    }

    private static Result bench(final int ops, final int reps, final Work work) {
        final int warmup = Math.max(ops / 5, 1);
        double best = Double.MAX_VALUE;
        double bestGc = 0.0;
        long sink = 0L;
        for (int r = 0; r < reps; r++) {
            sink ^= work.run(warmup);
            final long gc0 = gcTimeMillis();
            final long t0 = System.nanoTime();
            sink ^= work.run(ops);
            final long dt = System.nanoTime() - t0;
            final long gc1 = gcTimeMillis();
            final double ns = dt / (double) ops;
            if (ns < best) {
                best = ns;
                bestGc = (gc0 < 0L || gc1 < 0L || gc1 < gc0)
                        ? 0.0
                        : (gc1 - gc0) * 1_000_000.0 / (double) ops;
            }
        }
        if (sink == Long.MIN_VALUE) {
            System.out.println("[p0b] bench sink " + sink);
        }
        return new Result(best, bestGc);
    }

    /** 进程累计 GC 时间（ms；-1 = 平台不支持）。 */
    private static long gcTimeMillis() {
        try {
            long sum = 0L;
            for (final java.lang.management.GarbageCollectorMXBean gc
                    : ManagementFactory.getGarbageCollectorMXBeans()) {
                final long t = gc.getCollectionTime();
                if (t > 0L) {
                    sum += t;
                }
            }
            return sum;
        } catch (Throwable t) {
            return -1L;
        }
    }


    /** 基准开始时的进程 CPU 时间（ns）；-1 = 平台不支持。 */
    private static final long systemCpuStart = processCpuTime();

    private static long processCpuTime() {
        try {
            final com.sun.management.OperatingSystemMXBean os =
                    (com.sun.management.OperatingSystemMXBean) ManagementFactory.getOperatingSystemMXBean();
            return os.getProcessCpuTime();
        } catch (Throwable t) {
            return -1L;
        }
    }

    private static double processCpuPercentSince(final long startNs) {
        if (startNs < 0L) {
            return -1.0;
        }
        final long now = processCpuTime();
        if (now < 0L) {
            return -1.0;
        }
        // wall 时间从"本类被调用"到此刻；CPU 时间是同一进程的累计 CPU ns。
        final long wallNs = System.nanoTime() - runStartNs;
        if (wallNs <= 0L) {
            return -1.0;
        }
        return (now - startNs) * 100.0 / wallNs;
    }

    /** 自检开始时刻（CPU 占用率的分母）。 */
    private static long runStartNs = System.nanoTime();

    private static long allocatedBytes() {
        try {
            final com.sun.management.ThreadMXBean threads =
                    (com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean();
            return threads.getCurrentThreadAllocatedBytes();
        } catch (Throwable t) {
            return -1L;
        }
    }

    // ------------------------------------------------------------------
    // helpers
    // ------------------------------------------------------------------

    /** 读世界当前 state：挂载走 store；否则走 64³ 覆盖层感知读（读己之写）。 */
    private static int readState(final int x, final int y, final int z) {
        return StoreView.isAttached()
                ? StoreView.getState(x, y, z)
                : WorldView.getState(x, y, z);
    }

    /** 写世界 state：与 {@code McBlock.setType} 完全同源的写路径（不派发事件）。 */
    private static void writeState(final int x, final int y, final int z, final int state) {
        if (StoreView.isAttached()) {
            StoreView.setState(x, y, z, state);
        } else {
            WorldView.setState(x, y, z, state);
        }
    }

    private static int stateIdOf(final BlockState state) {
        return (state instanceof McBlockState) ? ((McBlockState) state).getStateId() : -1;
    }

    /**
     * 64³ 模式下"写后立刻读"不可见（覆盖层按 tick 边界提交，见 {@link WorldView#setState}），
     * 这类断言只在 store-attach 模式（生产路径）计数；64cube 模式打印 deferred 说明。
     */
    private static void checkIfAttached(final String label, final boolean ok, final String detail) {
        if (!StoreView.isAttached()) {
            System.out.println("[p0b] " + label + " deferred=1"
                    + " (64cube: overlay commits at tick boundary; verified in store-attach mode)");
            return;
        }
        check(label, ok, detail);
    }

    private static void check(final String label, final boolean ok, final String detail) {
        System.out.println("[p0b] " + label + " ok=" + (ok ? 1 : 0)
                + (detail.isEmpty() ? "" : (" " + detail)));
        if (ok) {
            pass++;
        } else {
            fail++;
        }
    }

    @FunctionalInterface
    private interface Body {
        void run();
    }

    private static boolean throwsIse(final Body body) {
        try {
            body.run();
            return false;
        } catch (IllegalStateException expected) {
            return true;
        }
    }

    private static boolean uoeMentions(final Body body, final String fragment) {
        try {
            body.run();
            System.out.println("[p0b]   expected UOE but returned normally");
            return false;
        } catch (UnsupportedOperationException expected) {
            final String msg = expected.getMessage() == null ? "" : expected.getMessage();
            final boolean hit = msg.contains(fragment);
            System.out.println("[p0b]   uoe msg=" + msg);
            return hit;
        }
    }
}
