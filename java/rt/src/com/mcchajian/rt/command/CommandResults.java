package com.mcchajian.rt.command;

import java.util.ArrayDeque;
import java.util.Deque;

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
 *   <li>失败命令（返回 false）的 result 一律按 0 处理（与 vanilla “分支失败则两值均 0”
 *       一致），即使命令在失败路径上调用过 report 也忽略。</li>
 * </ul>
 *
 * <p>线程：命令在单一 tick 线程同步执行；ThreadLocal 栈支持嵌套分发（{@code /execute run}
 * 与 {@code /function}）：内层 dispatch 结束时把结果写入 {@link #last()}，外层命令读取后
 * 可再报告自己的结果；外层 dispatch 结束时覆盖 {@code last()}。
 */
public final class CommandResults {

    /** 每层 dispatch 帧：{int[0]} = 显式 report 的 result（-1 = 未报告）。 */
    private static final ThreadLocal<Deque<int[]>> STACK =
            ThreadLocal.withInitial(ArrayDeque::new);
    /** 最近一次完成的 dispatch 的结果（供 /execute store 读取内层命令输出）。 */
    private static final ThreadLocal<Integer> LAST = new ThreadLocal<>();

    private CommandResults() {
    }

    /** 新 dispatch 帧开始（由 CommandRegistry.dispatch 调用）。 */
    public static void begin() {
        STACK.get().push(new int[] {-1});
    }

    /** 当前 dispatch 帧结束（由 CommandRegistry.dispatch 在 finally 中调用）。 */
    public static void end(final boolean success) {
        final Deque<int[]> stack = STACK.get();
        final int explicit = stack.isEmpty() ? -1 : stack.pop()[0];
        final int value = explicit >= 0 ? explicit : (success ? 1 : 0);
        LAST.set(Integer.valueOf(value));
        if (stack.isEmpty()) {
            STACK.remove();
        }
    }

    /** 命令报告本帧的精确 result（无帧时静默忽略；失败命令的 report 在 end() 被忽略）。 */
    public static void report(final int result) {
        final Deque<int[]> stack = STACK.get();
        if (!stack.isEmpty()) {
            stack.peek()[0] = result;
        }
    }

    /** 最近一次完成的 dispatch 的 result（未显式报告时 1/0）；无记录返回 null。 */
    public static Integer last() {
        return LAST.get();
    }

    /** 最近一次完成的 dispatch 的 result；无记录时按成功=1/失败=0。 */
    public static int lastOrDefault(final boolean success) {
        final Integer value = LAST.get();
        return value == null ? (success ? 1 : 0) : value.intValue();
    }
}
