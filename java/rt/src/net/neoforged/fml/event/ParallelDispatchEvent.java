package net.neoforged.fml.event;

import java.util.Objects;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;

import net.neoforged.bus.api.Event;
import net.neoforged.fml.ModContainer;

/**
 * 并行派发阶段事件（NeoForge 侧最小实现）。
 *
 * <p>真实 NeoForge 在并行线程池里跑 {@code enqueueWork}；本实现单线程同步执行，
 * 保证 work 在事件返回前跑完（等价于主线程 join），执行次数记录在 {@link #enqueuedWork()}。</p>
 */
public abstract class ParallelDispatchEvent extends Event implements IModBusEvent {

    private final ModContainer container;
    private int enqueuedWork;

    protected ParallelDispatchEvent(final ModContainer container) {
        this.container = container;
    }

    public ModContainer getContainer() {
        return container;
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

    /** 本事件期间执行过的 work 数（诊断用；真实 NeoForge 无此方法）。 */
    public int enqueuedWork() {
        return enqueuedWork;
    }
}
