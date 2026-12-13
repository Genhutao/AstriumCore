package com.mcchajian.rt.scheduler;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.TreeSet;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.Future;
import java.util.concurrent.FutureTask;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.logging.Level;
import java.util.logging.Logger;

import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitRunnable;
import org.bukkit.scheduler.BukkitScheduler;
import org.bukkit.scheduler.BukkitTask;
import org.bukkit.scheduler.BukkitWorker;

/**
 * 真实 {@link BukkitScheduler} 实现（替代 codegen 生成壳）。
 *
 * <h2>线程模型</h2>
 * <ul>
 *   <li><b>同步任务</b>：只由宿主 tick 驱动 —— {@code Bootstrap.onTick} 每 tick 调
 *       {@link #tick(long)}，任务体在 tick 线程内联执行。调度器内部状态（有序集/存活表）
 *       由一把私有锁保护，任务体执行时<b>不持锁</b>（避免插件在任务里阻塞异步结果造成死锁）。</li>
 *   <li><b>异步任务</b>：到期的异步任务被投递到 <b>有界队列</b> 的
 *       {@link ThreadPoolExecutor}，在线程名 {@code mcchajian-task-N} 的工作线程执行
 *       （daemon，避免 JVM 退出被残留线程拖住）；关闭时 {@code shutdown()} +
 *       {@code awaitTermination} 优雅停止，超时才 {@code shutdownNow()}。</li>
 * </ul>
 *
 * <h2>调度语义（对齐 Paper 1.21 的 CraftScheduler）</h2>
 * <ul>
 *   <li>{@code runTask} = delay 0：<b>下个 tick</b>执行（插件在 onEnable/监听器里调度时，
 *       当前 tick 的调度器阶段已过）；</li>
 *   <li>{@code runTaskLater(delay)}：在 {@code 调度时 currentTick + delay} 执行；</li>
 *   <li>{@code runTaskTimer(delay, period)}：首次 {@code currentTick + delay}，
 *       之后每次在 {@code 执行 tick + period}（同 CraftScheduler，不累积漂移）；</li>
 *   <li>周期归一化：{@code 0 -> 1}、{@code < -1 -> -1}（{@code -1} = 不重复）；</li>
 *   <li>负 delay 归一化为 0；</li>
 *   <li>任务抛 {@link Throwable}：记 SEVERE 日志（含任务 id / 插件名）+ <b>取消该任务</b>，
 *       宿主 tick 循环继续（不崩服务器）；</li>
 *   <li>插件 disable：该插件所有任务取消（排队 + 已派发打标记）；调度器关闭：取消所有
 *       <b>排队中</b>任务，已投递线程池的任务按 ThreadPoolExecutor 契约执行完（优雅停止）；
 *       即使取消被漏掉，到期任务在派发前
 *       还会检查 {@code owner.isEnabled()}，已 disable 插件的任务直接丢弃（不执行）；</li>
 *   <li>旧 API（{@code scheduleSyncDelayedTask(Runnable...)} / {@code scheduleSyncRepeatingTask}
 *       / {@code scheduleAsync*DelayedTask}）返回任务 id；{@link BukkitRunnable} 版旧重载
 *       与 Paper 实现一致地抛 {@link UnsupportedOperationException}（引导使用
 *       {@code BukkitRunnable#runTask*}）。</li>
 * </ul>
 *
 * <h2>复杂度</h2>
 * <p>任务按 {@code (nextRunTick, id)} 存在 {@link TreeSet} 中：每 tick 只有
 * {@code O(1)}+ 一次 {@code first()} 判断队头是否到期，到期的才 {@code pollFirst()}
 * （{@code O(log n)}），<b>不扫全表</b>。1000 个任务在册、无任务到期时每 tick 开销
 * 由 {@code SchedulerSelfTest} 实测（远低于 1 µs）。
 */
public final class McScheduler implements BukkitScheduler {

    // ------------------------------------------------------------------ 常量 / 单例

    /** 异步工作线程名前缀（诊断/测试据此判断"非 tick 线程"）。 */
    public static final String ASYNC_THREAD_PREFIX = "mcchajian-task-";

