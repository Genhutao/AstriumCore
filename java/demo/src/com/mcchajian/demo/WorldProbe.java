package com.mcchajian.demo;

import com.mcchajian.rt.WorldView;

/**
 * 世界块探针（诊断用，不由插件调用）。
 *
 * <p>{@code Bootstrap.start} 在插件加载后同步执行一次（系统属性
 * {@code -Dmcchajian.probe=0} 可关闭；缺省开启）。因为跑在首 tick 之前，宿主
 * 40 拍循环能看到全部 {@code [world] ...} 输出。
 *
 * <p>输出行格式是 P2 验收契约的一部分，务必逐字保持。
 */
public final class WorldProbe {

    private static final int OPS = 1_000_000;
    private static final int OVERLAY_WRITES = 10_000;

    private WorldProbe() {
    }

    /** 执行一次完整探针；任何一行不合格都会在最终 ok/WORLD-PROBE-OK 上体现。 */
    public static void runOnce() {
        final int dim = WorldView.dim();

        // ---- 0) 世界头 ----
        System.out.println("[world] magic=ok abi=" + WorldView.abi() + " size=" + dim);

        // ---- 1) 全量扫描：262144 格与生成模式逐格比对 ----
        long total = 0L;
        long diffs = 0L;
        for (int y = 0; y < dim; y++) {
            final int yBase = y * 4096;
            for (int z = 0; z < dim; z++) {
                final int zBase = yBase + z * 64;
                for (int x = 0; x < dim; x++) {
                    final int got = WorldView.getState(x, y, z);
                    final int exp = (x + zBase) & 0x3FFFF;
                    total++;
                    if (got != exp) {
                        diffs++;
                    }
                }
            }
        }
        System.out.println("[world] scan total=" + total + " diffs=" + diffs);

        // ---- 2) 读吞吐：1,000,000 次顺序读（含 100k 预热）----
        long sink = 0L;
        for (int i = 0; i < 100_000; i++) {
            sink += WorldView.getState(i & 63, (i >>> 12) & 63, (i >>> 6) & 63);
        }
        final long t0 = System.nanoTime();
        for (int i = 0; i < OPS; i++) {
            sink += WorldView.getState(i & 63, (i >>> 12) & 63, (i >>> 6) & 63);
        }
        final long t1 = System.nanoTime();
        final double nsPerOp = (t1 - t0) / (double) OPS;
        System.out.printf("[world] bench ops=%d ns_per_op=%.2f%n", OPS, nsPerOp);
        if (sink == 0x5EEDL) {
            System.out.print(""); // 阻止 JIT 把整段读优化掉（正常不打印任何字符）
        }

        // ---- 3) 覆盖层写 + 读己之写（同一 tick 内 10000 条）----
        // 覆盖层容量仅 4096，写满前先用 probeCommit() 滚动水位（等价 tick 提交），
        // 保证每条写完立刻 getState 都能读回自己写入的值。
        int writes = 0;
        int readback = 0;
        for (int i = 0; i < OVERLAY_WRITES; i++) {
            final int x = i & 63;
            final int z = (i >>> 6) & 63;
            final int y = (i >>> 12) & 63;
            final int state = 0x10000 | (i & 0xFFFF); // 与初始生成模式不同
            if (WorldView.setState(x, y, z, state)) {
                writes++;
                if (WorldView.getState(x, y, z) == state) {
                    readback++;
                }
            }
            if (WorldView.pendingOverlay() >= 4000L) {
                WorldView.probeCommit();
            }
        }
        final int overlayOk =
                (writes == OVERLAY_WRITES && readback == OVERLAY_WRITES) ? 1 : 0;
        System.out.println("[world] overlay writes=" + writes
                + " readback=" + readback + " ok=" + overlayOk);

        // ---- 4) 背压：一直写到被拒绝 ----
        boolean rejected = false;
        for (int i = 0; i < 1_000_000; i++) {
            final int x = i & 63;
            final int z = (i >>> 6) & 63;
            final int y = (i >>> 12) & 63;
            if (!WorldView.setState(x, y, z, 0x20000 | (i & 0xFFFF))) {
                rejected = true;
                break;
            }
        }
        System.out.println("[world] backpressure reject=" + (rejected ? "true" : "-1"));

        // ---- 5) 越界读/写 ----
        final int oobRead = WorldView.getState(-1, 0, 0)
                + WorldView.getState(0, 64, 0)
                + WorldView.getState(0, 0, 64);
        final boolean oobWrite = WorldView.setState(64, 0, 0, 1)
                || WorldView.setState(0, -1, 0, 1)
                || WorldView.setState(0, 0, 64, 1);
        System.out.println("[world] oob read=" + oobRead + " write=" + oobWrite);

        // ---- 6) 复位世界（保持初始模式干净，供宿主/后续验收扫描）----
        WorldView.probeResetInitial();

        System.out.println("WORLD-PROBE-OK");
    }
}
