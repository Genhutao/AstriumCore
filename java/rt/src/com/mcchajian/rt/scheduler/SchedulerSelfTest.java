package com.mcchajian.rt.scheduler;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.Callable;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Logger;

import org.bukkit.Bukkit;
import org.bukkit.plugin.Plugin;
import org.bukkit.scheduler.BukkitRunnable;
import org.bukkit.scheduler.BukkitTask;
import org.bukkit.scheduler.BukkitWorker;

/**
 * 调度器自检（独立 JVM 入口 + 可在宿主内调用的 {@link #run()}）。
 *
 * <p>用法（仓库根）：
 * <pre>
 *   java -cp "java/rt/build/classes;$(deps)" com.mcchajian.rt.scheduler.SchedulerSelfTest
 * </pre>
 * 输出 {@code [sched] selftest NN <名称> PASS|FAIL (detail)}，末行
 * {@code [sched] selftest RESULT: PASS (n/n, Xms)}；失败返回非 0 退出码。
 *
 * <p>覆盖：runTask 下 tick、runTaskLater(20)、runTaskTimer(0,5) 周期、取消、
 * cancelTasks(plugin)、异步线程名/延迟异步/isCurrentlyRunning/getActiveWorkers、
 * 异常 → 日志 + 取消 + 服务器继续、旧 API、Consumer API、BukkitRunnable、disabled 插件拒绝、
 * 关闭（取消 + 线程池优雅停止 + 无泄漏线程）、Server/Bukkit 门面、1000 任务每 tick 开销。
 */
public final class SchedulerSelfTest {

    private static int passed;
    private static int failed;

    private SchedulerSelfTest() {
    }

    /** 独立 JVM 入口。 */
    public static void main(final String[] args) {
        // BukkitRunnable / Bukkit.getScheduler 需要已注入 Server；McServer 构造器只在
        // 显式设置 MCCHAJIAN_RECIPE_SELFTEST=1 时才做配方自检，默认零副作用。
        Bukkit.setServer(new com.mcchajian.rt.bukkit.McServer(null, "sched-selftest"));
        final int failures = run();
        System.exit(failures == 0 ? 0 : 1);
    }

    /**
     * 跑全部用例。
     *
     * @return 失败项数（0 = 全 PASS）
     */
    public static int run() {
        passed = 0;
        failed = 0;
        final long started = System.nanoTime();
        System.out.println("[sched] selftest begin (McScheduler)");

        testRunTaskNextTick();
        testRunTaskLater();
        testRunTaskTimer();
        testCancelTask();
        testCancelTasksByPlugin();
        testAsync();
        testExceptionCancelsTask();
        testLegacyApiAndConsumer();
        testBukkitRunnable();
        testDisabledPluginRejected();
        testDisabledPluginTaskDropped();
        testCrossThreadScheduling();
        testShutdownAndThreadLeak();
        testServerFacade();
        testTickOverhead();
        testFutureCancellation();
        testShutdownAfterDequeue();
        testRunningFutureKeepsResult();

        final double ms = (System.nanoTime() - started) / 1e6;
        System.out.printf(Locale.ROOT, "[sched] selftest RESULT: %s (%d/%d, %.1fms)%n",
                (failed == 0) ? "PASS" : "FAIL", passed, passed + failed, ms);
        return failed;
    }

    // ================================================================== 用例

    /** 01：runTask 在下个 tick 执行（tick 号可观测）。 */
    private static void testRunTaskNextTick() {
        final McScheduler scheduler = new McScheduler();
        try {
            final Plugin plugin = plugin("t01", true);
            final long[] executedAt = {-1L};
            scheduler.tick(0L);
            final long scheduledAt = scheduler.getCurrentTick();
            scheduler.runTask(plugin, new Runnable() {
                @Override
                public void run() {
                    executedAt[0] = scheduler.getCurrentTick();
                }
            });
            scheduler.tick(1L);
            check("runTask next-tick", executedAt[0] == 1L,
                    "scheduled_tick=" + scheduledAt + " executed_tick=" + executedAt[0]
                            + " expected=1");
        } finally {
            scheduler.shutdown();
        }
    }

