package com.mcchajian.rt.scheduler;

import java.util.Comparator;
import java.util.function.Consumer;

import org.bukkit.plugin.Plugin;
import org.bukkit.scheduler.BukkitTask;

/**
 * 调度器内部任务模型（实现 {@link BukkitTask}）。
 *
 * <p>字段语义与 Paper 的 {@code CraftTask} 对齐：
 * <ul>
 *   <li>{@link #nextRunTick}：任务应被执行的 tick 序号（有序集的排序键）；</li>
 *   <li>{@link #periodTicks}：{@code -1} = 不重复；{@code >= 1} = 周期 tick 数；</li>
 *   <li>{@link #async}：{@code false} = tick 线程执行；{@code true} = 工作线程池执行；</li>
 *   <li>{@link #cancelled}：取消标记（{@code cancelTask}/{@code cancelTasks}/关闭时置位）。</li>
 * </ul>
 *
 * <p>排序键 = {@code (nextRunTick, id)}：同一 tick 到期按 id（= 创建顺序）FIFO，
 * 与 CraftScheduler 的 {@code (nextRun, createdAt)} 一致，且 id 唯一保证比较器全序。
 * <b>任务在有序集中时不得修改 {@link #nextRunTick}</b>（会破坏有序集），修改前先移除。
 *
 * <p>任务持有创建它的 {@link McScheduler}（而非全局单例），这样自检可以创建相互独立的
 * 调度器实例；生产路径上 {@link BukkitTask#cancel()} 与 {@code scheduler.cancelTask(id)}
 * 完全等价。
 */
final class McTask implements BukkitTask {

    /** 有序集比较器：先按下次执行 tick，再按 id（id 单调递增且唯一 => FIFO + 全序）。 */
    static final Comparator<McTask> ORDER = new Comparator<McTask>() {
        @Override
        public int compare(final McTask a, final McTask b) {
            final int byTick = Long.compare(a.nextRunTick, b.nextRunTick);
            return (byTick != 0) ? byTick : Integer.compare(a.id, b.id);
        }
    };

    /** 不重复任务的 period 值（与 CraftTask.NO_REPEATING 相同）。 */
    static final long NO_REPEATING = -1L;

    /** 创建并向本任务派发 tick 的调度器。 */
    private final McScheduler scheduler;
    final int id;
    final Plugin owner;
    final boolean async;
    /** 周期 tick 数；{@link #NO_REPEATING} = 只跑一次。 */
    final long periodTicks;
    /** {@link Runnable} 任务；与 {@link #consumer} 二选一。 */
    private final Runnable runnable;
    /** {@link Consumer} 任务（接收任务自身句柄）；与 {@link #runnable} 二选一。 */
    private final Consumer<? super BukkitTask> consumer;

    /** 下次执行 tick（只在持有调度器锁、且任务不在有序集中时修改）。 */
    volatile long nextRunTick;
    /** 取消标记（任意线程可置位/读取）。 */
    volatile boolean cancelled;

    private McTask(final McScheduler scheduler, final int id, final Plugin owner,
                   final Runnable runnable, final Consumer<? super BukkitTask> consumer,
                   final long periodTicks, final boolean async) {
        this.scheduler = scheduler;
        this.id = id;
        this.owner = owner;
        this.runnable = runnable;
        this.consumer = consumer;
        this.periodTicks = periodTicks;
        this.async = async;
    }

    /** 构造 {@link Runnable} 任务。 */
    static McTask ofRunnable(final McScheduler scheduler, final int id, final Plugin owner,
                             final Runnable runnable, final long periodTicks,
                             final boolean async) {
        return new McTask(scheduler, id, owner, runnable, null, periodTicks, async);
    }

    /** 构造 {@link Consumer} 任务（执行时把任务自身交给 consumer）。 */
    static McTask ofConsumer(final McScheduler scheduler, final int id, final Plugin owner,
                             final Consumer<? super BukkitTask> consumer,
                             final long periodTicks, final boolean async) {
        return new McTask(scheduler, id, owner, null, consumer, periodTicks, async);
    }

    /** 只有 callSyncMethod 创建的 Future 与调度器共享取消状态。 */
    McScheduler.SyncFuture<?> syncFuture() {
        return (runnable instanceof McScheduler.SyncFuture<?> future) ? future : null;
    }

    /** 执行任务体（异常由调度器捕获并记日志 + 取消）。 */
    void runTask() {
        if (runnable != null) {
            runnable.run();
        } else {
            consumer.accept(this);
        }
    }

    @Override
    public int getTaskId() {
        return id;
    }

    @Override
    public Plugin getOwner() {
        return owner;
    }

    @Override
    public boolean isSync() {
        return !async;
    }

    @Override
    public boolean isCancelled() {
        return cancelled;
    }

    @Override
    public void cancel() {
        scheduler.cancelTask(id);
    }

    @Override
    public String toString() {
        return "McTask{id=" + id + ", owner=" + McScheduler.ownerName(owner)
                + ", async=" + async + ", period=" + periodTicks
                + ", nextRunTick=" + nextRunTick + ", cancelled=" + cancelled + '}';
    }
}
