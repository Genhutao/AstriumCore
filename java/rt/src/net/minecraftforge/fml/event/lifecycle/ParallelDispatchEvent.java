package net.minecraftforge.fml.event.lifecycle;

import java.util.Objects;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;

import net.minecraftforge.fml.ModContainer;

/**
 * 并行派发阶段事件（Forge 侧最小实现）。
 *
 * <p>真实 Forge 在并行线程池里执行 {@code enqueueWork}；本实现是单线程宿主，因此
 * <b>同步执行</b>并把执行次数记录在 {@link #enqueuedWork()}，语义上"work 一定在事件返回前跑完"，
 * 与"主线程 join 所有 work"等价。</p>
 */
public abstract class ParallelDispatchEvent extends ModLifecycleEvent {

    private int enqueuedWork;

    protected ParallelDispatchEvent(final ModContainer container) {
        super(container);
    }

    public CompletableFuture<Void> enqueueWork(final Runnable work) {
        Objects.requireNonNull(work, "work");
        enqueuedWork++;
        work.run();
        return CompletableFuture.completedFuture(null);
    }

    public <T> CompletableFuture<T> enqueueWork(final Callable<T> work) {
        Objects.requireNonNull(work, "work");
        enqueuedWork++;
        try {
            return CompletableFuture.completedFuture(work.call());
        } catch (Exception e) {
            final CompletableFuture<T> failed = new CompletableFuture<T>();
            failed.completeExceptionally(e);
            return failed;
        }
    }

    /** 本事件期间执行过的 work 数（诊断用；真实 Forge 无此方法）。 */
    public int enqueuedWork() {
        return enqueuedWork;
    }
}
