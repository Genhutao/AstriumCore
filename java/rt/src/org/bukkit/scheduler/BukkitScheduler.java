package org.bukkit.scheduler;

import java.util.concurrent.Executor;
import java.util.concurrent.Future;
import java.util.function.Consumer;

import org.bukkit.plugin.Plugin;

/**
 * Bukkit 调度器 API 面（paper-api 描述符逐字对齐）。
 *
 * <p>本接口是<b>手写真实 API</b>（不是生成壳）。唯一实现是
 * {@code com.mcchajian.rt.scheduler.McScheduler}：
 * <ul>
 *   <li><b>同步任务</b>：由宿主 tick 驱动（{@code Bootstrap.onTick} → {@code McScheduler.tick}），
 *       在 tick 线程执行；</li>
 *   <li><b>异步任务</b>：到期后投递到有界 {@code ThreadPoolExecutor}，在
 *       {@code mcchajian-task-N} 工作线程执行。</li>
 * </ul>
 *
 * <p>语义对齐 Paper 1.21 的 {@code CraftScheduler}：{@code runTask}(delay 0) 在下一个 tick
 * 执行；{@code runTaskLater(delay)} 在 {@code currentTick + delay} 执行；
 * {@code runTaskTimer(delay, period)} 首次在 {@code currentTick + delay}，之后每 {@code period}
 * tick 一次；周期 0 归一化为 1、负周期 = 不再重复（同 craftbukkit）。
 */
public interface BukkitScheduler {

    // ---------------------------------------------------------------- 旧 API（Runnable 版）

    /** @deprecated 旧 API：delay tick 后执行一次；返回任务 id。 */
    @Deprecated
    int scheduleSyncDelayedTask(Plugin plugin, Runnable task, long delay);

    /** @deprecated 旧 API：{@link BukkitRunnable} 版（Paper 实现明确不支持，抛 UOE）。 */
    @Deprecated
    int scheduleSyncDelayedTask(Plugin plugin, BukkitRunnable task, long delay);

    /** @deprecated 旧 API：下个 tick 执行一次；返回任务 id。 */
    @Deprecated
    int scheduleSyncDelayedTask(Plugin plugin, Runnable task);

    /** @deprecated 旧 API：{@link BukkitRunnable} 版（Paper 实现明确不支持，抛 UOE）。 */
    @Deprecated
    int scheduleSyncDelayedTask(Plugin plugin, BukkitRunnable task);

    /** @deprecated 旧 API：周期性同步任务；返回任务 id。 */
    @Deprecated
    int scheduleSyncRepeatingTask(Plugin plugin, Runnable task, long delay, long period);

    /** @deprecated 旧 API：{@link BukkitRunnable} 版（Paper 实现明确不支持，抛 UOE）。 */
    @Deprecated
    int scheduleSyncRepeatingTask(Plugin plugin, BukkitRunnable task, long delay, long period);

    /** @deprecated 旧 API：异步延迟任务；返回任务 id。 */
    @Deprecated
    int scheduleAsyncDelayedTask(Plugin plugin, Runnable task, long delay);

    /** @deprecated 旧 API：异步下个 tick 任务；返回任务 id。 */
    @Deprecated
    int scheduleAsyncDelayedTask(Plugin plugin, Runnable task);

    /** @deprecated 旧 API：异步周期任务；返回任务 id。 */
    @Deprecated
    int scheduleAsyncRepeatingTask(Plugin plugin, Runnable task, long delay, long period);

    // ---------------------------------------------------------------- 查询 / Future

    /** 在 tick 线程执行 {@code task} 并把结果/异常经 {@link Future} 交回调用方。 */
    <T> Future<T> callSyncMethod(Plugin plugin, java.util.concurrent.Callable<T> task);

    /** 取消指定 id 的任务（排队中或运行中的异步任务；已结束则无操作）。 */
    void cancelTask(int taskId);

    /** 取消某插件的<b>全部</b>任务（排队 + 运行中的异步任务打取消标记）。 */
    void cancelTasks(Plugin plugin);

    /** 指定 id 的任务当前是否正在执行（同步 = 正在 tick 线程跑；异步 = 正在工作线程跑）。 */
    boolean isCurrentlyRunning(int taskId);

    /** 指定 id 的任务是否仍在排队等待执行（已取消/已结束 = false）。 */
    boolean isQueued(int taskId);

