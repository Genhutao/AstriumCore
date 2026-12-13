package org.bukkit.scheduler;

import org.bukkit.plugin.Plugin;

/**
 * 一个正在执行中的异步任务视图（由 {@code BukkitScheduler#getActiveWorkers()} 返回）。
 *
 * <p>实现体见 {@code com.mcchajian.rt.scheduler.McWorker}：{@link #getThread()}
 * 返回真实工作线程，供插件诊断/日志使用。
 */
public interface BukkitWorker {

    /** 正在执行的任务 id。 */
    int getTaskId();

    /** 任务所属插件。 */
    Plugin getOwner();

    /** 执行该任务的真实线程。 */
    Thread getThread();
}