    /** 02：runTaskLater(20) 恰好在 +20 tick 执行。 */
    private static void testRunTaskLater() {
        final McScheduler scheduler = new McScheduler();
        try {
            final Plugin plugin = plugin("t02", true);
            final long[] executedAt = {-1L};
            scheduler.tick(0L);
            scheduler.runTaskLater(plugin, new Runnable() {
                @Override
                public void run() {
                    executedAt[0] = scheduler.getCurrentTick();
                }
            }, 20L);
            for (long t = 1L; t <= 19L; t++) {
                scheduler.tick(t);
            }
            final long atNineteen = executedAt[0];
            scheduler.tick(20L);
            check("runTaskLater(20)", atNineteen == -1L && executedAt[0] == 20L,
                    "scheduled_tick=0 at_tick19=" + atNineteen + " executed_tick="
                            + executedAt[0] + " expected=20");
        } finally {
            scheduler.shutdown();
        }
    }

    /** 03：runTaskTimer(0,5) 在 0,5,10,15 tick 执行。 */
    private static void testRunTaskTimer() {
        final McScheduler scheduler = new McScheduler();
        try {
            final Plugin plugin = plugin("t03", true);
            final List<Long> ticks = new ArrayList<Long>();
            scheduler.runTaskTimer(plugin, new Runnable() {
                @Override
                public void run() {
                    ticks.add(Long.valueOf(scheduler.getCurrentTick()));
                }
            }, 0L, 5L);
            for (long t = 0L; t <= 15L; t++) {
                scheduler.tick(t);
            }
            final boolean ok = ticks.size() == 4
                    && ticks.get(0).longValue() == 0L
                    && ticks.get(1).longValue() == 5L
                    && ticks.get(2).longValue() == 10L
                    && ticks.get(3).longValue() == 15L;
            check("runTaskTimer(0,5)", ok, "executed_ticks=" + joinTicks(ticks)
                    + " expected=0,5,10,15");
        } finally {
            scheduler.shutdown();
        }
    }

    /** 04：取消后不再执行（BukkitTask.cancel + cancelTask(id) 两条路径）。 */
    private static void testCancelTask() {
        final McScheduler scheduler = new McScheduler();
        try {
            final Plugin plugin = plugin("t04", true);
            final int[] counter = {0};
            final BukkitTask task = scheduler.runTaskTimer(plugin, new Runnable() {
                @Override
                public void run() {
                    counter[0]++;
                }
            }, 0L, 5L);
            scheduler.tick(0L);
            final int afterFirst = counter[0];
            task.cancel();
            final boolean queuedAfterCancel = scheduler.isQueued(task.getTaskId());
            scheduler.tick(5L);
            scheduler.tick(10L);

            // 第二条路径：scheduler.cancelTask(id)
            final int[] counter2 = {0};
            final BukkitTask task2 = scheduler.runTaskTimer(plugin, new Runnable() {
                @Override
                public void run() {
                    counter2[0]++;
                }
            }, 0L, 5L);
            scheduler.tick(11L);
            final int secondAfterFirst = counter2[0];
            scheduler.cancelTask(task2.getTaskId());
            scheduler.tick(16L);

            check("cancel stops repeats",
                    afterFirst == 1 && counter[0] == 1 && counter2[0] == secondAfterFirst
                            && !queuedAfterCancel && task.isCancelled() && task2.isCancelled(),
                    "cancel():runs=" + counter[0] + "(after_first=" + afterFirst
                            + ") cancelTask():runs=" + counter2[0] + "(after_first="
                            + secondAfterFirst + ") isQueued=false isCancelled=true");
        } finally {
            scheduler.shutdown();
        }
    }

    /** 05：cancelTasks(plugin) 清空该插件任务，其他插件任务不受影响。 */
    private static void testCancelTasksByPlugin() {
        final McScheduler scheduler = new McScheduler();
        try {
            final Plugin a = plugin("t05-a", true);
            final Plugin b = plugin("t05-b", true);
            final int[] runsA = {0};
            final int[] runsB = {0};
            scheduler.runTaskTimer(a, new Runnable() {
                @Override
                public void run() {
                    runsA[0]++;
                }
            }, 0L, 5L);
            final BukkitTask aDelayed = scheduler.runTaskLater(a, new Runnable() {
                @Override
                public void run() {
                    runsA[0]++;
                }
            }, 2L);
            scheduler.runTaskTimer(b, new Runnable() {
                @Override
                public void run() {
                    runsB[0]++;
                }
            }, 0L, 5L);

            scheduler.tick(0L);
            final int aBefore = runsA[0];
            final int bBefore = runsB[0];
            final int aPending = scheduler.getPendingTasks().size();
            scheduler.cancelTasks(a);
            final int aPendingAfter = scheduler.getPendingTasks().size();
            scheduler.tick(2L);
            scheduler.tick(5L);
            scheduler.tick(10L);

            check("cancelTasks(plugin)",
                    aBefore == 1 && runsA[0] == aBefore && bBefore == 1 && runsB[0] > bBefore
                            && aPendingAfter < aPending && !scheduler.isQueued(aDelayed.getTaskId())
                            && aDelayed.isCancelled(),
                    "a_runs=" + runsA[0] + "(before_cancel=" + aBefore + ") b_runs=" + runsB[0]
                            + "(before_cancel=" + bBefore + ") pending=" + aPending + "->"
                            + aPendingAfter);
        } finally {
            scheduler.shutdown();
        }
    }

