package org.bukkit.scheduler;

import org.bukkit.Bukkit;
import org.bukkit.plugin.Plugin;

/**
 * 自管理生命周期的 {@link Runnable}（paper-api 语义逐字对齐）。
 *
 * <p>一个实例<b>只能被调度一次</b>：首次 {@code runTask*} 成功后被记住任务句柄；
 * 再次调度抛 {@link IllegalStateException}。{@link #cancel()} 会取消底层任务，
 * 任务结束后 {@link #isCancelled()} 返回真实取消状态。
 *
 * <p>本类为手写真实实现（替代生成壳）。{@link #cancel()} 走
 * {@link Bukkit#getScheduler()}，因此要求宿主已注入 {@code Server}
 * （{@code Bootstrap.start} 已注入）。
 */
public abstract class BukkitRunnable implements Runnable {

    /** 已排期的任务句柄；{@code null} = 尚未调度。 */
    private BukkitTask task = null;

    public BukkitRunnable() {
    }

    /**
     * 本任务是否已被取消。
     *
     * @throws IllegalStateException 尚未调度
     */
    public synchronized boolean isCancelled() throws IllegalStateException {
        checkScheduled();
        return task.isCancelled();
    }

    /**
     * 取消本任务（等价 {@code scheduler.cancelTask(getTaskId())}）。
     *
     * @throws IllegalStateException 尚未调度
     */
    public synchronized void cancel() throws IllegalStateException {
        Bukkit.getScheduler().cancelTask(getTaskId());
    }

    /** 下个 tick 在 tick 线程执行一次。 */
    public synchronized BukkitTask runTask(Plugin plugin)
            throws IllegalArgumentException, IllegalStateException {
        checkNotYetScheduled();
        return setupTask(Bukkit.getScheduler().runTask(plugin, (Runnable) this));
    }

    /** 异步执行一次。 */
    public synchronized BukkitTask runTaskAsynchronously(Plugin plugin)
            throws IllegalArgumentException, IllegalStateException {
        checkNotYetScheduled();
        return setupTask(Bukkit.getScheduler().runTaskAsynchronously(plugin, (Runnable) this));
    }

    /** delay tick 后同步执行一次。 */
    public synchronized BukkitTask runTaskLater(Plugin plugin, long delay)
            throws IllegalArgumentException, IllegalStateException {
        checkNotYetScheduled();
        return setupTask(Bukkit.getScheduler().runTaskLater(plugin, (Runnable) this, delay));
    }

    /** delay tick 后异步执行一次。 */
    public synchronized BukkitTask runTaskLaterAsynchronously(Plugin plugin, long delay)
            throws IllegalArgumentException, IllegalStateException {
        checkNotYetScheduled();
        return setupTask(
                Bukkit.getScheduler().runTaskLaterAsynchronously(plugin, (Runnable) this, delay));
    }

    /** delay tick 后首次、之后每 period tick 同步执行。 */
    public synchronized BukkitTask runTaskTimer(Plugin plugin, long delay, long period)
            throws IllegalArgumentException, IllegalStateException {
        checkNotYetScheduled();
        return setupTask(
                Bukkit.getScheduler().runTaskTimer(plugin, (Runnable) this, delay, period));
    }

    /** delay tick 后首次、之后每 period tick 异步执行。 */
    public synchronized BukkitTask runTaskTimerAsynchronously(Plugin plugin, long delay, long period)
            throws IllegalArgumentException, IllegalStateException {
        checkNotYetScheduled();
        return setupTask(
                Bukkit.getScheduler().runTaskTimerAsynchronously(plugin, (Runnable) this,
                        delay, period));
    }

    /**
     * 本任务 id。
     *
     * @throws IllegalStateException 尚未调度
     */
    public synchronized int getTaskId() throws IllegalStateException {
        checkScheduled();
        return task.getTaskId();
    }

    private void checkScheduled() {
        if (task == null) {
            throw new IllegalStateException("Not scheduled yet");
        }
    }

    private void checkNotYetScheduled() {
        if (task != null) {
            throw new IllegalStateException("Already scheduled as " + task.getTaskId());
        }
    }

    private BukkitTask setupTask(final BukkitTask scheduled) {
        this.task = scheduled;
        return scheduled;
    }
}
