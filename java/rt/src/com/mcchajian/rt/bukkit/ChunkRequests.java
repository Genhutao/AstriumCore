package com.mcchajian.rt.bukkit;

import org.bukkit.Chunk;

import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.Objects;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.RejectedExecutionException;
import java.util.function.Consumer;

/**
 * Requests can come from plugin worker threads. The world JNI requires the
 * owner tick thread. Publish results and run callbacks there, outside LOCK.
 * Keep reads without generation separate from requests to create a chunk.
 */
public final class ChunkRequests {
    private ChunkRequests() {}

    private static final Object LOCK = new Object();
    private static final int MAX_PENDING = 4096;
    private static final int MAX_STEPS = 16;
    private static final long BUDGET_NS = 2_000_000L;
    private static final ArrayDeque<Job> normal = new ArrayDeque<>();
    private static final ArrayDeque<Job> priority = new ArrayDeque<>();
    private static final HashMap<Key, Single> waiting = new HashMap<>();
    private static volatile Thread owner;
    private static volatile int pending;
    private static int streak;
    private record Key(McWorld world, int x, int z, boolean generate) {}

    private abstract static class Job {
        boolean urgent;
        Job(boolean urgent) { this.urgent = urgent; }
        abstract boolean step();
        abstract void fail(Throwable error);
    }

    private static final class Single extends Job {
        final Key key;
        final CompletableFuture<Chunk> result = new CompletableFuture<>();
        Single(Key key, boolean urgent) {
            super(urgent);
            this.key = key;
        }
        @Override boolean step() {
            final boolean loaded = key.world.loadChunk(key.x, key.z, key.generate);
            result.complete(loaded ? key.world.chunkHandle(key.x, key.z) : null);
            return true;
        }
        @Override void fail(Throwable error) { result.completeExceptionally(error); }
    }

    /** One outstanding queue entry for a whole rectangle, regardless of its size. */
    private static final class Area extends Job {
        final McWorld world;
        final int minX, maxX, maxZ;
        final Runnable callback;
        int x, z;

        Area(McWorld world, int minX, int minZ, int maxX, int maxZ, boolean urgent, Runnable callback) {
            super(urgent);
            this.world = world;
            this.minX = this.x = minX;
            this.z = minZ;
            this.maxX = maxX;
            this.maxZ = maxZ;
            this.callback = Objects.requireNonNull(callback, "callback");
        }

        @Override boolean step() {
            world.loadChunk(x, z);
            if (x < maxX) {
                ++x;
            } else if (z < maxZ) {
                x = minX;
                ++z;
            } else {
                callback.run();
                return true;
            }
            return false;
        }

        @Override void fail(Throwable error) { report(error); }
    }

    static CompletableFuture<Chunk> submit(McWorld world, int x, int z, boolean generate, boolean urgent) {
        if (owner == Thread.currentThread() && world.isChunkLoaded(x, z)) {
            return CompletableFuture.completedFuture(world.chunkHandle(x, z));
        }
        final Key key = new Key(world, x, z, generate);
        synchronized (LOCK) {
            Single request = waiting.get(key);
            if (request == null) {
                checkCapacity();
                request = new Single(key, urgent);
                waiting.put(key, request);
                enqueue(request);
            } else if (urgent && !request.urgent) {
                normal.remove(request);
                request.urgent = true;
                priority.addLast(request);
            }
            // A plugin cancelling or completing its own future cannot affect other callers.
            return request.result.copy();
        }
    }

    static void area(McWorld world, int minX, int minZ, int maxX, int maxZ, boolean urgent, Runnable done) {
        if (minX > maxX || minZ > maxZ) throw new IllegalArgumentException("Invalid chunk rectangle");
        synchronized (LOCK) {
            checkCapacity();
            enqueue(new Area(world, minX, minZ, maxX, maxZ, urgent, done));
        }
    }

    private static void checkCapacity() {
        if (owner == null) throw new RejectedExecutionException("World is shutting down");
        if (pending >= MAX_PENDING) throw new RejectedExecutionException("Chunk request queue is full");
    }

    private static void enqueue(Job request) {
        (request.urgent ? priority : normal).addLast(request);
        ++pending;
    }

    private static void report(Throwable error) {
        System.err.println("[chunks] " + error);
    }

    static void deliver(CompletableFuture<Chunk> result, Consumer<? super Chunk> callback) {
        result.handle((chunk, error) -> {
            if (error != null) report(error);
            callback.accept(chunk);
            return null;
        }).exceptionally(error -> {
            report(error);
            return null;
        });
    }

    public static void tick() {
        if (pending == 0) return;
        final long start = System.nanoTime();
        for (int n = 0; n < MAX_STEPS; ++n) {
            final Job job;
            synchronized (LOCK) {
                if (pending == 0) return;
                if (!priority.isEmpty() && (normal.isEmpty() || streak < 3)) {
                    job = priority.removeFirst();
                    ++streak;
                } else {
                    job = normal.removeFirst();
                    streak = 0;
                }
                if (job instanceof Single single) waiting.remove(single.key);
                --pending;
            }
            try {
                if (!job.step()) {
                    synchronized (LOCK) {
                        if (owner != null) enqueue(job);
                    }
                }
            } catch (RuntimeException | LinkageError error) {
                job.fail(error);
            }
            if (System.nanoTime() - start >= BUDGET_NS) return;
        }
    }

    public static void reset() {
        shutdown();
        owner = Thread.currentThread();
    }

    public static void shutdown() {
        final Job[] jobs;
        synchronized (LOCK) {
            owner = null;
            normal.addAll(priority);
            jobs = normal.toArray(Job[]::new);
            normal.clear();
            priority.clear();
            waiting.clear();
            pending = streak = 0;
        }
        for (Job job : jobs) job.fail(new CancellationException("Server stopped"));
    }
}