    /** 06：异步任务在非 tick 线程（贴线程名）+ 延迟异步 + isCurrentlyRunning/getActiveWorkers。 */
    private static void testAsync() {
        final McScheduler scheduler = new McScheduler();
        try {
            final Plugin plugin = plugin("t06", true);
            final String mainThread = Thread.currentThread().getName();

            // 6a：异步任务在 mcchajian-task-N 线程执行
            final CountDownLatch latch = new CountDownLatch(1);
            final String[] asyncThread = {null};
            final long[] asyncTick = {-1L};
            scheduler.tick(0L);
            final BukkitTask asyncTask = scheduler.runTaskAsynchronously(plugin, new Runnable() {
                @Override
                public void run() {
                    asyncThread[0] = Thread.currentThread().getName();
                    asyncTick[0] = scheduler.getCurrentTick();
                    latch.countDown();
                }
            });
            scheduler.tick(1L);
            final boolean asyncDone = await(latch, 5000L);
            // 等 6a 的工作线程完全退出（否则下面 getActiveWorkers 可能同时看到两个任务）
            final boolean asyncDrained = awaitState(new Callable<Boolean>() {
                @Override
                public Boolean call() {
                    return Boolean.valueOf(!scheduler.isCurrentlyRunning(asyncTask.getTaskId()));
                }
            }, 5000L);
            final boolean asyncOk = asyncDone && asyncDrained
                    && asyncThread[0] != null
                    && !asyncThread[0].equals(mainThread)
                    && asyncThread[0].startsWith(McScheduler.ASYNC_THREAD_PREFIX)
                    && asyncTick[0] == 1L;

            // 6b：运行中的异步任务：isCurrentlyRunning / getActiveWorkers
            final CountDownLatch runningLatch = new CountDownLatch(1);
            final CountDownLatch releaseLatch = new CountDownLatch(1);
            final BukkitTask runningTask = scheduler.runTaskAsynchronously(plugin, new Runnable() {
                @Override
                public void run() {
                    runningLatch.countDown();
                    try {
                        releaseLatch.await(5L, TimeUnit.SECONDS);
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                    }
                }
            });
            scheduler.tick(2L);
            final boolean started = await(runningLatch, 5000L);
            final boolean runningNow = scheduler.isCurrentlyRunning(runningTask.getTaskId());
            final List<BukkitWorker> workers = scheduler.getActiveWorkers();
            final boolean workerListed = workers.size() == 1
                    && workers.get(0).getTaskId() == runningTask.getTaskId()
                    && workers.get(0).getThread() != null
                    && workers.get(0).getThread().getName()
                            .startsWith(McScheduler.ASYNC_THREAD_PREFIX);
            releaseLatch.countDown();
            final boolean stopped = awaitState(new Callable<Boolean>() {
                @Override
                public Boolean call() {
                    return Boolean.valueOf(!scheduler.isCurrentlyRunning(runningTask.getTaskId()));
                }
            }, 5000L);

            // 6c：延迟异步任务：delay=3 -> currentTick 2 + 3 = 5
            final CountDownLatch delayedLatch = new CountDownLatch(1);
            final long[] delayedTick = {-1L};
            final String[] delayedThread = {null};
            scheduler.runTaskLaterAsynchronously(plugin, new Runnable() {
                @Override
                public void run() {
                    delayedTick[0] = scheduler.getCurrentTick();
                    delayedThread[0] = Thread.currentThread().getName();
                    delayedLatch.countDown();
                }
            }, 3L);
            scheduler.tick(3L);
            scheduler.tick(4L);
            final long beforeDue = delayedTick[0];
            scheduler.tick(5L);
            final boolean delayedDone = await(delayedLatch, 5000L);
            final boolean delayedOk = delayedDone && beforeDue == -1L && delayedTick[0] == 5L
                    && delayedThread[0] != null
                    && delayedThread[0].startsWith(McScheduler.ASYNC_THREAD_PREFIX);

            check("async off-tick thread",
                    asyncOk && started && runningNow && workerListed && stopped && delayedOk,
                    "thread=" + asyncThread[0] + " main=" + mainThread + " async_tick="
                            + asyncTick[0] + " running_now=" + runningNow + " workers="
                            + workers.size() + " delayed_tick=" + delayedTick[0]
                            + " delayed_thread=" + delayedThread[0]);
        } finally {
            scheduler.shutdown();
        }
    }

