package io.papermc.paper.threadedregions.scheduler;

public interface ScheduledTask {
    org.bukkit.plugin.Plugin getOwningPlugin();
    boolean isRepeatingTask();
    io.papermc.paper.threadedregions.scheduler.ScheduledTask.CancelledState cancel();
    io.papermc.paper.threadedregions.scheduler.ScheduledTask.ExecutionState getExecutionState();
    default boolean isCancelled() { throw new UnsupportedOperationException("stub"); }
    enum ExecutionState {
        IDLE, RUNNING, FINISHED, CANCELLED, CANCELLED_RUNNING;
    }
    enum CancelledState {
        CANCELLED_BY_CALLER, CANCELLED_ALREADY, RUNNING, ALREADY_EXECUTED, NEXT_RUNS_CANCELLED, NEXT_RUNS_CANCELLED_ALREADY;
    }
}