    /** 异步任务队列容量（有界：超出即拒绝并记 SEVERE，不无界堆积）。 */
    public static final int ASYNC_QUEUE_CAPACITY = 4096;

    /** 关闭时等待工作线程结束的上限（毫秒）；超时后 strong shutdown。 */
    private static final long SHUTDOWN_WAIT_MS = 5000L;

    /** 工作线程序号（命名用）。 */
    private static final AtomicInteger THREAD_SEQ = new AtomicInteger(1);

    /** 全局单例（{@code Server.getScheduler()} 返回它；{@code Bootstrap.start} 会 reset）。 */
    private static volatile McScheduler instance;

    /**
     * 当前进程的调度器单例（不存在则创建；创建不启动任何线程、不打印任何东西）。
     *
     * @return 非 null 单例
     */
    public static McScheduler instance() {
        McScheduler s = instance;
        if (s == null) {
            synchronized (McScheduler.class) {
                s = instance;
                if (s == null) {
                    s = new McScheduler();
                    instance = s;
                }
            }
        }
        return s;
    }

    /**
     * 复位单例（{@code Bootstrap.start} 用）：先优雅关闭旧实例（取消全部任务 + 停线程池），
     * 再安装新实例。默认运行（无插件）时旧实例不存在，等价 no-op。
     */
    public static synchronized void reset() {
        final McScheduler old = instance;
        if (old != null) {
            old.shutdown();
        }
        instance = new McScheduler();
    }

    /**
     * 取消某插件的全部任务（若调度器尚未创建则 no-op）。
     *
     * <p>供 {@code PluginLoader.disableAll} 在插件 disable 时调用；不触发调度器创建，
     * 保证默认运行（无插件）零输出/零副作用。
     *
     * @param plugin 目标插件（null = no-op）
     */
    public static void cancelPluginTasks(final Plugin plugin) {
        final McScheduler s = instance;
        if (s != null && plugin != null) {
            s.cancelTasks(plugin);
        }
    }

    // ------------------------------------------------------------------ 状态

    /** 内部状态锁：保护 {@link #pending} / {@link #live} / {@link #currentTick} / id 分配。 */
    private final Object lock = new Object();

    /** 到期待执行任务（按 nextRunTick, id 有序）。 */
    private final TreeSet<McTask> pending = new TreeSet<McTask>(McTask.ORDER);

    /** 存活任务 id → 任务（排队中或运行中；结束/取消后移除）。 */
    private final HashMap<Integer, McTask> live = new HashMap<Integer, McTask>();

    /** 正在工作线程执行的异步任务 id → 线程视图（并发只读快照用）。 */
    private final ConcurrentHashMap<Integer, McWorker> workers =
            new ConcurrentHashMap<Integer, McWorker>();

    /** 任务 id 分配器（从 1 开始，同 CraftScheduler.START_ID）。 */
    private final AtomicInteger ids = new AtomicInteger(1);

    /** 当前 tick 序号：-1 = 尚未跑过任何 tick（插件在启动期调度的任务因此落在 tick 0）。 */
    private volatile long currentTick = -1L;

    /** 当前正在 tick 线程执行的同步任务（{@link #isCurrentlyRunning(int)} 用）。 */
    private volatile McTask currentSyncTask;

    /** 异步线程池（懒创建：只有第一个异步任务才建线程池）。 */
    private volatile ThreadPoolExecutor executor;

    /** 是否已关闭（关闭后不再接受新任务、不再 tick）。 */
    private volatile boolean shutdown;

    /** 兜底 logger（插件自己的 logger 取不到时用）。 */
    private final Logger fallbackLogger = Logger.getLogger("mcchajian");

    /** 创建一个独立调度器（生产路径请用 {@link #instance()}；自检/测试可独立实例化）。 */
    public McScheduler() {
    }

    // ------------------------------------------------------------------ tick 驱动