    /** 07：任务抛异常 → 记日志 + 取消该任务，服务器（后续任务）继续。 */
    private static void testExceptionCancelsTask() {
        final McScheduler scheduler = new McScheduler();
        try {
            final Plugin plugin = plugin("t07", true);
            final int[] runs = {0};
            scheduler.tick(0L);
            final BukkitTask bad = scheduler.runTask(plugin, new Runnable() {
                @Override
                public void run() {
                    runs[0]++;
                    throw new IllegalStateException("boom-from-selftest");
                }
            });
            scheduler.tick(1L);
            final boolean cancelled = bad.isCancelled();
            final boolean notQueued = !scheduler.isQueued(bad.getTaskId());
            final boolean[] later = {false};
            scheduler.runTask(plugin, new Runnable() {
                @Override
                public void run() {
                    later[0] = true;
                }
            });
            scheduler.tick(2L);
            check("exception logged+cancelled", runs[0] == 1 && cancelled && notQueued && later[0],
                    "runs=" + runs[0] + " task_cancelled=" + cancelled + " isQueued=" + !notQueued
                            + " server_continued=" + later[0]
                            + " (异常日志见 stderr: Task #" + bad.getTaskId()
                            + " generated an exception)");
        } finally {
            scheduler.shutdown();
        }
    }

    /** 08：旧 API（scheduleSync*，返回 int id）+ Consumer 变体。 */
    @SuppressWarnings("deprecation")
    private static void testLegacyApiAndConsumer() {
        final McScheduler scheduler = new McScheduler();
        try {
            final Plugin plugin = plugin("t08", true);
            final long[] delayedAt = {-1L};
            final long[] nextAt = {-1L};
            final List<Long> repeating = new ArrayList<Long>();
            scheduler.tick(0L);
            final int delayedId = scheduler.scheduleSyncDelayedTask(plugin, new Runnable() {
                @Override
                public void run() {
                    delayedAt[0] = scheduler.getCurrentTick();
                }
            }, 2L);
            final int nextId = scheduler.scheduleSyncDelayedTask(plugin, new Runnable() {
                @Override
                public void run() {
                    nextAt[0] = scheduler.getCurrentTick();
                }
            });
            scheduler.tick(1L);
            scheduler.tick(2L);
            final int repeatingId = scheduler.scheduleSyncRepeatingTask(plugin, new Runnable() {
                @Override
                public void run() {
                    repeating.add(Long.valueOf(scheduler.getCurrentTick()));
                }
            }, 0L, 5L);
            scheduler.tick(3L);
            scheduler.tick(8L);
            scheduler.tick(13L);

            final int[] consumerId = {-1};
            final BukkitTask[] consumerHandle = {null};
            scheduler.runTask(plugin, new java.util.function.Consumer<BukkitTask>() {
                @Override
                public void accept(final BukkitTask task) {
                    consumerHandle[0] = task;
                    consumerId[0] = task.getTaskId();
                }
            });
            scheduler.tick(14L);

            check("legacy API + Consumer",
                    delayedId > 0 && nextId > 0 && repeatingId > 0
                            && delayedAt[0] == 2L && nextAt[0] == 1L
                            && repeating.size() == 3
                            && repeating.get(0).longValue() == 3L
                            && repeating.get(1).longValue() == 8L
                            && repeating.get(2).longValue() == 13L
                            && consumerHandle[0] != null && consumerId[0] == consumerHandle[0].getTaskId()
                            && consumerHandle[0].getOwner() == plugin
                            && consumerHandle[0].isSync(),
                    "delayedId=" + delayedId + "@tick" + delayedAt[0] + " nextId=" + nextId
                            + "@tick" + nextAt[0] + " repeatingId=" + repeatingId + "@ticks"
                            + joinTicks(repeating) + " consumerId=" + consumerId[0]);
        } finally {
            scheduler.shutdown();
        }
    }

