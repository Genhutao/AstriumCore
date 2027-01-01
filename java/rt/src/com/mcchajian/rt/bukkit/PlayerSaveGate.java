package com.mcchajian.rt.bukkit;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.BooleanSupplier;

/** Serializes an online checkpoint with the start of this connection's final write. */
final class PlayerSaveGate {
    private CompletableFuture<Integer> finalWrite;

    // The connection worker enters this phase only after settling menus and
    // dispatching quit listeners. Those listeners can still call savePlayers().
    synchronized void disconnect(boolean completed, int result) {
        if (!completed) {
            if (finalWrite == null) finalWrite = new CompletableFuture<>();
        } else if (finalWrite != null) {
            finalWrite.complete(result);
        }
    }

    int checkpoint(Runnable saveOnline, BooleanSupplier holdingProfile, long deadlineNanos) {
        final CompletableFuture<Integer> pending;
        synchronized (this) {
            pending = finalWrite;
            if (pending == null) {
                // Keep prepare_close from unpublishing a session halfway through
                // a live checkpoint. Neither side holds a menu or registry lock.
                saveOnline.run();
                return 0;
            }
        }
        // Never wait while the caller holds a monitor needed for the capture.
        if (!pending.isDone() && holdingProfile.getAsBoolean()) {
            throw new IllegalStateException("Player state locked during disconnect save");
        }
        try {
            return pending.get(Math.max(0L, deadlineNanos - System.nanoTime()), TimeUnit.NANOSECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted during disconnect save", interrupted);
        } catch (TimeoutException timeout) {
            throw new IllegalStateException("Timed out waiting for disconnect save", timeout);
        } catch (ExecutionException failed) {
            throw new IllegalStateException("Disconnect save failed", failed.getCause());
        }
    }
}
