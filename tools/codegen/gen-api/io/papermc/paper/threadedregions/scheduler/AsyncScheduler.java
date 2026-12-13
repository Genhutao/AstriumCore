package io.papermc.paper.threadedregions.scheduler;

public interface AsyncScheduler {
    io.papermc.paper.threadedregions.scheduler.ScheduledTask runNow(org.bukkit.plugin.Plugin p0, java.util.function.Consumer<io.papermc.paper.threadedregions.scheduler.ScheduledTask> p1);
    io.papermc.paper.threadedregions.scheduler.ScheduledTask runDelayed(org.bukkit.plugin.Plugin p0, java.util.function.Consumer<io.papermc.paper.threadedregions.scheduler.ScheduledTask> p1, long p2, java.util.concurrent.TimeUnit p3);
    io.papermc.paper.threadedregions.scheduler.ScheduledTask runAtFixedRate(org.bukkit.plugin.Plugin p0, java.util.function.Consumer<io.papermc.paper.threadedregions.scheduler.ScheduledTask> p1, long p2, long p3, java.util.concurrent.TimeUnit p4);
    void cancelTasks(org.bukkit.plugin.Plugin p0);
}