    /** 09：BukkitRunnable（自调度 + getTaskId + cancel + 重复调度抛 ISE）。 */
    private static void testBukkitRunnable() {
        McScheduler.reset();
        final McScheduler scheduler = McScheduler.instance();
        try {
            final Plugin plugin = plugin("t09", true);
            final long[] firstAt = {-1L};
            final BukkitRunnable once = new BukkitRunnable() {
                @Override
                public void run() {
                    firstAt[0] = scheduler.getCurrentTick();
                }
            };
            final BukkitTask onceTask = once.runTaskLater(plugin, 2L);
            final boolean idMatches = once.getTaskId() == onceTask.getTaskId();
            scheduler.tick(0L);
            final boolean notYet = firstAt[0] == -1L;
            scheduler.tick(1L);
            final boolean ranOnce = firstAt[0] == 1L;
            final boolean notCancelledAfterRun = !once.isCancelled();
            boolean iseOnSecondSchedule = false;
            try {
                once.runTask(plugin);
            } catch (final IllegalStateException expected) {
                iseOnSecondSchedule = true;
            }

            final int[] repeatingRuns = {0};
            final BukkitRunnable repeating = new BukkitRunnable() {
                @Override
                public void run() {
                    repeatingRuns[0]++;
                }
            };
            repeating.runTaskTimer(plugin, 0L, 5L);
            scheduler.tick(2L);
            final int afterFirstRun = repeatingRuns[0];
            repeating.cancel();
            scheduler.tick(7L);
            scheduler.tick(12L);

            check("BukkitRunnable",
                    idMatches && notYet && ranOnce && notCancelledAfterRun && iseOnSecondSchedule
                            && afterFirstRun == 1 && repeatingRuns[0] == 1
                            && repeating.isCancelled(),
                    "getTaskId==" + idMatches + " first_tick=" + firstAt[0]
                            + " double_schedule_ISE=" + iseOnSecondSchedule
                            + " repeats_runs=" + repeatingRuns[0]
                            + "(after_first=" + afterFirstRun + ") cancelled="
                            + repeating.isCancelled());
        } finally {
            scheduler.shutdown();
        }
    }

    /** 10：disabled 插件注册任务被明确拒绝。 */
    private static void testDisabledPluginRejected() {
        final McScheduler scheduler = new McScheduler();
        try {
            final Plugin disabled = plugin("t10", false);
            boolean rejected = false;
            String message = "";
            try {
                scheduler.runTask(disabled, new Runnable() {
                    @Override
                    public void run() {
                        // 不应执行
                    }
                });
            } catch (final IllegalStateException expected) {
                rejected = true;
                message = expected.getMessage();
            }
            check("disabled plugin rejected", rejected
                            && message != null && message.contains("disabled"),
                    "rejected=" + rejected + " message=\"" + message + "\"");
        } finally {
            scheduler.shutdown();
        }
    }

    /**
     * 11：插件在任务排队后 disable —— 到期任务不再执行（派发前的 owner.isEnabled() 兜底，
     * 即使 disable 路径漏掉 cancelTasks 也不会让已 disable 插件的任务跑起来）。
     */
    private static void testDisabledPluginTaskDropped() {
        final McScheduler scheduler = new McScheduler();
        try {
            final boolean[] enabled = {true};
            final Plugin plugin = plugin("t11-disabled", enabled);
            final int[] runs = {0};
            scheduler.tick(0L);
            final BukkitTask task = scheduler.runTaskTimer(plugin, new Runnable() {
                @Override
                public void run() {
                    runs[0]++;
                }
            }, 0L, 1L);
            scheduler.tick(1L); // enabled：执行第 1 次
            final int beforeDisable = runs[0];
            enabled[0] = false; // 模拟插件 disable（真路径由 PluginLoader 同时 cancelTasks）
            scheduler.tick(2L);
            scheduler.tick(3L);
            check("disabled plugin task dropped",
                    beforeDisable == 1 && runs[0] == 1 && task.isCancelled()
                            && !scheduler.isQueued(task.getTaskId()),
                    "runs=" + runs[0] + "(before_disable=" + beforeDisable + ") task_cancelled="
                            + task.isCancelled() + " isQueued="
                            + scheduler.isQueued(task.getTaskId())
                            + " （到期任务在派发前检查 owner.isEnabled()）");
        } finally {
            scheduler.shutdown();
        }
    }

    /** 12：异步线程里调度同步任务（跨线程调度线程安全；插件常见"回主线程"用法）。 */
    private static void testCrossThreadScheduling() {
        final McScheduler scheduler = new McScheduler();
        try {
            final Plugin plugin = plugin("t12-cross", true);
            final CountDownLatch scheduled = new CountDownLatch(1);
            final CountDownLatch ran = new CountDownLatch(1);
            final long[] ranTick = {-1L};
            scheduler.tick(0L);
            scheduler.runTaskAsynchronously(plugin, new Runnable() {
                @Override
                public void run() {
                    scheduler.runTask(plugin, new Runnable() {
                        @Override
                        public void run() {
                            ranTick[0] = scheduler.getCurrentTick();
                            ran.countDown();
                        }
                    });
                    scheduled.countDown();
                }
            });
            scheduler.tick(1L);
            final boolean scheduledOk = await(scheduled, 5000L);
            scheduler.tick(2L);
            final boolean ranOk = await(ran, 5000L);
            check("cross-thread scheduling", scheduledOk && ranOk && ranTick[0] == 2L,
                    "async_scheduled_sync=true executed_tick=" + ranTick[0] + " expected=2");
        } finally {
            scheduler.shutdown();
        }
    }

