package org.bukkit.scheduler;

import org.bukkit.plugin.Plugin;

/**
 * 一个已排期的任务句柄（paper-api 描述符逐字对齐）。
 *
 * <p>本接口是<b>手写真实 API</b>（不是生成壳）：实现体见
 * {@code com.mcchajian.rt.scheduler.McTask}，由
 * {@link com.mcchajian.rt.scheduler.McScheduler} 在 tick 线程上驱动。
 */
public interface BukkitTask {

    /** 任务 id（进程内唯一、从 1 递增；{@code cancelTask(int)} 的入参）。 */
    int getTaskId();

    /** 任务所属插件（{@code cancelTasks(plugin)} 的归属键）。 */
    Plugin getOwner();

    /** 是否同步任务（{@code true} = tick 线程；{@code false} = 异步工作线程）。 */
    boolean isSync();

    /** 是否已被取消（{@link #cancel()} / {@code cancelTask} / 插件 disable / 调度器关闭）。 */
    boolean isCancelled();

    /** 取消本任务；已结束/已取消时为无操作。 */
    void cancel();
}