    /**
     * 由宿主每 tick 调用一次：推进内部 tick 序号并执行所有到期任务。
     *
     * <p>只处理 {@code nextRunTick <= tickIndex} 的任务；反复取队头直到队头未到期。
     * 关闭后调用为 no-op。
     *
     * @param tickIndex 宿主 tick 序号（0 起，与 {@code Bootstrap.onTick} 的 tick 参数一致）
     */
    public void tick(final long tickIndex) {
        if (shutdown) {
            return;
        }
        while (true) {
            final McTask task;
            synchronized (lock) {
                currentTick = tickIndex;
                if (shutdown) {
                    return;
                }
                task = pollDueLocked(tickIndex);
            }
            if (task == null) {
                return;
            }
            process(task);
        }
    }

    /** 当前 tick 序号（-1 = 尚未跑过 tick）。诊断/自检用。 */
    public long getCurrentTick() {
        return currentTick;
    }

    /** 调度器是否已关闭。 */
    public boolean isShutdown() {
        return shutdown;
    }

    /** 在锁内取一个到期任务；无到期任务返回 null。 */
    private McTask pollDueLocked(final long tickIndex) {
        if (pending.isEmpty()) {
            return null;
        }
        final McTask head = pending.first();
        if (head.nextRunTick > tickIndex) {
            return null;
        }
        pending.pollFirst();
        return head;
    }

    /** 派发一个到期任务：同步内联 / 异步投递；已 disable 插件的任务直接丢弃。 */
    private void process(final McTask task) {
        if (task.cancelled) {
            return;
        }
        if (!isOwnerEnabled(task.owner)) {
            // 插件已 disable：任务不该再跑（正常路径已在 disable 时 cancelTasks，这里是兜底）
            cancelQuietly(task);
            return;
        }
        if (task.async) {
            dispatchAsync(task);
        } else {
            runSync(task);
        }
    }

    /** 同步任务：在 tick 线程内联执行；异常 → 日志 + 取消；周期任务在结束后重新入队。 */
    private void runSync(final McTask task) {
        if (task.cancelled) {
            removeLive(task);
            return;
        }
        currentSyncTask = task;
        try {
            task.runTask();
        } catch (final Throwable t) {
            logTaskException(task, t);
            cancelQuietly(task);
            return;
        } finally {
            currentSyncTask = null;
        }
        finishTask(task);
    }

    /** 异步任务：投递到有界线程池（队列满 → 记日志 + 取消，不无界堆积）。 */
    private void dispatchAsync(final McTask task) {
        final ThreadPoolExecutor pool;
        synchronized (lock) {
            if (shutdown || task.cancelled) {
                live.remove(task.id);
                return;
            }
            pool = executorLocked();
        }
        try {
            pool.execute(new Runnable() {
                @Override
                public void run() {
                    runAsync(task);
                }
            });
        } catch (final RejectedExecutionException rejected) {
            fallbackLogger.log(Level.SEVERE,
                    "Task #" + task.id + " for " + ownerName(task.owner)
                            + " rejected: async scheduler queue is full (capacity="
                            + ASYNC_QUEUE_CAPACITY + ')',
                    rejected);
            cancelQuietly(task);
        }
    }

    /** 工作线程里的异步任务体：异常 → 日志 + 取消；周期任务在结束后重新入队。 */
    private void runAsync(final McTask task) {
        // 注意：这里不检查 scheduler.shutdown —— 任务一旦被线程池接受就必须执行完
        //（ThreadPoolExecutor.shutdown 的契约）；关闭只会取消"尚未派发"的排队任务。
        if (task.cancelled) {
            removeLive(task);
            return;
        }
        workers.put(task.id, new McWorker(task, Thread.currentThread()));
        try {
            task.runTask();
        } catch (final Throwable t) {
            logTaskException(task, t);
            cancelQuietly(task);
            return;
        } finally {
            workers.remove(task.id);
        }
        finishTask(task);
    }