    /** 13：关闭 → 全部任务取消 + 异步线程池优雅停止 + 无泄漏线程。 */
    private static void testShutdownAndThreadLeak() {
        final McScheduler scheduler = new McScheduler();
        final Plugin plugin = plugin("t11", true);
        final int[] runs = {0};
        scheduler.runTaskTimer(plugin, new Runnable() {
            @Override
            public void run() {
                runs[0]++;
            }
        }, 0L, 1L);
        scheduler.tick(0L);

        final CountDownLatch bodyDone = new CountDownLatch(1);
        scheduler.runTaskAsynchronously(plugin, new Runnable() {
            @Override
            public void run() {
                try {
                    Thread.sleep(100L); // 关闭必须等它跑完（优雅停止，不丢正在执行的任务）
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                } finally {
                    bodyDone.countDown();
                }
            }
        });
        scheduler.tick(1L); // 投递异步任务
        final int runsBeforeShutdown = runs[0];

        final long t0 = System.nanoTime();
        scheduler.shutdown();
        final long shutdownMs = (System.nanoTime() - t0) / 1_000_000L;
        final boolean bodyFinished = bodyDone.getCount() == 0L;
        scheduler.tick(2L);
        scheduler.tick(3L);

        // 关闭后不应残留 mcchajian-task-* 线程
        int leaked = 0;
        for (final Thread thread : Thread.getAllStackTraces().keySet()) {
            if (thread.isAlive() && thread.getName() != null
                    && thread.getName().startsWith(McScheduler.ASYNC_THREAD_PREFIX)) {
                leaked++;
            }
        }
        check("shutdown cancels + joins", scheduler.isShutdown()
                        && runs[0] == runsBeforeShutdown
                        && scheduler.getPendingTasks().isEmpty() && bodyFinished && leaked == 0,
                "isShutdown=" + scheduler.isShutdown() + " timer_runs=" + runs[0]
                        + "(before_shutdown=" + runsBeforeShutdown
                        + ") pending=0 async_body_finished=" + bodyFinished
                        + " leaked_threads=" + leaked + " shutdown_ms=" + shutdownMs);
    }

    /** 14：Server.getScheduler / Bukkit.getScheduler 返回真实单例。 */
    private static void testServerFacade() {
        McScheduler.reset();
        final com.mcchajian.rt.bukkit.McServer server =
                new com.mcchajian.rt.bukkit.McServer(null, "sched-selftest");
        Bukkit.setServer(server);
        final org.bukkit.scheduler.BukkitScheduler viaServer = server.getScheduler();
        final org.bukkit.scheduler.BukkitScheduler viaBukkit = Bukkit.getScheduler();
        check("Server/Bukkit facade",
                viaServer != null && viaServer == McScheduler.instance()
                        && viaBukkit == viaServer,
                "server.getScheduler()=" + viaServer.getClass().getSimpleName()
                        + " Bukkit.getScheduler()==same:" + (viaBukkit == viaServer));
    }

    /** 15：1000 个任务在册时每 tick 开销（目标 <= 1 µs/tick）。 */
    private static void testTickOverhead() {
        final McScheduler scheduler = new McScheduler();
        try {
            final Plugin plugin = plugin("t13", true);
            scheduler.tick(0L);
            final Runnable noop = new Runnable() {
                @Override
                public void run() {
                    // no-op：只测调度器每 tick 的遍历/判断开销
                }
            };
            for (int i = 0; i < 1000; i++) {
                scheduler.runTaskLater(plugin, noop, 10_000_000L);
            }
            final int registered = scheduler.getPendingTasks().size();

            long tick = 1L;
            final int warmup = 200_000;
            for (int i = 0; i < warmup; i++) {
                scheduler.tick(tick++);
            }
            final int measured = 1_000_000;
            final long start = System.nanoTime();
            for (int i = 0; i < measured; i++) {
                scheduler.tick(tick++);
            }
            final long elapsed = System.nanoTime() - start;
            final double nsPerTick = elapsed / (double) measured;
            final double usPerTick = nsPerTick / 1000.0;
            check("tick overhead (1000 tasks)", registered == 1000 && usPerTick <= 1.0,
                    "tasks=" + registered + " ticks=" + measured + " total_ms="
                            + String.format(Locale.ROOT, "%.2f", elapsed / 1e6)
                            + " ns_per_tick=" + String.format(Locale.ROOT, "%.1f", nsPerTick)
                            + " us_per_tick=" + String.format(Locale.ROOT, "%.3f", usPerTick)
                            + " target_us<=1.0");
        } finally {
            scheduler.shutdown();
        }
    }

