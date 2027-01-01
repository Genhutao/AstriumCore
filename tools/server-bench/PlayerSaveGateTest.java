package com.mcchajian.rt.bukkit;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/** Deterministic failure paths for the connection checkpoint, without a native host. */
public final class PlayerSaveGateTest {
    private static void check(boolean result) {
        if (!result) throw new AssertionError();
    }

    private static void failure(Runnable action, String expected) {
        try {
            action.run();
            throw new AssertionError("Expected " + expected);
        } catch (IllegalStateException error) {
            check(error.getMessage().contains(expected));
        }
    }

    private static long deadline() {
        return System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
    }

    public static void main(String[] args) throws InterruptedException {
        AtomicInteger writes = new AtomicInteger();
        Runnable unexpected = () -> { throw new AssertionError("Reopened a closing session"); };
        PlayerSaveGate active = new PlayerSaveGate();
        check(active.checkpoint(writes::incrementAndGet, () -> false, deadline()) == 0);
        failure(() -> active.checkpoint(() -> { throw new IllegalStateException("disk conflict"); },
                () -> false, deadline()), "disk conflict");
        check(writes.get() == 1);

        for (int result : new int[] {0, -2, -5, -6, -9, 1}) {
            PlayerSaveGate gate = new PlayerSaveGate();
            gate.disconnect(false, 0);
            gate.disconnect(true, result);
            check(gate.checkpoint(unexpected, () -> true, 0L) == result);
        }

        PlayerSaveGate pending = new PlayerSaveGate();
        pending.disconnect(false, 0);
        failure(() -> pending.checkpoint(unexpected, () -> true, deadline()), "locked");
        failure(() -> pending.checkpoint(unexpected, () -> false, System.nanoTime()), "Timed out");
        Thread.currentThread().interrupt();
        failure(() -> pending.checkpoint(unexpected, () -> false, deadline()), "Interrupted");
        check(Thread.interrupted());

        // The worker finishes only once the server has seen the pending write.
        CountDownLatch waiting = new CountDownLatch(1);
        Thread worker = new Thread(() -> {
            try {
                check(waiting.await(3, TimeUnit.SECONDS));
            } catch (InterruptedException interrupted) {
                throw new AssertionError(interrupted);
            }
            pending.disconnect(true, -2);
        });
        worker.start();
        check(pending.checkpoint(unexpected, () -> {
            waiting.countDown();
            return false;
        }, deadline()) == -2);
        worker.join();
        // A new login has independent state even when the entity id gets reused.
        check(new PlayerSaveGate().checkpoint(writes::incrementAndGet, () -> false, deadline()) == 0);
        check(writes.get() == 2);
        System.out.println("PlayerSaveGateTest PASS");
    }
}