    /**
     * 任务体执行完（无异常）后的收尾：周期任务按 {@code 执行 tick + period} 重新入队，
     * 否则从存活表移除（{@code isQueued=false}，但 {@code isCancelled()} 仍为 false，同 Bukkit）。
     */
    private void finishTask(final McTask task) {
        synchronized (lock) {
            if (shutdown || task.cancelled) {
                live.remove(task.id);
                return;
            }
            if (task.periodTicks > 0) {
                task.nextRunTick = currentTick + task.periodTicks;
                pending.add(task);
            } else {
                live.remove(task.id);
            }
        }
    }

    /**
     * 取消并清理一个（已出队/已判定的）任务：置取消标记、从存活表移除。
     * 任务此刻不在 pending 里（已由 {@link #pollDueLocked} 取出或从未入队）。
     */
    private void cancelQuietly(final McTask task) {
        synchronized (lock) {
            markCancelledLocked(task);
            live.remove(task.id);
            pending.remove(task);
        }
    }

    /** 同时终结尚未开始的 Future，并唤醒等待 get() 的调用方。 */
    private void markCancelledLocked(final McTask task) {
        task.cancelled = true;
        final SyncFuture<?> future = task.syncFuture();
        if (future != null) {
            future.cancelBeforeStart();
        }
    }

    /** 从存活表移除（不置取消标记）。 */
    private void removeLive(final McTask task) {
        synchronized (lock) {
            live.remove(task.id);
        }
    }

    // ------------------------------------------------------------------ 调度入口

    @Override
    public BukkitTask runTask(final Plugin plugin, final Runnable task) {
        return schedule(plugin, task, 0L, McTask.NO_REPEATING, false);
    }

    @Override
    public void runTask(final Plugin plugin, final Consumer<? super BukkitTask> task) {
        scheduleConsumer(plugin, task, 0L, McTask.NO_REPEATING, false);
    }

    @Override
    @Deprecated
    public BukkitTask runTask(final Plugin plugin, final BukkitRunnable task) {
        throw new UnsupportedOperationException("Use BukkitRunnable#runTask(Plugin)");
    }

    @Override
    public BukkitTask runTaskAsynchronously(final Plugin plugin, final Runnable task) {
        return schedule(plugin, task, 0L, McTask.NO_REPEATING, true);
    }

    @Override
    public void runTaskAsynchronously(final Plugin plugin, final Consumer<? super BukkitTask> task) {
        scheduleConsumer(plugin, task, 0L, McTask.NO_REPEATING, true);
    }

    @Override
    @Deprecated
    public BukkitTask runTaskAsynchronously(final Plugin plugin, final BukkitRunnable task) {
        throw new UnsupportedOperationException("Use BukkitRunnable#runTaskAsynchronously(Plugin)");
    }

    @Override
    public BukkitTask runTaskLater(final Plugin plugin, final Runnable task, final long delay) {
        return schedule(plugin, task, delay, McTask.NO_REPEATING, false);
    }

    @Override
    public void runTaskLater(final Plugin plugin, final Consumer<? super BukkitTask> task,
                             final long delay) {
        scheduleConsumer(plugin, task, delay, McTask.NO_REPEATING, false);
    }

    @Override
    @Deprecated
    public BukkitTask runTaskLater(final Plugin plugin, final BukkitRunnable task,
                                   final long delay) {
        throw new UnsupportedOperationException("Use BukkitRunnable#runTaskLater(Plugin, long)");
    }

    @Override
    public BukkitTask runTaskLaterAsynchronously(final Plugin plugin, final Runnable task,
                                                 final long delay) {
        return schedule(plugin, task, delay, McTask.NO_REPEATING, true);
    }

    @Override
    public void runTaskLaterAsynchronously(final Plugin plugin,
                                           final Consumer<? super BukkitTask> task,
                                           final long delay) {
        scheduleConsumer(plugin, task, delay, McTask.NO_REPEATING, true);
    }

    @Override
    @Deprecated
    public BukkitTask runTaskLaterAsynchronously(final Plugin plugin, final BukkitRunnable task,
                                                 final long delay) {
        throw new UnsupportedOperationException(
                "Use BukkitRunnable#runTaskLaterAsynchronously(Plugin, long)");
    }