    private static void testFutureCancellation() {
        final McScheduler scheduler = new McScheduler();
        try {
            final boolean[] enabled = {true};
            final Plugin plugin = plugin("future", enabled);
            final AtomicInteger runs = new AtomicInteger();
            final Callable<Integer> task = runs::incrementAndGet;
            final Future<Integer> byId = scheduler.callSyncMethod(plugin, task);
            scheduler.cancelTask(scheduler.getPendingTasks().getFirst().getTaskId());
            final Future<Integer> byOwner = scheduler.callSyncMethod(plugin, task);
            scheduler.cancelTasks(plugin);
            final Future<Integer> byDisable = scheduler.callSyncMethod(plugin, task);
            enabled[0] = false;
            scheduler.tick(0L);
            enabled[0] = true;
            final Future<Integer> control = scheduler.callSyncMethod(plugin, () -> 42);
            scheduler.tick(1L);
            final Future<Integer> byShutdown = scheduler.callSyncMethod(plugin, task);
            scheduler.shutdown();
            check("queued Future cancellation", isCancelled(byId) && isCancelled(byOwner)
                            && isCancelled(byDisable) && isCancelled(byShutdown)
                            && control.get(100L, TimeUnit.MILLISECONDS) == 42 && runs.get() == 0,
                    "cancelTask/cancelTasks/disabled owner/shutdown, success control=42");
        } catch (Exception ex) {
            check("queued Future cancellation", false, ex.toString());
        } finally {
            scheduler.shutdown();
        }
    }

    private static void testShutdownAfterDequeue() {
        final McScheduler scheduler = new McScheduler();
        final CountDownLatch dequeued = new CountDownLatch(1);
        final CountDownLatch release = new CountDownLatch(1);
        final AtomicInteger enabledChecks = new AtomicInteger();
        final AtomicInteger runs = new AtomicInteger();
        final Plugin plugin = plugin("future-dequeued", () -> {
            if (enabledChecks.incrementAndGet() > 1) {
                dequeued.countDown();
                return await(release, 5000L);
            }
            return true;
        });
        final Future<Integer> future = scheduler.callSyncMethod(plugin, runs::incrementAndGet);
        final Thread tick = new Thread(() -> scheduler.tick(0L), "schedtest-dequeued");
        tick.setDaemon(true);
        tick.start();
        try {
            final boolean atDequeue = await(dequeued, 5000L);
            scheduler.shutdown();
            final boolean cancelledBeforeRelease = isCancelled(future);
            release.countDown();
            tick.join(5000L);
            check("shutdown after Future dequeue", atDequeue && cancelledBeforeRelease
                            && !tick.isAlive() && runs.get() == 0,
                    "cancelled before callable start; runs=" + runs.get());
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            check("shutdown after Future dequeue", false, ex.toString());
        } finally {
            release.countDown();
            scheduler.shutdown();
        }
    }

    private static void testRunningFutureKeepsResult() {
        final McScheduler scheduler = new McScheduler();
        final Plugin plugin = plugin("future-running", true);
        final CountDownLatch started = new CountDownLatch(1);
        final CountDownLatch release = new CountDownLatch(1);
        final Future<Integer> future = scheduler.callSyncMethod(plugin, () -> {
            started.countDown();
            return await(release, 5000L) ? 42 : -1;
        });
        final int id = scheduler.getPendingTasks().getFirst().getTaskId();
        final Thread tick = new Thread(() -> scheduler.tick(0L), "schedtest-running");
        tick.setDaemon(true);
        tick.start();
        try {
            final boolean running = await(started, 5000L) && scheduler.isCurrentlyRunning(id);
            scheduler.cancelTask(id);
            scheduler.shutdown();
            final boolean cancelsWithoutInterrupt = !future.isDone()
                    && scheduler.isCurrentlyRunning(id);
            release.countDown();
            check("running Future keeps result", running && cancelsWithoutInterrupt
                            && future.get(5000L, TimeUnit.MILLISECONDS) == 42,
                    "scheduler cancellation and shutdown preserve a started callable");
        } catch (Exception ex) {
            check("running Future keeps result", false, ex.toString());
        } finally {
            release.countDown();
            scheduler.shutdown();
        }
    }

