package com.mcchajian.rt.command;

import java.util.ArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.LockSupport;

/** Race producers and a tick consumer without bootstrapping a world or executing a game command. */
public final class CommandQueueSelfTest {
    private static void require(boolean condition, String label) {
        if (!condition) throw new AssertionError(label);
    }

    private static void awaitSize(int count) {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (CommandBridge.pendingCommandCount() != count && System.nanoTime() < end) {
            LockSupport.parkNanos(100_000);
        }
        require(CommandBridge.pendingCommandCount() == count, "queue size " + count);
    }

    public static void main(String[] args) throws Exception {
        final int capacity = CommandBridge.COMMAND_MAX_PENDING;
        final int batch = CommandBridge.COMMAND_TICK_BATCH;
        final AtomicInteger replies = new AtomicInteger();
        final Runnable invalid = () -> {
            if (CommandBridge.executeFromNetwork(-1, "no such sender") == null) replies.incrementAndGet();
        };
        final long first = CommandBridge.notExecutedCount();
        final ArrayList<Thread> producers = new ArrayList<>();
        for (int i = 0; i < capacity; ++i) producers.add(Thread.startVirtualThread(invalid));
        awaitSize(capacity);
        invalid.run();
        require(CommandBridge.pendingCommandCount() == capacity && replies.get() == 1, "full queue");
        require(CommandBridge.processPending(1) == batch, "batch limit");
        awaitSize(capacity - batch);
        CommandBridge.clearPendingCommands();
        for (Thread t : producers) t.join();
        require(CommandBridge.notExecutedCount() - first == capacity + 1, "single accounting on shutdown");

        final Thread interrupted = Thread.startVirtualThread(invalid);
        awaitSize(1);
        interrupted.interrupt();
        interrupted.join();
        require(interrupted.isInterrupted() && CommandBridge.processPending(2) == 0, "interruption withdraws");
        final Thread expired = Thread.startVirtualThread(invalid);
        expired.join(CommandBridge.COMMAND_TIMEOUT_MS + 5000);
        require(!expired.isAlive() && CommandBridge.processPending(3) == 0, "expired request withdrawn");

        final int clients = 48, perClient = 200;
        final CountDownLatch finished = new CountDownLatch(clients);
        for (int i = 0; i < clients; ++i) Thread.startVirtualThread(() -> {
            try {
                for (int n = 0; n < perClient; n++) invalid.run();
            } finally {
                finished.countDown();
            }
        });
        long tick = 4, processed = 0;
        while (!finished.await(50, TimeUnit.MICROSECONDS)) {
            int count = CommandBridge.processPending(tick++);
            require(count >= 0 && count <= batch, "batch range");
            processed += count;
        }
        int expected = clients * perClient + capacity + 3;
        require(processed == clients * perClient, "all requests polled exactly once");
        require(replies.get() == expected && CommandBridge.notExecutedCount() - first == expected,
                "no phantom execution or missing cancellation");
        require(CommandBridge.pendingCommandCount() == 0 && CommandBridge.processPending(tick) == 0,
                "empty queue");
        System.out.println("[command-queue] PASS requests=" + expected + " raced=" + processed);
    }
}