    @Override
    public BukkitTask runTaskTimer(final Plugin plugin, final Runnable task,
                                   final long delay, final long period) {
        return schedule(plugin, task, delay, normalizePeriod(period), false);
    }

    @Override
    public void runTaskTimer(final Plugin plugin, final Consumer<? super BukkitTask> task,
                             final long delay, final long period) {
        scheduleConsumer(plugin, task, delay, normalizePeriod(period), false);
    }

    @Override
    @Deprecated
    public BukkitTask runTaskTimer(final Plugin plugin, final BukkitRunnable task,
                                   final long delay, final long period) {
        throw new UnsupportedOperationException("Use BukkitRunnable#runTaskTimer(Plugin, long, long)");
    }

    @Override
    public BukkitTask runTaskTimerAsynchronously(final Plugin plugin, final Runnable task,
                                                 final long delay, final long period) {
        return schedule(plugin, task, delay, normalizePeriod(period), true);
    }

    @Override
    public void runTaskTimerAsynchronously(final Plugin plugin,
                                           final Consumer<? super BukkitTask> task,
                                           final long delay, final long period) {
        scheduleConsumer(plugin, task, delay, normalizePeriod(period), true);
    }

    @Override
    @Deprecated
    public BukkitTask runTaskTimerAsynchronously(final Plugin plugin, final BukkitRunnable task,
                                                 final long delay, final long period) {
        throw new UnsupportedOperationException(
                "Use BukkitRunnable#runTaskTimerAsynchronously(Plugin, long, long)");
    }

    // ---------------------------------------------------------------- 旧 API（Runnable 版）

    @Override
    @Deprecated
    public int scheduleSyncDelayedTask(final Plugin plugin, final Runnable task,
                                       final long delay) {
        return runTaskLater(plugin, task, delay).getTaskId();
    }

    @Override
    @Deprecated
    public int scheduleSyncDelayedTask(final Plugin plugin, final BukkitRunnable task,
                                       final long delay) {
        throw new UnsupportedOperationException("Use BukkitRunnable#runTaskLater(Plugin, long)");
    }

    @Override
    @Deprecated
    public int scheduleSyncDelayedTask(final Plugin plugin, final Runnable task) {
        return runTask(plugin, task).getTaskId();
    }

    @Override
    @Deprecated
    public int scheduleSyncDelayedTask(final Plugin plugin, final BukkitRunnable task) {
        throw new UnsupportedOperationException("Use BukkitRunnable#runTask(Plugin)");
    }

    @Override
    @Deprecated
    public int scheduleSyncRepeatingTask(final Plugin plugin, final Runnable task,
                                         final long delay, final long period) {
        return runTaskTimer(plugin, task, delay, period).getTaskId();
    }

    @Override
    @Deprecated
    public int scheduleSyncRepeatingTask(final Plugin plugin, final BukkitRunnable task,
                                         final long delay, final long period) {
        throw new UnsupportedOperationException(
                "Use BukkitRunnable#runTaskTimer(Plugin, long, long)");
    }

    @Override
    @Deprecated
    public int scheduleAsyncDelayedTask(final Plugin plugin, final Runnable task,
                                        final long delay) {
        return runTaskLaterAsynchronously(plugin, task, delay).getTaskId();
    }

    @Override
    @Deprecated
    public int scheduleAsyncDelayedTask(final Plugin plugin, final Runnable task) {
        return runTaskAsynchronously(plugin, task).getTaskId();
    }

    @Override
    @Deprecated
    public int scheduleAsyncRepeatingTask(final Plugin plugin, final Runnable task,
                                          final long delay, final long period) {
        return runTaskTimerAsynchronously(plugin, task, delay, period).getTaskId();
    }

    // ------------------------------------------------------------------ Future / Executor