    private static boolean isCancelled(final Future<?> future) {
        try {
            future.get(100L, TimeUnit.MILLISECONDS);
            return false;
        } catch (CancellationException expected) {
            return future.isDone() && future.isCancelled();
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return false;
        } catch (Exception ex) {
            return false;
        }
    }

    // ================================================================== 工具

    /** 断言 + 打印（[sched] selftest NN name PASS/FAIL (detail)）。 */
    private static void check(final String name, final boolean ok, final String detail) {
        final int index = passed + failed + 1;
        if (ok) {
            passed++;
        } else {
            failed++;
        }
        System.out.printf("[sched] selftest %02d %s %s (%s)%n", Integer.valueOf(index), name,
                ok ? "PASS" : "FAIL", detail);
    }

    /** tick 列表 → "0,5,10,15"。 */
    private static String joinTicks(final List<Long> ticks) {
        final StringBuilder sb = new StringBuilder();
        for (int i = 0; i < ticks.size(); i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append(ticks.get(i));
        }
        return sb.toString();
    }

    /** 等待 latch（返回是否在时限内归零）。 */
    private static boolean await(final CountDownLatch latch, final long timeoutMs) {
        try {
            return latch.await(timeoutMs, TimeUnit.MILLISECONDS);
        } catch (final InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    /** 轮询条件直到为 true 或超时。 */
    private static boolean awaitState(final Callable<Boolean> condition, final long timeoutMs) {
        final long deadline = System.nanoTime() + timeoutMs * 1_000_000L;
        while (System.nanoTime() < deadline) {
            try {
                if (Boolean.TRUE.equals(condition.call())) {
                    return true;
                }
                Thread.sleep(1L);
            } catch (final InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                return false;
            } catch (final Exception failure) {
                return false;
            }
        }
        return false;
    }

    /**
     * 测试用 {@link Plugin} 代理：只提供调度器用到的 getName/isEnabled/getLogger，
     * 其余方法按返回类型给默认值（不触发任何 Bukkit 子系统）。
     */
    private static Plugin plugin(final String name, final boolean enabled) {
        return plugin(name, new boolean[] {enabled});
    }

    /** 测试用 {@link Plugin} 代理（enabled 状态可运行时翻转，模拟插件 disable）。 */
    private static Plugin plugin(final String name, final boolean[] enabledState) {
        return plugin(name, () -> enabledState[0]);
    }

    private static Plugin plugin(final String name, final java.util.function.BooleanSupplier enabled) {
        return (Plugin) Proxy.newProxyInstance(Plugin.class.getClassLoader(),
                new Class<?>[] {Plugin.class}, new InvocationHandler() {
                    @Override
                    public Object invoke(final Object proxy, final Method method,
                                         final Object[] args) {
                        final String methodName = method.getName();
                        if ("getName".equals(methodName)) {
                            return name;
                        }
                        if ("isEnabled".equals(methodName)) {
                            return Boolean.valueOf(enabled.getAsBoolean());
                        }
                        if ("getLogger".equals(methodName)) {
                            return Logger.getLogger("schedtest." + name);
                        }
                        if ("toString".equals(methodName)) {
                            return "Plugin{" + name + '}';
                        }
                        if ("hashCode".equals(methodName)) {
                            return Integer.valueOf(System.identityHashCode(proxy));
                        }
                        if ("equals".equals(methodName)) {
                            return Boolean.valueOf(proxy == (args != null && args.length == 1
                                    ? args[0] : null));
                        }
                        return defaultValue(method.getReturnType());
                    }
                });
    }

    /** 未实现方法的安全默认值（void→null, boolean→false, 数值→0, 引用→null）。 */
    private static Object defaultValue(final Class<?> type) {
        if (type == void.class || !type.isPrimitive()) {
            return null;
        }
        if (type == boolean.class) {
            return Boolean.FALSE;
        }
        if (type == byte.class) {
            return Byte.valueOf((byte) 0);
        }
        if (type == short.class) {
            return Short.valueOf((short) 0);
        }
        if (type == int.class) {
            return Integer.valueOf(0);
        }
        if (type == long.class) {
            return Long.valueOf(0L);
        }
        if (type == float.class) {
            return Float.valueOf(0.0f);
        }
        if (type == double.class) {
            return Double.valueOf(0.0d);
        }
        if (type == char.class) {
            return Character.valueOf('\0');
        }
        return null;
    }
}
