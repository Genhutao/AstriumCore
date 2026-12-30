package com.mcchajian.rt.command;

import java.util.Arrays;
import java.util.IdentityHashMap;
import java.util.function.Supplier;

/**
 * 命令输出值（round 141）：{@code /execute store result|success ...} 的数据来源。
 *
 * <p>语义对齐 vanilla {@code CommandSourceStack} 的输出值：每个命令分支执行完有一个
 * {@code success}（0/1）与整数 {@code result}。本运行时 {@code BuiltinCommand.execute}
 * 只返回 boolean，因此用 {@link CommandRegistry#dispatch} 的调用帧收集显式结果：
 * <ul>
 *   <li>命令可调用 {@link #report(int)} 报告精确 result（如 {@code /fill} 方块数、
 *       {@code /clone} 方块数、{@code /random} 随机值、{@code /scoreboard players get}
 *       分数、{@code /execute store ... run} 的分支和）；</li>
 *   <li>未显式报告的 commands 按 vanilla {@code SINGLE_SUCCESS} 约定：成功 = 1、失败 = 0；</li>
 *   <li>失败命令（返回 false 或权限拒绝）的 result 一律按 0 处理（与 vanilla “分支失败则两值均 0”
 *       一致），即使命令在失败路径上调用过 report 也忽略。</li>
 * </ul>
 *
 * <p>线程：命令在单一 tick 线程同步执行；ThreadLocal 栈支持嵌套分发（{@code /execute run}
 * 与 {@code /function}）：内层 dispatch 结束时把结果写入 {@link #last()}，外层命令读取后
 * 可再报告自己的结果；外层 dispatch 结束时覆盖 {@code last()}。
 */
public final class CommandResults {

    // 每线程复用栈。默认 result=1，全部有符号整数（含 -1 和 0）都是合法命令输出。
    // Bukkit 对权限拒绝仍返回“已处理”，故用独立的失败标志保留实际 success。
    // One native tick may run nested /execute, /return run, and data-pack macros.
    // A recursion bound catches deep command nesting even without a function frame.
    private static final int MAX_DEPTH = 128;

    private static final class Frames {
        int[] values = new int[4];
        boolean[] failed = new boolean[4];
        int depth;
        int branches;
        boolean forksExhausted;
        boolean completed;
        boolean lastSuccess;
        int lastResult;
        IdentityHashMap<Class<?>, Object> forkLocals;
    }

    private static final ThreadLocal<Frames> FRAMES = ThreadLocal.withInitial(Frames::new);

    private CommandResults() {
    }

    /** 新 dispatch 帧开始（由 CommandRegistry.dispatch 调用）。 */
    public static void begin() {
        final Frames f = FRAMES.get();
        if (f.depth == 0) {
            f.branches = 1;
            f.forksExhausted = false;
        } else if (f.depth >= MAX_DEPTH) {
            throw new IllegalStateException("Command dispatch depth limit (" + MAX_DEPTH + ") exceeded");
        }
        if (f.depth == f.values.length) {
            f.values = Arrays.copyOf(f.values, f.depth * 2);
            f.failed = Arrays.copyOf(f.failed, f.depth * 2);
        }
        f.values[f.depth] = 1;
        f.failed[f.depth++] = false;
    }

    /** Charge the additional leaves of a split to the whole synchronous dispatch tree. */
    public static boolean reserveForks(final int targets, final int limit) {
        final Frames f = FRAMES.get();
        if (f.depth == 0) return targets <= limit;
        if (f.forksExhausted) return false;
        if (targets <= 1) return true;
        final int extra = targets - 1;
        if (f.branches > limit - extra) {
            f.forksExhausted = true;
            return false;
        }
        f.branches += extra;
        return true;
    }

    /**
     * A parser can reuse immutable plans across sibling branches, including nested dispatches.
     * Ordinary single-target commands use no map. The root finally block releases all plans.
     */
    public static <T> T forkLocal(final Class<T> type, final Supplier<T> factory) {
        final Frames f = FRAMES.get();
        if (f.depth == 0 || f.branches <= 1) return null;
        if (f.forkLocals == null) f.forkLocals = new IdentityHashMap<>(2);
        Object local = f.forkLocals.get(type);
        if (local == null) {
            local = factory.get();
            f.forkLocals.put(type, local);
        }
        return type.cast(local);
    }

    public static boolean forksExhausted() {
        final Frames f = FRAMES.get();
        return f.depth > 0 && f.forksExhausted;
    }

    /** 当前 dispatch 帧结束（由 CommandRegistry.dispatch 在 finally 中调用）。 */
    public static void end(final boolean handled) {
        final Frames f = FRAMES.get();
        if (f.depth == 0) {
            throw new IllegalStateException("CommandResults.end without begin");
        }
        final int index = --f.depth;
        if (index == 0) f.forkLocals = null;
        f.lastSuccess = handled && !f.failed[index];
        f.lastResult = f.lastSuccess ? f.values[index] : 0;
        f.completed = true;
    }

    /** 命令报告本帧的精确 result（无帧时静默忽略；失败命令的 report 在 end() 被忽略）。 */
    public static void report(final int result) {
        final Frames f = FRAMES.get();
        if (f.depth > 0) {
            f.values[f.depth - 1] = result;
        }
    }

    /** 处理过但没有成功执行（例如权限检查拒绝）。不改变 Bukkit dispatch 的布尔约定。 */
    public static void fail() {
        final Frames f = FRAMES.get();
        if (f.depth > 0) {
            f.failed[f.depth - 1] = true;
        }
    }

    /** 最近一次分发是否成功，独立于 result 值。 */
    public static boolean lastSuccess() {
        return FRAMES.get().lastSuccess;
    }

    /** 最近一次完成的 dispatch 的 result（未显式报告时 1/0）；无记录返回 null。 */
    public static Integer last() {
        final Frames f = FRAMES.get();
        return f.completed ? Integer.valueOf(f.lastResult) : null;
    }

    /** 最近一次完成的 dispatch 的 result；无记录时按成功=1/失败=0。 */
    public static int lastOrDefault(final boolean success) {
        final Frames f = FRAMES.get();
        return f.completed ? f.lastResult : (success ? 1 : 0);
    }
}