    @Override
    public <T> Future<T> callSyncMethod(final Plugin plugin, final Callable<T> task) {
        if (plugin == null) {
            throw new IllegalArgumentException("Plugin cannot be null");
        }
        if (task == null) {
            throw new IllegalArgumentException("Task cannot be null");
        }
        if (!plugin.isEnabled()) {
            throw disabledPluginError();
        }
        final SyncFuture<T> future = new SyncFuture<T>(lock, task);
        // 只跑一次、不重复：与 CraftFuture（period = NO_REPEATING）一致；在 tick 线程执行。
        handle(McTask.ofRunnable(this, nextId(), plugin, future, McTask.NO_REPEATING, false),
                0L);
        return future;
    }

    /** Scheduler 仅取消还未开始的 callable，不中断 tick 线程。 */
    static final class SyncFuture<T> extends FutureTask<T> {
        private final Object schedulerLock;
        private boolean started;

        SyncFuture(final Object schedulerLock, final Callable<T> callable) {
            super(callable);
            this.schedulerLock = schedulerLock;
        }

        @Override
        public void run() {
            synchronized (schedulerLock) {
                if (isCancelled()) {
                    return;
                }
                started = true;
            }
            super.run();
        }

        /** 调用方持有 schedulerLock。 */
        void cancelBeforeStart() {
            if (!started) {
                super.cancel(false);
            }
        }
    }

    @Override
    public Executor getMainThreadExecutor(final Plugin plugin) {
        if (plugin == null) {
            throw new IllegalArgumentException("Plugin cannot be null");
        }
        return new Executor() {
            @Override
            public void execute(final Runnable command) {
                if (command == null) {
                    throw new IllegalArgumentException("Command cannot be null");
                }
                runTask(plugin, command);
            }
        };
    }

    // ------------------------------------------------------------------ 取消 / 查询

    @Override
    public void cancelTask(final int taskId) {
        if (taskId <= 0) {
            return;
        }
        synchronized (lock) {
            final McTask task = live.remove(taskId);
            if (task == null) {
                return; // 已结束 / 未知 id：无操作（Bukkit 语义）
            }
            markCancelledLocked(task);
            pending.remove(task);
        }
    }

    @Override
    public void cancelTasks(final Plugin plugin) {
        if (plugin == null) {
            throw new IllegalArgumentException("Cannot cancel tasks of null plugin");
        }
        synchronized (lock) {
            // live 同时覆盖待执行和已出队任务，取消时不中断已经开始的任务。
            final Iterator<McTask> tasks = live.values().iterator();
            while (tasks.hasNext()) {
                final McTask task = tasks.next();
                if (sameOwner(task.owner, plugin)) {
                    markCancelledLocked(task);
                    pending.remove(task);
                    tasks.remove();
                }
            }
        }
    }

    @Override
    public boolean isCurrentlyRunning(final int taskId) {
        if (taskId <= 0) {
            return false;
        }
        final McTask sync = currentSyncTask;
        if (sync != null && sync.id == taskId) {
            return true;
        }
        return workers.containsKey(taskId);
    }

    @Override
    public boolean isQueued(final int taskId) {
        if (taskId <= 0) {
            return false;
        }
        synchronized (lock) {
            final McTask task = live.get(taskId);
            return task != null && !task.cancelled && pending.contains(task);
        }
    }

    @Override
    public List<BukkitWorker> getActiveWorkers() {
        return new ArrayList<BukkitWorker>(workers.values());
    }

    @Override
    public List<BukkitTask> getPendingTasks() {
        synchronized (lock) {
            return new ArrayList<BukkitTask>(pending);
        }
    }

    // ------------------------------------------------------------------ 关闭