    /** 正在执行中的异步任务视图快照。 */
    java.util.List<BukkitWorker> getActiveWorkers();

    /** 排队等待执行的任务快照。 */
    java.util.List<BukkitTask> getPendingTasks();

    // ---------------------------------------------------------------- 新 API

    /** 下个 tick 在 tick 线程执行一次。 */
    BukkitTask runTask(Plugin plugin, Runnable task) throws IllegalArgumentException;

    /** 下个 tick 在 tick 线程执行一次，并把 {@link BukkitTask} 句柄交给 consumer。 */
    void runTask(Plugin plugin, Consumer<? super BukkitTask> task) throws IllegalArgumentException;

    /** {@link BukkitRunnable} 版：Paper 实现明确不支持（请用 {@code BukkitRunnable#runTask}）。 */
    @Deprecated
    BukkitTask runTask(Plugin plugin, BukkitRunnable task) throws IllegalArgumentException;

    /** 下一次异步派发时在工作线程执行一次。 */
    BukkitTask runTaskAsynchronously(Plugin plugin, Runnable task) throws IllegalArgumentException;

    /** 异步一次，并把 {@link BukkitTask} 句柄交给 consumer。 */
    void runTaskAsynchronously(Plugin plugin, Consumer<? super BukkitTask> task)
            throws IllegalArgumentException;

    /** {@link BukkitRunnable} 版：Paper 实现明确不支持。 */
    @Deprecated
    BukkitTask runTaskAsynchronously(Plugin plugin, BukkitRunnable task)
            throws IllegalArgumentException;

    /** delay tick 后在 tick 线程执行一次。 */
    BukkitTask runTaskLater(Plugin plugin, Runnable task, long delay) throws IllegalArgumentException;

    /** delay tick 后同步一次，并把句柄交给 consumer。 */
    void runTaskLater(Plugin plugin, Consumer<? super BukkitTask> task, long delay)
            throws IllegalArgumentException;

    /** {@link BukkitRunnable} 版：Paper 实现明确不支持。 */
    @Deprecated
    BukkitTask runTaskLater(Plugin plugin, BukkitRunnable task, long delay)
            throws IllegalArgumentException;

    /** delay tick 后在第异步工作线程执行一次。 */
    BukkitTask runTaskLaterAsynchronously(Plugin plugin, Runnable task, long delay)
            throws IllegalArgumentException;

    /** delay tick 后异步一次，并把句柄交给 consumer。 */
    void runTaskLaterAsynchronously(Plugin plugin, Consumer<? super BukkitTask> task, long delay)
            throws IllegalArgumentException;

    /** {@link BukkitRunnable} 版：Paper 实现明确不支持。 */
    @Deprecated
    BukkitTask runTaskLaterAsynchronously(Plugin plugin, BukkitRunnable task, long delay)
            throws IllegalArgumentException;

    /** delay tick 后首次、之后每 period tick 在 tick 线程执行。 */
    BukkitTask runTaskTimer(Plugin plugin, Runnable task, long delay, long period)
            throws IllegalArgumentException;

    /** 周期同步任务，并把句柄交给 consumer。 */
    void runTaskTimer(Plugin plugin, Consumer<? super BukkitTask> task, long delay, long period)
            throws IllegalArgumentException;

    /** {@link BukkitRunnable} 版：Paper 实现明确不支持。 */
    @Deprecated
    BukkitTask runTaskTimer(Plugin plugin, BukkitRunnable task, long delay, long period)
            throws IllegalArgumentException;

    /** delay tick 后首次、之后每 period tick 在异步工作线程执行。 */
    BukkitTask runTaskTimerAsynchronously(Plugin plugin, Runnable task, long delay, long period)
            throws IllegalArgumentException;

    /** 周期异步任务，并把句柄交给 consumer。 */
    void runTaskTimerAsynchronously(Plugin plugin, Consumer<? super BukkitTask> task,
            long delay, long period) throws IllegalArgumentException;

    /** {@link BukkitRunnable} 版：Paper 实现明确不支持。 */
    @Deprecated
    BukkitTask runTaskTimerAsynchronously(Plugin plugin, BukkitRunnable task,
            long delay, long period) throws IllegalArgumentException;

    /** tick 线程执行器：把任意命令投递为 {@code runTask(plugin, command)}。 */
    Executor getMainThreadExecutor(Plugin plugin);
}
