package io.papermc.paper.threadedregions.scheduler;

public interface GlobalRegionScheduler {
    void execute(org.bukkit.plugin.Plugin p0, java.lang.Runnable p1);
    io.papermc.paper.threadedregions.scheduler.ScheduledTask run(org.bukkit.plugin.Plugin p0, java.util.function.Consumer<io.papermc.paper.threadedregions.scheduler.ScheduledTask> p1);
    io.papermc.paper.threadedregions.scheduler.ScheduledTask runDelayed(org.bukkit.plugin.Plugin p0, java.util.function.Consumer<io.papermc.paper.threadedregions.scheduler.ScheduledTask> p1, long p2);
    io.papermc.paper.threadedregions.scheduler.ScheduledTask runAtFixedRate(org.bukkit.plugin.Plugin p0, java.util.function.Consumer<io.papermc.paper.threadedregions.scheduler.ScheduledTask> p1, long p2, long p3);
    void cancelTasks(org.bukkit.plugin.Plugin p0);
}