    /**
     * 优雅关闭：取消排队任务和尚未开始的同步 Future，然后停止异步线程池：
     * {@code shutdown()} → 等待<b>已投递</b>的工作线程跑完（上限 5s）→ 超时才
     * {@code shutdownNow()}。所以"已交付给线程池、正在/即将执行"的任务不会被丢弃
     * （{@link ThreadPoolExecutor#shutdown()} 的契约就是执行已提交任务），这也满足
     * "关闭时线程池优雅停止、不泄漏线程"。
     *
     * <p>幂等；默认运行（从未创建过线程池）时只清空队列，不产生任何线程/输出。
     */
    public void shutdown() {
        final ThreadPoolExecutor pool;
        synchronized (lock) {
            if (shutdown) {
                return;
            }
            shutdown = true;
            for (final McTask task : pending) {
                markCancelledLocked(task);
                live.remove(task.id);
            }
            pending.clear();
            // 取出队头与启动 callable 之间可以插入 shutdown；此时任务只在 live 里。
            final Iterator<McTask> dispatched = live.values().iterator();
            while (dispatched.hasNext()) {
                final McTask task = dispatched.next();
                if (!task.async) {
                    markCancelledLocked(task);
                    dispatched.remove();
                }
            }
            pool = executor;
            executor = null;
        }
        if (pool == null) {
            return;
        }
        pool.shutdown();
        try {
            if (!pool.awaitTermination(SHUTDOWN_WAIT_MS, TimeUnit.MILLISECONDS)) {
                fallbackLogger.warning("Async scheduler did not terminate in "
                        + SHUTDOWN_WAIT_MS + "ms; forcing shutdownNow()");
                pool.shutdownNow();
                if (!pool.awaitTermination(SHUTDOWN_WAIT_MS, TimeUnit.MILLISECONDS)) {
                    fallbackLogger.severe("Async scheduler worker threads did not terminate");
                }
            }
        } catch (final InterruptedException interrupted) {
            pool.shutdownNow();
            Thread.currentThread().interrupt();
        }
        // 线程池已终止：清掉任何残留的存活记录（被 shutdownNow 打断的任务不会再续期）
        synchronized (lock) {
            for (final McTask task : live.values()) {
                task.cancelled = true;
            }
            live.clear();
        }
        workers.clear();
    }

    // ------------------------------------------------------------------ 内部：建任务 / 入队

    /** 调度一个 {@link Runnable} 任务（同步/异步、一次/周期）。 */
    private BukkitTask schedule(final Plugin plugin, final Runnable task, final long delay,
                                final long periodTicks, final boolean async) {
        validate(plugin, task);
        final McTask scheduled = McTask.ofRunnable(this, nextId(), plugin, task,
                periodTicks, async);
        handle(scheduled, delay);
        return scheduled;
    }

    /** 调度一个 {@link Consumer} 任务（执行时把任务句柄交给 consumer）。 */
    private void scheduleConsumer(final Plugin plugin, final Consumer<? super BukkitTask> task,
                                  final long delay, final long periodTicks, final boolean async) {
        validate(plugin, task);
        final McTask scheduled = McTask.ofConsumer(this, nextId(), plugin, task,
                periodTicks, async);
        handle(scheduled, delay);
    }

    /** 入队：nextRunTick = currentTick + delay（delay 负值归一化 0）。 */
    private void handle(final McTask task, final long delay) {
        synchronized (lock) {
            if (shutdown) {
                throw new IllegalStateException(
                        "not implemented: task registration after scheduler shutdown");
            }
            // JavaPlugin.isEnabled() 是 volatile 字段的 final 读取，不会在锁内调用插件代码。
            // 初始化校验之后，disable 可能已清空队列，不能再把该插件的任务加回去。
            if (task.owner instanceof JavaPlugin javaPlugin && !javaPlugin.isEnabled()) {
                throw disabledPluginError();
            }
            task.nextRunTick = currentTick + Math.max(0L, delay);
            live.put(task.id, task);
            pending.add(task);
        }
    }

    /** 分配任务 id（加锁避免与存活任务冲突；同 CraftScheduler 的 nextId 去重）。 */
    private int nextId() {
        synchronized (lock) {
            int id;
            do {
                id = ids.getAndIncrement();
                if (id <= 0) {
                    ids.set(1);
                    id = 1;
                }
            } while (live.containsKey(id));
            return id;
        }
    }

    /** Bukkit 语义校验：plugin 非 null、任务非 null、插件处于 enabled。 */
    private void validate(final Plugin plugin, final Object task) {
        if (plugin == null) {
            throw new IllegalArgumentException("Plugin cannot be null");
        }
        if (task == null) {
            throw new IllegalArgumentException("Task cannot be null");
        }
        if (!plugin.isEnabled()) {
            throw disabledPluginError();
        }
    }

