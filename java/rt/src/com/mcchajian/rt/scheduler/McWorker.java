package com.mcchajian.rt.scheduler;

import org.bukkit.plugin.Plugin;
import org.bukkit.scheduler.BukkitWorker;

/**
 * 正在执行中的异步任务视图（实现 {@link BukkitWorker}）。
 *
 * <p>由工作线程在任务开始执行时创建、结束执行时注销；{@link #getThread()} 返回
 * <b>真实</b>工作线程对象（{@code mcchajian-task-N}），供插件日志/诊断使用。
 */
final class McWorker implements BukkitWorker {

    private final McTask task;
    private final Thread thread;

    McWorker(final McTask task, final Thread thread) {
        this.task = task;
        this.thread = thread;
    }

    @Override
    public int getTaskId() {
        return task.id;
    }

    @Override
    public Plugin getOwner() {
        return task.owner;
    }

    @Override
    public Thread getThread() {
        return thread;
    }

    @Override
    public String toString() {
        return "McWorker{taskId=" + task.id + ", thread=" + thread.getName() + '}';
    }
}