    /**
     * 插件 disabled 时注册任务的异常。
     *
     * <p><b>已知偏差</b>：Paper 抛 {@code org.bukkit.plugin.IllegalPluginAccessException}，
     * 但本仓该类的生成壳只有一个 {@code throw UOE} 的无参构造器（不能带 message 构造），
     * 且 {@code java/rt/src/org/bukkit/plugin/**} 不在本任务写域内，故用
     * {@link IllegalStateException}（同为 RuntimeException，message 逐字保留）。
     */
    private static IllegalStateException disabledPluginError() {
        return new IllegalStateException("Plugin attempted to register task while disabled");
    }

    /** 周期归一化（同 CraftScheduler）：0 -> 1；< -1 -> -1（不重复）。 */
    private static long normalizePeriod(final long period) {
        if (period == 0L) {
            return 1L;
        }
        return (period < McTask.NO_REPEATING) ? McTask.NO_REPEATING : period;
    }

    // ------------------------------------------------------------------ 内部：线程池 / 日志

    /** 懒创建有界异步线程池（必须在 {@link #lock} 内调用）。 */
    private ThreadPoolExecutor executorLocked() {
        if (executor == null) {
            final int cores = Math.max(2, Math.min(8, Runtime.getRuntime().availableProcessors()));
            final ThreadFactory factory = new ThreadFactory() {
                @Override
                public Thread newThread(final Runnable runnable) {
                    final Thread thread = new Thread(runnable,
                            ASYNC_THREAD_PREFIX + THREAD_SEQ.getAndIncrement());
                    thread.setDaemon(true);
                    thread.setUncaughtExceptionHandler(new Thread.UncaughtExceptionHandler() {
                        @Override
                        public void uncaughtException(final Thread failed, final Throwable error) {
                            fallbackLogger.log(Level.SEVERE,
                                    "Uncaught exception in async scheduler worker "
                                            + failed.getName(), error);
                        }
                    });
                    return thread;
                }
            };
            executor = new ThreadPoolExecutor(cores, cores, 0L, TimeUnit.MILLISECONDS,
                    new ArrayBlockingQueue<Runnable>(ASYNC_QUEUE_CAPACITY), factory,
                    new ThreadPoolExecutor.AbortPolicy());
        }
        return executor;
    }

    /** 任务异常：记到插件自己的 logger（取不到则兜底 logger），含任务 id 与插件名。 */
    private void logTaskException(final McTask task, final Throwable error) {
        final String message = "Task #" + task.id + " for " + ownerName(task.owner)
                + " generated an exception";
        Logger logger = null;
        final Plugin owner = task.owner;
        if (owner != null) {
            try {
                logger = owner.getLogger();
            } catch (final Throwable ignored) {
                // 插件 logger 不可用 -> 兜底 logger（绝不因日志失败而影响 tick 循环）
            }
        }
        (logger != null ? logger : fallbackLogger).log(Level.SEVERE, message, error);
    }

    /** 插件名（诊断用；getName 抛异常时退回类名，永不抛）。 */
    static String ownerName(final Plugin plugin) {
        if (plugin == null) {
            return "null";
        }
        try {
            final String name = plugin.getName();
            return (name != null) ? name : plugin.getClass().getName();
        } catch (final Throwable ignored) {
            return plugin.getClass().getName();
        }
    }

    /** 插件是否 enabled（取不到状态时按 enabled 处理：宁可跑也不误杀）。 */
    private static boolean isOwnerEnabled(final Plugin plugin) {
        if (plugin == null) {
            return true;
        }
        try {
            return plugin.isEnabled();
        } catch (final Throwable ignored) {
            return true;
        }
    }

    /** 任务归属判定（同一插件实例；代理/不同包装用 equals 兜底）。 */
    private static boolean sameOwner(final Plugin a, final Plugin b) {
        return a == b || (a != null && a.equals(b));
    }
}
